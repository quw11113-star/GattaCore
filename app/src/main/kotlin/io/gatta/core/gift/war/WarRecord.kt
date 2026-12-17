package io.gatta.core.gift.war

/**
 * 一局对战的完整记录。
 *
 * 设计原则：**只记录行动，不记录渲染结果**。
 * 棋盘、单位位置、血量都能由「初始种子 + 行动序列」完整重放出来，
 * 因此存档体积小、可校验、也便于事后复盘「第几回合走错了」。
 *
 * 记录分为两部分：
 * - [opening]：开局时定下的策略脚本，用于复盘「当时是怎么想的」。
 * - [actions]：每个行动一条，按时间顺序。
 */
internal data class WarRecord(
    /** 本局唯一标识，同时作为地图随机种子。 */
    val id: String,
    val startedAt: Long,
    val finishedAt: Long? = null,
    /** 对手是人类时为 [WarSide.PLAYER]，对手是 AI 时为 [WarSide.GATTA]。 */
    val playerSide: WarSide,
    val result: WarResult? = null,
    /** 开局定下的策略脚本原文；复盘时能看到当时的判断。 */
    val opening: String = "",
    /** 中途改写脚本的记录；为空表示整局只用开局脚本。 */
    val revision: WarRevision? = null,
    val actions: List<WarAction> = emptyList(),
    /** 结束时双方存活单位与建筑数，便于快速判断局势。 */
    val finalSnapshot: WarSnapshot? = null,
)

/** 交战双方。 */
internal enum class WarSide { PLAYER, GATTA }

/** 一局的结果。 */
internal enum class WarResult { PLAYER_WIN, GATTA_WIN, DRAW, ABANDONED }

/**
 * 一次策略改写。
 *
 * 只允许一次，因此用单独类型承载而不是放进列表：
 * 让「还有没有改写机会」这件事在类型上就明确，不需要额外布尔字段。
 */
internal data class WarRevision(
    /** 在第几回合触发改写。 */
    val atRound: Int,
    /** 触发改写时看到的局势描述。 */
    val reason: String,
)

/**
 * 一个回合内的单个行动。
 *
 * 之所以拆成细粒度行动而不是「一整回合的快照」，
 * 是因为复盘时真正想知道的是「他为什么把火炮放在这里」，
 * 单条行动才能回答这个问题。
 */
internal sealed interface WarAction {
    val round: Int

    /** 招募一个单位。 */
    data class Recruit(
        override val round: Int,
        val side: WarSide,
        val unitId: String,
        val x: Int,
        val y: Int,
    ) : WarAction

    /** 移动。 */
    data class Move(
        override val round: Int,
        val side: WarSide,
        val unitRef: String,
        val fromX: Int,
        val fromY: Int,
        val toX: Int,
        val toY: Int,
    ) : WarAction

    /** 攻击。伤害值也记下来，便于事后核对结算是否一致。 */
    data class Attack(
        override val round: Int,
        val side: WarSide,
        val unitRef: String,
        val targetRef: String,
        val damage: Int,
        val targetRemainingHp: Int,
    ) : WarAction

    /** 占领建筑。 */
    data class Capture(
        override val round: Int,
        val side: WarSide,
        val unitRef: String,
        val x: Int,
        val y: Int,
    ) : WarAction

    /** 回合结束。用于在时间轴上分隔双方操作。 */
    data class EndTurn(
        override val round: Int,
        val side: WarSide,
    ) : WarAction
}

/** 结束时的局势快照，用于列表页展示而不必重放整局。 */
internal data class WarSnapshot(
    val playerUnits: Int,
    val playerBuildings: Int,
    val gattaUnits: Int,
    val gattaBuildings: Int,
    val rounds: Int,
    /** 玩家与 AI 的总体兵力比，>1 表示玩家占优。 */
    val strengthRatio: Float,
)
