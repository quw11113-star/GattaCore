package io.gatta.core.gift.war

import android.content.Context
import io.gatta.core.core.AndroidAgentLogger
import org.json.JSONArray
import org.json.JSONObject

/**
 * 逐步接入的调度层。
 *
 * 职责：把「该轮到谁行动」这件事变成一次可等待、可超时、可撤销的调用，
 * 而不是把网络细节散落在各处。
 *
 * 关键约束：
 * - **只有在一方行动时，才会唤醒对应的一方**；其余时间对局是纯本地推进。
 * - 唤醒前后都经过 [WarVision] 裁剪，双方拿到的都是「自己视野内的局面」。
 * - 远端失败一律由框架结束本回合，绝不让对局卡死。
 * - 每次唤醒都带 [WarCheckpoint.step]，重复或过期的回复直接丢弃。
 *
 * 脚本已整体移除：AI 由 [WarAiDriver] 真正决策。
 * 原先脚本承担「远端不可用时的兜底」，现在这份责任归给「框架替它结束回合」——
 * 弃权是一种明确的战术选择，而用保底脚本替它下命令，等于让玩家和一个假对手下棋。
 */
internal class WarTurnRouter(
    private val context: Context,
    private val engine: WarEngine,
    private val board: WarBoard,
    private val onStateChanged: () -> Unit = {},
) {

    /** 本局记录，随行动累积。 */
    private val actions = mutableListOf<WarAction>()

    /** 玩家侧的行动队列，由界面填入。 */
    private val pendingPlayerActions = ArrayDeque<WarAction>()

    fun enqueuePlayerAction(action: WarAction) {
        pendingPlayerActions.addLast(action)
    }

    fun recordedActions(): List<WarAction> = actions.toList()

    /**
     * 推进到下一次需要人工或远端介入的时刻。
     *
     * 返回本次推进中产生的全部行动。
     * 调用方（界面）在轮到玩家时应暂停，等玩家操作后再调用下一轮。
     */
    fun stepPlayerTurn(maxActions: Int = PLAYER_ACTIONS_PER_ROUND): List<WarAction> {
        if (engine.turn != WarSide.PLAYER || engine.outcome() != null) return emptyList()
        val produced = mutableListOf<WarAction>()
        var count = 0
        while (pendingPlayerActions.isNotEmpty() && count++ < maxActions) {
            val action = pendingPlayerActions.removeFirst()
            if (engine.apply(action) == null) {
                produced += action
                actions += action
            }
            if (engine.outcome() != null) break
        }
        onStateChanged()
        return produced
    }

    /**
     * 结束玩家回合，交给 AI。
     *
     * 这里会：
     * 1. 写中转文件（已按 AI 视野裁剪）。
     * 2. 若外部提供了 [remoteDriver]，唤醒它；没有则本回合直接弃权。
     * 3. 无论远端给了什么，都由框架补一条 EndTurn 收尾——
     *    否则回合会永远停在 AI 侧，玩家下一次点「结束回合」也不会有反应。
     * 4. AI 回合结束后清空中转区。
     */
    suspend fun endPlayerTurn(
        remoteDriver: WarRemoteDriver?,
    ): List<WarAction> {
        if (engine.outcome() != null) return emptyList()
        val endAction = WarAction.EndTurn(engine.round, WarSide.PLAYER)
        engine.apply(endAction)

        val aiActions = mutableListOf<WarAction>()
        val viewForAi = WarVision.projectFor(engine.state, board, WarSide.GATTA)

        // 中转文件只承载这一步：写进去、被读取、然后清空。
        WarRelay.write(context, WarSide.GATTA, WarRelayPayload.encode(engine, viewForAi))

        val remoteResult = remoteDriver?.let { driver ->
            runCatching { driver.requestActions(viewForAi) }.getOrNull()
        }

        // 远端可用：逐条应用它给出的行动，非法的直接丢弃。
        remoteResult?.forEach { action ->
            if (engine.apply(action) == null) aiActions += action
        }

        // 收尾。放在这里而不是交给驱动：驱动可能产出零条行动，
        // 也可能中途抛出异常，收尾这件事不该依赖它是否可靠。
        if (engine.outcome() == null) {
            val endAi = WarAction.EndTurn(engine.round, WarSide.GATTA)
            if (engine.apply(endAi) == null) {
                aiActions += endAi
            } else {
                AndroidAgentLogger.warn("war turn: AI 回合收尾失败")
            }
        }

        actions += endAction
        actions += aiActions
        WarRelay.clear(context)
        onStateChanged()
        return aiActions
    }

    /** 把玩家视野内的局面打包，供界面渲染。 */
    fun viewFor(side: WarSide): WarStateSnapshot =
        WarVision.projectFor(engine.state, board, side)

    private companion object {
        /** 玩家一回合最多提交的行动数，防止一次点击风暴把状态机拖住。 */
        const val PLAYER_ACTIONS_PER_ROUND = 40
    }
}

/**
 * 远端驱动：真正调用模型的一方实现此接口。
 *
 * 之所以定义成接口而不是直接写调用：唤醒方式可能变（直连、中转、本地模型），
 * 而对局逻辑不该因此改动。
 */
internal interface WarRemoteDriver {
    /**
     * 请求 AI 在本回合的行动。
     *
     * 传入的 [view] 已经过视野裁剪，不含玩家看不见的信息——
     * 反过来说，玩家看不见的东西，这里也拿不到。
     *
     * 返回空列表表示放弃（超时、网络失败等），由调度层直接结束本回合。
     */
    suspend fun requestActions(view: WarStateSnapshot): List<WarAction>
}

/** 中转文件的载荷格式。 */
internal object WarRelayPayload {

    fun encode(engine: WarEngine, view: WarStateSnapshot): JSONObject = JSONObject().apply {
        put("step", engine.round)
        put("turn", engine.turn.name)
        put("state", view.toJson())
    }

    /** 解析远端回复的行动列表；格式不符返回空列表。 */
    fun decodeActions(text: String): List<WarAction> = runCatching {
        val array = JSONArray(text)
        (0 until array.length()).mapNotNull { i ->
            val obj = array.optJSONObject(i) ?: return@mapNotNull null
            decodeAction(obj)
        }
    }.getOrDefault(emptyList())

    private fun decodeAction(json: JSONObject): WarAction? = runCatching {
        val round = json.optInt("round")
        val side = WarSide.GATTA
        when (json.getString("type")) {
            "recruit" -> WarAction.Recruit(
                round, side, json.getString("unitId"), json.getInt("x"), json.getInt("y"),
            )
            "move" -> WarAction.Move(
                round, side, json.getString("unitRef"),
                json.getInt("fromX"), json.getInt("fromY"),
                json.getInt("toX"), json.getInt("toY"),
            )
            "attack" -> WarAction.Attack(
                round, side, json.getString("unitRef"), json.getString("targetRef"),
                json.optInt("damage"), json.optInt("targetRemainingHp"),
            )
            "capture" -> WarAction.Capture(
                round, side, json.getString("unitRef"), json.getInt("x"), json.getInt("y"),
            )
            else -> null
        }
    }.getOrNull()
}
