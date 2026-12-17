package io.gatta.core.ui.screens.war

import io.gatta.core.AppStrings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.gift.war.UnitCatalog
import io.gatta.core.gift.war.UnitState
import io.gatta.core.gift.war.WarBoard
import io.gatta.core.gift.war.WarAiDriver
import io.gatta.core.gift.war.WarCheckpoint
import io.gatta.core.gift.war.WarCheckpointStore
import io.gatta.core.gift.war.WarCombat
import io.gatta.core.gift.war.WarEngine
import io.gatta.core.gift.war.WarMapSize
import io.gatta.core.gift.war.WarMovement
import io.gatta.core.gift.war.WarRecord
import io.gatta.core.gift.war.WarRecordStore
import io.gatta.core.gift.war.WarResult
import io.gatta.core.gift.war.WarSide
import io.gatta.core.gift.war.WarStateSnapshot
import io.gatta.core.gift.war.WarTerrainGenerator
import io.gatta.core.gift.war.WarTurnRouter
import io.gatta.core.gift.war.WarVision
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.core.GattaCoreServices
import io.gatta.core.gift.war.WarAnalyzer
import io.gatta.core.gift.war.WarProfileStore
import io.gatta.core.ui.components.MiuixScaffoldPage
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 对局主界面。
 *
 * 交互流程：
 * 点选己方单位 → 显示可达格与可攻击目标 → 点可达格移动 / 点敌方单位攻击。
 * 一回合可操作多个单位，主动结束回合后才轮到 AI。
 *
 * 界面只负责「收集玩家的意图并转成 [io.gatta.core.gift.war.WarAction]」，
 * 规则判定全部交给 [WarEngine]，避免两处各写一套导致行为不一致。
 */
@Composable
internal fun WarGameScreen(
    onBack: () -> Unit,
    onFinish: (WarResult) -> Unit = {},
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()

    // 一局只初始化一次：地图由 TRNG 生成，每局不同。
    // RandomProvider 只有 nextIntInclusive，因此用两次取值拼出 64 位种子。
    val seed = remember {
        val high = GattaCoreServices.random.nextIntInclusive(0, Int.MAX_VALUE).value.toLong()
        val low = GattaCoreServices.random.nextIntInclusive(0, Int.MAX_VALUE).value.toLong()
        (high shl 32) or low
    }
    val generated = remember(seed) { WarTerrainGenerator.generate(WarMapSize.MEDIUM, seed) }
    val board: WarBoard = generated.board
    val engine = remember(seed) {
        WarEngine(
            board = board,
            size = WarMapSize.MEDIUM,
            initial = WarStateSnapshot(
                units = emptyList(),
                buildings = emptyList(),
                playerResources = 400,
                gattaResources = 400,
                playerBaseMoves = 2,
                gattaBaseMoves = 2,
                playerBaseX = generated.playerBase.first,
                playerBaseY = generated.playerBase.second,
                gattaBaseX = generated.gattaBase.first,
                gattaBaseY = generated.gattaBase.second,
            ),
            playerBase = generated.playerBase,
            gattaBase = generated.gattaBase,
        )
    }
    // AI 由模型真正决策。回合号用 lambda 取，而不是构造时快照：
    // 一局要打很多回合，快照一次就永远停在第 1 回合。
    val aiDriver = remember(seed) { WarAiDriver(board, context) { engine.round } }
    val router = remember(seed) { WarTurnRouter(context, engine, board) }

    var selected by remember { mutableStateOf<UnitState?>(null) }
    var reachable by remember { mutableStateOf<Map<Pair<Int, Int>, Int>>(emptyMap()) }
    var attackable by remember { mutableStateOf<Set<Pair<Int, Int>>>(emptySet()) }
    var message by remember { mutableStateOf<String?>(null) }
    // WarEngine 的 state 是普通 var，不是 Compose State。
    // 每次行动后自增此计数，并把它作为读取引擎状态的前置键，
    // 让重组得以发生——否则招募成功后界面不会有任何变化。
    var boardVersion by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var finished by remember { mutableStateOf<WarResult?>(null) }
    /* 模型思考期间锁住「结束回合」，避免同一回合被提交两次。 */
    var aiThinking by remember { mutableStateOf(false) }
    // 一局的标识与开始时间：记录落盘时要用，且必须跨重组保持不变。
    val recordId = remember { java.util.UUID.randomUUID().toString() }
    val startedAt = remember { System.currentTimeMillis() }

    /**
     * 把当前局面写成断点。
     *
     * 必须每一步都写，而不是等对局结束：玩家把 App 划掉、系统回收进程，
     * 都不会给「结束」这个机会。之前只有 finishWith() 落盘，
     * 结果就是一整局白打。
     *
     * 写成 IO 线程，且失败只记日志——断点存不下不该影响正在进行的对局。
     */
    var checkpointStep by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    fun persistCheckpoint() {
        if (finished != null) return
        checkpointStep += 1
        val checkpoint = WarCheckpoint(
            recordId = recordId,
            step = checkpointStep,
            round = engine.round,
            turn = engine.turn,
            // engine.snapshot() 是给存档列表看的统计摘要（兵力数、强度比），
            // 不是可恢复的战场状态。这里要的是 engine.state，并补上大本营的
            // 当前位置——大本营能移动，坐标只存在 activeBase 里的话，恢复后
            // 会退回出生点，之前那几步等于白走。
            lastStable = engine.state.copy(
                playerBaseX = engine.activePlayerBase.first,
                playerBaseY = engine.activePlayerBase.second,
                gattaBaseX = engine.activeGattaBase.first,
                gattaBaseY = engine.activeGattaBase.second,
            ),
        )
        scope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                WarCheckpointStore.save(context, checkpoint)
            }
        }
    }

    // 读取 boardVersion 使这些派生值在每次行动后重新计算。
    // 引擎状态不是 Compose State，否则这里会一直读到首次组合时的旧值。
    val visible = androidx.compose.runtime.remember(engine, boardVersion) {
        WarVision.visibleTiles(board, engine.state.units, WarSide.PLAYER)
    }
    // 敌方空中目标：被防空雷达锁定的给出确切位置，其余只给一片可能区域。
    // 棋盘绘制与攻击高亮都从这里取，避免「看得见」和「打得着」各算一套。
    val airContacts = androidx.compose.runtime.remember(engine, boardVersion) {
        WarVision.airContacts(board, engine.state.units, WarSide.PLAYER)
    }

    fun refreshSelection(unit: UnitState?) {
        selected = unit
        if (unit == null) {
            reachable = emptyMap(); attackable = emptySet(); return
        }
        reachable = WarMovement.reachable(unit, board, engine.state.units)
        val type = UnitCatalog.byId(unit.typeId)
        // 只有能被自己察觉的敌人才可以打：
        // 地面单位抬头看不见空中目标，就不该出现「打向空气」的高亮。
        val perceived = WarVision.perceptibleEnemies(board, engine.state.units, WarSide.PLAYER)
        attackable = perceived
            .filter { enemy ->
                type != null &&
                    board.distance(unit.x, unit.y, enemy.x, enemy.y) <=
                    WarCombat.effectiveRange(type, unit, board) &&
                    WarCombat.canAttack(unit, enemy, board)
            }
            .map { it.x to it.y }
            .toSet()
    }

    fun tapCell(x: Int, y: Int) {
        val current = selected
        // 一格可能同时站着地面单位和空中单位，因此要先取出全部，
        // 再优先挑「不是当前选中那个」——这样连点同一格能在两者间轮流切换，
        // 否则叠在一起后，底下那个永远点不出来。
        val occupants = engine.state.units.filter { it.hp > 0 && it.x == x && it.y == y }
        val occupant = occupants.firstOrNull { it.ref != current?.ref } ?: occupants.firstOrNull()

        // 点敌方单位 → 攻击
        if (current != null && occupant != null && occupant.side != current.side) {
            val action = io.gatta.core.gift.war.WarAction.Attack(
                round = engine.round,
                side = WarSide.PLAYER,
                unitRef = current.ref,
                targetRef = occupant.ref,
                damage = 0,
                targetRemainingHp = occupant.hp,
            )
            val rejected = engine.apply(action)
            if (rejected == null) persistCheckpoint() else message = rejected
            boardVersion++
            refreshSelection(null)
            return
        }
        // 点可达格 → 移动
        //
        // 这一步必须排在「点己方单位 → 选中」之前：
        // 空中单位可以停在己方地面单位所在的格子上，而那个格子里有别的东西，
        // 先判「有己方单位就选中」的话，飞机永远飞不过去——
        // 手指点下去只会切到地面单位身上。
        // 地面单位的可达格本来就不含任何有人的格子，提前判不会误吞「选中」。
        if (current != null && (x to y) in reachable) {
            val action = io.gatta.core.gift.war.WarAction.Move(
                round = engine.round,
                side = WarSide.PLAYER,
                unitRef = current.ref,
                fromX = current.x, fromY = current.y,
                toX = x, toY = y,
            )
            val rejected = engine.apply(action)
            if (rejected == null) persistCheckpoint() else message = rejected
            boardVersion++
            refreshSelection(null)
            return
        }
        // 点己方单位 → 选中
        if (occupant != null && occupant.side == WarSide.PLAYER) {
            refreshSelection(occupant)
            return
        }
        refreshSelection(null)
    }

    // 文案在 Composable 作用域内取好，供回调使用：
    // stringResource 只能在 @Composable 中调用，不能出现在 onClick 里。
    val aiActedText = stringResource(R.string.war_ai_acted)

    /**
     * 结束一局并落盘。
     *
     * 记录必须在这里写，而不是等界面销毁时写：
     * 界面随时可能被系统回收，那时再存就来不及了。
     * 落盘失败的后果是「少一条记录」，不该反过来影响对局结果，
     * 因此这里吞掉异常，但留一条日志。
     */
    fun finishWith(result: WarResult) {
        if (finished != null) return
        finished = result
        val record = WarRecord(
            id = recordId,
            startedAt = startedAt,
            finishedAt = System.currentTimeMillis(),
            playerSide = WarSide.PLAYER,
            result = result,
            opening = "",
            actions = engine.actions(),
            finalSnapshot = engine.snapshot(),
        )
        // 落盘与画像更新都放到 IO 线程：
        // 一局的行动序列可能有上千条，序列化成 JSON 再写文件在主线程会明显卡顿。
        // 先在这里把记录组装好（纯内存操作，很快），再整体交给后台线程。
        scope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    WarRecordStore.save(context, record)
                    // 这局已经收尾，断点必须清掉：
                    // 留着的话，下次启动会把它当成「一局没打完」而要求恢复。
                    WarCheckpointStore.clear(context, recordId)
                    // 记录落盘后立即更新画像：这一局的打法应该马上计入判断，
                    // 而不是等下一次打开记录页才生效。
                    val profile = WarAnalyzer.update(WarProfileStore.load(context), record)
                    WarProfileStore.save(context, profile)
                }.onFailure { AndroidAgentLogger.warn("war record save failed: ${it.message}") }
            }
        }
        onFinish(result)
    }

    fun endTurn() {
        // 模型一次思考可能要几十秒，这段时间里再点「结束回合」会把同一个回合
        // 提交两遍，第二遍必然被引擎判成回合不符，只会弹一句莫名其妙的错误。
        if (aiThinking) return
        aiThinking = true
        scope.launch {
            try {
                val actions = router.endPlayerTurn(aiDriver)
                // 收尾用的 EndTurn 现在也算一条行动，所以「只收尾没动手」是 size <= 1。
                message = if (actions.size <= 1) AppStrings.get(R.string.wgs_000) else aiActedText
                boardVersion++
                persistCheckpoint()
                engine.outcome()?.let { finishWith(it) }
            } finally {
                aiThinking = false
            }
        }
    }

    // 引擎状态不是 Compose State，直接读它不会触发重组。
    // 这里以 boardVersion 为键做一次快照：
    // 每次行动后版本号自增，下面的 rendering 就会拿到新的快照对象，
    // Compose 也就能检测到「传入值变了」而重新绘制。
    val snapshot = androidx.compose.runtime.remember(boardVersion) { engine.state }

    MiuixScaffoldPage(
        title = stringResource(R.string.war_title),
        onBack = onBack,
        actions = {
            TextButton(
                text = stringResource(R.string.war_surrender),
                onClick = {
                    engine.surrender(WarSide.PLAYER)
                    engine.outcome()?.let { finishWith(it) }
                },
            )
        },
    ) {
        item {
            Box(Modifier.fillMaxWidth().height(420.dp)) {
                WarBoardView(
                    board = board,
                    snapshot = snapshot,
                    visible = visible,
                    airContacts = airContacts,
                    playerBase = engine.activePlayerBase,
                    gattaBase = engine.activeGattaBase,
                    selected = selected?.let { it.x to it.y },
                    reachable = reachable,
                    attackable = attackable,
                    onTap = ::tapCell,
                    modifier = Modifier.fillMaxWidth().height(420.dp),
                )
            }
        }
        item {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(
                            R.string.war_status,
                            engine.round,
                            snapshot.playerResources,
                            snapshot.gattaResources,
                        ),
                        style = MiuixTheme.textStyles.body2,
                    )
                }
                message?.let {
                    Text(
                        text = it,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                TextButton(
                    // 思考中的文案直接写在代码里，不再新增字符串资源：
                    // 这是一句状态提示，不值得为它多维护三份 strings.xml。
                    text = if (aiThinking) AppStrings.get(R.string.wgs_001) else stringResource(R.string.war_end_turn),
                    onClick = ::endTurn,
                    enabled = !aiThinking,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
                finished?.let { result ->
                    Text(
                        text = when (result) {
                            WarResult.PLAYER_WIN -> stringResource(R.string.war_result_win)
                            WarResult.GATTA_WIN -> stringResource(R.string.war_result_lose)
                            WarResult.DRAW -> stringResource(R.string.war_result_draw)
                            WarResult.ABANDONED -> stringResource(R.string.war_result_abandoned)
                        },
                        style = MiuixTheme.textStyles.title4,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                // 部署区：点一个单位即在大本营旁尝试招募。
                Text(
                    text = stringResource(R.string.war_deploy_hint),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(top = 16.dp),
                )
                UnitCatalog.all.forEach { type ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${type.displayName}（${type.cost}）",
                            style = MiuixTheme.textStyles.body2,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            text = stringResource(R.string.war_recruit),
                            onClick = {
                                val base = engine.activePlayerBase
                                val spot = listOf(
                                    base.first to base.second + 1,
                                    base.first + 1 to base.second,
                                    base.first - 1 to base.second,
                                    base.first to base.second - 1,
                                ).firstOrNull { (x, y) ->
                                    board.inBounds(x, y) &&
                                        snapshot.units.none { u -> u.hp > 0 && u.x == x && u.y == y }
                                }
                                if (spot == null) {
                                    message = AppStrings.get(R.string.wgs_002)
                                } else {
                                    val action = io.gatta.core.gift.war.WarAction.Recruit(
                                        round = engine.round,
                                        side = WarSide.PLAYER,
                                        unitId = type.id,
                                        x = spot.first,
                                        y = spot.second,
                                    )
                                    val rejected = engine.apply(action)
                                    if (rejected == null) persistCheckpoint() else message = rejected
                                    boardVersion++
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}
