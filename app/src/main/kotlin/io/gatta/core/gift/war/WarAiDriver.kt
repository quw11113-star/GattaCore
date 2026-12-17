package io.gatta.core.gift.war

import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.data.model.ProviderAuthModes
import io.gatta.core.data.model.ReasoningEffort
import io.gatta.core.data.repository.RuntimeConfigRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * 真正接进模型的 AI 驱动。
 *
 * 之所以单独成一个类而不是塞进 [WarTurnRouter]：
 * 调度层只负责「什么时候该谁走」，怎么想是另一件事。
 * 换模型、换提示词、以后改成多轮推演，都不该动调度层的代码。
 *
 * 三条设计前提：
 *
 * 1. **模型负责决策，框架负责合法性。**
 *    模型只输出「想做什么」，坐标是否可达、资源是否够，一律由 [WarEngine] 说了算。
 *    让模型自己算可达格，它算错的概率比它做错的决策还高。
 *
 * 2. **失败必须能收场。**
 *    超时、没配模型、返回的 JSON 解析不出来——任何一种都不能让对局停在这里。
 *    此时给它一个空行动表，由调度层直接结束本回合：弃权也比卡死好。
 *
 * 3. **它只能看到自己该看的。**
 *    传进来的 [WarStateSnapshot] 已经过 [WarVision.projectFor] 裁剪。
 *    这里绝不回头去读引擎的完整状态——那样「看不见」就成了一句空话。
 */
internal class WarAiDriver(
    private val board: WarBoard,
    /** 只用于写诊断记录；为 null 时静默跳过。 */
    private val debugContext: android.content.Context? = null,
    /** 当前回合号。由界面注入，保证与实际回合一致。 */
    private val currentRound: () -> Int,
) : WarRemoteDriver {

    override suspend fun requestActions(view: WarStateSnapshot): List<WarAction> =
        withContext(Dispatchers.IO) {
            // 必须从数据库读「当前选中的模型」，不能用 AgentModelClient.loadConfig()：
            // 那个函数读的是 LSPosed 的 remote preferences，是给 hook 进程用的。
            // 本进程里没有那份数据，它会静默回落到一个 apiKey 为空的写死配置，
            // 于是在这里直接弃权——表现就是 AI 一步都不动，但回合一直正常推进。
            val config = runCatching { RuntimeConfigRepository.currentRuntimeConfig() }.getOrNull()
            val hasCredential = config != null &&
                (ProviderAuthModes.isOAuth(config.authMode) || config.apiKey.isNotBlank())
            if (config == null || !hasCredential || config.baseUrl.isBlank()) {
                AndroidAgentLogger.warn("war ai: 没有可用的模型配置")
                return@withContext emptyList()
            }

            // 只保留推理，关掉一切工具：这一局不需要它动手机、搜网页或派子智能体。
            // 带着那些工具进来，既慢又贵，还会让它在「要不要先查个资料」上浪费回合。
            //
            // 思考必须关掉。这是上一局「第 1 回合出两个兵、之后每回合都站着不动」的根因：
            // 每回合带着思考，模型要 30–40 秒才吐字，正好撞上 40 秒超时，
            // 于是被当成弃权。战棋是「现在做什么」，不是「把推理写完整」，
            // 关掉思考后响应降到几秒，这也更符合它该有的节奏。
            val commander = config.copy(
                systemPrompt = COMMANDER_SYSTEM_PROMPT,
                terminalTools = false,
                browserTools = false,
                deviceDirectTools = false,
                deviceSensitiveReadTools = false,
                deviceSensitiveActionTools = false,
                subagentTools = false,
                hostedWebSearchEnabled = false,
                autoCompactionEnabled = false,
                thinkingEnabled = false,
                reasoningEffort = ReasoningEffort.OFF,
                reasoningCapabilities = null,
            )

            // AgentModelClient.complete 是阻塞调用，协程的超时对它无效：
            // withTimeoutOrNull 只能在挂起点生效，包住一个阻塞函数等于没包。
            // 因此丢进单独线程再限时等待，超时就中断它——否则玩家会对着转圈等到模型自己认输。
            val reply = runWithDeadline(buildPrompt(view), commander)

            if (reply.isNullOrBlank()) {
                AndroidAgentLogger.warn("war ai: 超时或空回复，本回合弃权")
                trace("超时或空回复 → 弃权")
                return@withContext emptyList()
            }
            val parsed = parseActions(reply, view)
            if (parsed.isEmpty()) trace("解析出 0 条行动；原文前 200 字：${reply.take(200)}")
            parsed
        }

    // ── 模型调用 ──────────────────────────────────────────

    /**
     * 限时调用模型。
     *
     * 单开一个线程而不是直接调用，只为一件事：超时能真正生效。
     * 返回值是模型原文；失败、超时、被中断一律返回 null，
     * 由调用方当作「本回合弃权」处理。
     */
    private fun runWithDeadline(
        prompt: String,
        config: AgentModelClient.ModelConfig,
    ): String? {
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "war-ai-turn").apply { isDaemon = true }
        }
        return try {
            executor.submit(
                java.util.concurrent.Callable {
                    AgentModelClient.complete(
                        config = config,
                        prompt = prompt,
                        toolExecutor = AgentModelClient.ToolExecutor {
                            AgentModelClient.ToolResult("本回合不提供任何工具，请直接给出行动。")
                        },
                    ).content
                }
            ).get(AI_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (timeout: java.util.concurrent.TimeoutException) {
            AndroidAgentLogger.warn("war ai: 超过 ${AI_TIMEOUT_MS}ms 未返回，本回合弃权")
            null
        } catch (error: Exception) {
            AndroidAgentLogger.warn("war ai: 模型调用失败 ${error.message}")
            null
        } finally {
            executor.shutdownNow()
        }
    }

    // ── 诊断 ─────────────────────────────────────────────

    /**
     * 记一行到 files/war-ai.log。
     *
     * 为什么要单独存文件：logcat 的环形缓冲区一被冲掉，事后就什么都查不到。
     * 上一局「第 1 回合出两个兵、之后每回合都不动」就是这么查空了的。
     * 只留最近 200 行，不会撑爆存储。
     */
    private fun trace(message: String) {
        val context = debugContext ?: return
        runCatching {
            val file = java.io.File(context.applicationContext.filesDir, "war-ai.log")
            val stamp = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date())
            val line = "$stamp [回合 ${currentRound()}] $message\n"
            val existing = if (file.exists()) file.readLines() else emptyList()
            val kept = (existing + line).takeLast(MAX_TRACE_LINES)
            file.writeText(kept.joinToString(""))
        }.onFailure { AndroidAgentLogger.warn("war ai: 诊断写入失败 ${it.javaClass.simpleName}") }
    }

    // ── 提示词 ────────────────────────────────────────────

    /**
     * 把局面摊成模型读得懂的样子。
     *
     * 刻意分成「地图」「兵力」「可做的事」三段：
     * 地图给空间感，兵力给算术，可做的事把它从「想清楚」直接推到「照格式写」。
     * 只给前两段的话，模型会花很多字数去描述它打算怎么打，然后忘了给 JSON。
     */
    private fun buildPrompt(view: WarStateSnapshot): String {
        val visible = WarVision.visibleTiles(board, view.units, WarSide.GATTA)
        val round = currentRound()
        val sb = StringBuilder()

        sb.appendLine("你是这款回合制战棋的指挥官，执红方。现在是第 $round 回合，轮到你行动。")
        sb.appendLine("目标：摧毁蓝方大本营，或消灭蓝方全部单位。")
        sb.appendLine()
        sb.appendLine("【地形图】每格一个字符。□=你看不见的地方，其余符号见下方图例。")
        sb.appendLine("行是 y，列是 x，左上角为 (0,0)。")
        sb.appendLine("```")
        for (y in 0 until board.height) {
            val row = StringBuilder()
            for (x in 0 until board.width) {
                if ((x to y) !in visible) {
                    row.append('□')
                    continue
                }
                val unit = view.units.firstOrNull { it.hp > 0 && it.x == x && it.y == y }
                if (unit != null) {
                    val type = UnitCatalog.byId(unit.typeId)
                    row.append(
                        when (unit.side) {
                            WarSide.GATTA -> type?.glyph?.firstOrNull() ?: '?'
                            WarSide.PLAYER -> if (type?.movement == MovementType.AIR) '?' else '敌'
                        }
                    )
                } else {
                    row.append(terrainGlyph(x, y))
                }
            }
            sb.appendLine(row)
        }
        sb.appendLine("```")
        sb.appendLine("图例：·=平原 ♣=树林(移动耗2) ▲=高地(射程+1) ≈=水域(地面不可过) #=建筑(可占领，防御+25%)")
        sb.appendLine()

        sb.appendLine("【你的兵力】（ref 是你下令时要用的编号）")
        val mine = view.units.filter { it.side == WarSide.GATTA && it.hp > 0 }
        if (mine.isEmpty()) {
            sb.appendLine("（无）")
        } else {
            mine.forEach { unit ->
                val type = UnitCatalog.byId(unit.typeId)
                val flags = buildString {
                    if (unit.hasMoved) append(" 已移动")
                    if (unit.hasAttacked) append(" 已攻击")
                    if (flagsEmpty(unit)) append(" 待命")
                }
                sb.appendLine(
                    "- ${unit.ref} ${type?.displayName ?: unit.typeId} 位置(${unit.x},${unit.y}) " +
                        "生命${unit.hp}/${type?.hp ?: 0} 移动${type?.moveRange ?: 0} 射程${type?.attackRange ?: 0}$flags"
                )
            }
        }
        sb.appendLine()

        sb.appendLine("【已发现的敌军】")
        val enemies = view.units.filter { it.side == WarSide.PLAYER && it.hp > 0 }
        if (enemies.isEmpty()) {
            sb.appendLine("（视野内没有敌军）")
        } else {
            enemies.forEach { unit ->
                val type = UnitCatalog.byId(unit.typeId)
                sb.appendLine(
                    "- ${unit.ref} ${type?.displayName ?: unit.typeId} 位置(${unit.x},${unit.y}) 生命${unit.hp}/${type?.hp ?: 0}"
                )
            }
        }
        sb.appendLine()

        sb.appendLine("【你那边的空中告警】")
        val contacts = WarVision.airContacts(board, view.units, WarSide.GATTA)
        when {
            contacts.isEmpty() -> sb.appendLine("（没有发现敌机）")
            contacts.all { it.exactCell != null } ->
                sb.appendLine("雷达已锁定：${contacts.mapNotNull { it.exactCell }.joinToString { "(${it.first},${it.second})" }}")
            else -> sb.appendLine(
                "${contacts.count { it.exactCell == null }} 架敌机在你上空，但地面部队判断不出确切位置，" +
                    "只知道大致在某几格。装防空导弹（sam）才能锁定并击落。"
            )
        }
        sb.appendLine()

        sb.appendLine("【资源】${view.gattaResources}")
        sb.appendLine("大本营位置 (${view.gattaBaseX},${view.gattaBaseY})，补员只能在大本营 2 格内。")
        sb.appendLine()
        sb.appendLine("【可招募单位】")
        UnitCatalog.all.forEach { type ->
            val attackText = type.attack.entries.joinToString(" ") { (target, power) ->
                "${targetName(target)}$power"
            }
            sb.appendLine(
                "- ${type.id} ${type.displayName} 造价${type.cost} 生命${type.hp} " +
                    "移动${type.moveRange} 射程${type.attackRange} 视野${type.vision} " +
                    (if (type.canTargetAir) "【唯一能打飞机】 " else "") +
                    (if (type.canCapture) "可占领 " else "") +
                    attackText
            )
        }
        sb.appendLine()

        sb.appendLine("【规则要点】")
        sb.appendLine("- 地面单位打不到飞机；只有 sam 能击落敌机。飞机的射程是 2，可以在你头顶两格外开火。")
        sb.appendLine("- 单位移动或攻击后本回合即用完（射程 2 以上的可在移动后继续开火）。")
        sb.appendLine("- 站在高地上射程 +1。\n- 防空导弹（sam）够用就行：通常 1–2 台足以守住头顶，除非确认敌方有 3 架以上飞机，否则别把资源全砸在防空上。")
        sb.appendLine()

        sb.appendLine("【请输出】")
        sb.appendLine("只输出一个 JSON 数组，不要任何解释、不要 Markdown 代码块。最多 ${MAX_ACTIONS} 条。格式：")
        sb.appendLine("""[{"type":"recruit","unitId":"rifleman","x":3,"y":4},""")
        sb.appendLine(""" {"type":"move","unitRef":"gatta-rifleman-1","toX":5,"toY":6},""")
        sb.appendLine(""" {"type":"attack","unitRef":"gatta-rifleman-1","targetRef":"player-rifleman-2"}]""")
        sb.appendLine("看不清局面时，输出 [] 表示这一回合按兵不动。")
        return sb.toString()
    }

    private fun flagsEmpty(unit: UnitState): Boolean = !unit.hasMoved && !unit.hasAttacked

    private fun terrainGlyph(x: Int, y: Int): Char =
        board.terrainAt(x, y)?.glyph?.firstOrNull() ?: ' '

    private fun targetName(target: TargetClass): String = when (target) {
        TargetClass.INFANTRY -> "对步"
        TargetClass.ARMOR -> "对装"
        TargetClass.AIR -> "对空"
        TargetClass.STRUCTURE -> "对建筑"
    }

    // ── 解析 ──────────────────────────────────────────────

    /**
     * 把模型回复转成行动。
     *
     * 容错分三层，因为它真的会犯这些错：
     * 1. 外面裹了 ```json —— 剥掉。
     * 2. 前后带了一句人话 —— 只取第一个 [ 到最后一个 ]。
     * 3. 某一条字段缺失 —— 丢那一条，保留其余。
     */
    private fun parseActions(reply: String, view: WarStateSnapshot): List<WarAction> {
        val start = reply.indexOf('[')
        val end = reply.lastIndexOf(']')
        if (start < 0 || end <= start) {
            AndroidAgentLogger.warn("war ai: 回复里没有 JSON 数组")
            return emptyList()
        }
        val array = runCatching { JSONArray(reply.substring(start, end + 1)) }.getOrNull() ?: return emptyList()
        val round = currentRound()
        val ownRefs = view.units.filter { it.side == WarSide.GATTA && it.hp > 0 }.map { it.ref }.toSet()
        val enemyRefs = view.units.filter { it.side == WarSide.PLAYER && it.hp > 0 }.map { it.ref }.toSet()

        val result = mutableListOf<WarAction>()
        for (i in 0 until array.length()) {
            if (result.size >= MAX_ACTIONS) break
            val obj = array.optJSONObject(i) ?: continue
            val action = when (obj.optString("type")) {
                "recruit" -> {
                    val unitId = obj.optString("unitId")
                    if (UnitCatalog.byId(unitId) == null) continue
                    // 坐标不一定给对：宁可替它找一个空位，也不因为坐标错误整条作废。
                    val spot = resolveDeploySpot(
                        view, obj.optInt("x", Int.MIN_VALUE), obj.optInt("y", Int.MIN_VALUE),
                    ) ?: continue
                    WarAction.Recruit(round, WarSide.GATTA, unitId, spot.first, spot.second)
                }
                "move" -> {
                    val ref = obj.optString("unitRef")
                    if (ref !in ownRefs) continue
                    WarAction.Move(
                        round, WarSide.GATTA, ref,
                        0, 0,
                        obj.optInt("toX"), obj.optInt("toY"),
                    )
                }
                "attack" -> {
                    val ref = obj.optString("unitRef")
                    val target = obj.optString("targetRef")
                    if (ref !in ownRefs || target !in enemyRefs) continue
                    // 伤害与剩余血量由引擎重算，这里填 0 只是占位。
                    WarAction.Attack(round, WarSide.GATTA, ref, target, 0, 0)
                }
                else -> null
            }
            if (action != null) result += action
        }
        AndroidAgentLogger.debug { "war ai: 第 $round 回合产出 ${result.size} 条行动" }
        return result
    }

    /**
     * 找出一个合法补员点。
     *
     * 模型指定的坐标优先，但它给的位置未必在基地 2 格内、也未必空着，
     * 于是退回到「基地周围逐个试」——这与 [WarEngine] 的部署半径一致。
     */
    private fun resolveDeploySpot(
        view: WarStateSnapshot,
        preferredX: Int,
        preferredY: Int,
    ): Pair<Int, Int>? {
        val baseX = view.gattaBaseX
        val baseY = view.gattaBaseY
        if (baseX < 0 || baseY < 0) return null

        fun free(x: Int, y: Int): Boolean =
            board.inBounds(x, y) && view.units.none { it.hp > 0 && it.x == x && it.y == y }

        if (preferredX != Int.MIN_VALUE && free(preferredX, preferredY) &&
            board.distance(baseX, baseY, preferredX, preferredY) <= DEPLOY_RADIUS
        ) {
            return preferredX to preferredY
        }
        for (dy in -DEPLOY_RADIUS..DEPLOY_RADIUS) {
            for (dx in -DEPLOY_RADIUS..DEPLOY_RADIUS) {
                val x = baseX + dx
                val y = baseY + dy
                if (free(x, y)) return x to y
            }
        }
        return null
    }

    private companion object {
        /** 单次思考的等待上限。超过就弃权，不让玩家对着转圈等。 */
        const val AI_TIMEOUT_MS = 40_000L

        /** 一回合最多接受多少条行动。防止模型一次吐出上百条把状态机拖住。 */
        const val MAX_ACTIONS = 12
        /** 诊断文件保留的最大行数。 */
        private const val MAX_TRACE_LINES = 200

        /** 与 WarEngine.DEPLOY_RADIUS 保持一致。 */
        const val DEPLOY_RADIUS = 2

        val COMMANDER_SYSTEM_PROMPT = """
            你是一场回合制战棋对局中的指挥官。
            你只输出一个 JSON 数组形式的行动列表，不写任何解释、心得、道歉或寒暄。
            你的对手想看的是你的决策，不是你的心情。
            如果局面不利或看不清楚，就少下命令、甚至不下命令——保存实力也是一种决策。
        """.trimIndent()
    }
}
