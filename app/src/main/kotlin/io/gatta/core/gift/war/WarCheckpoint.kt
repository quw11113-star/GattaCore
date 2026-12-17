package io.gatta.core.gift.war

import org.json.JSONArray
import org.json.JSONObject

/**
 * 一局对战的可恢复状态。
 *
 * 设计依据：断线时必须能回到一个「已知完整」的时点，
 * 而不是停在某个说不清的中间态。因此这里同时保存两份：
 *
 * - [lastStable]：上一回合结束时拍下的完整快照，永远是一个可用的起点。
 * - [current]：正在进行的这一回合，可能尚未落定。
 *
 * 断线时框架丢弃 [current]，从 [lastStable] 继续；
 * 回合正常走完后才把 [current] 提升为新的 [lastStable]。
 *
 * 每个状态都带 [step]，用于识别重复送达：
 * 重连后如果收到的回复 step 与当前回合不符，直接丢弃，
 * 避免同一步被执行两次而产生不同结果、额外消耗额度。
 */
internal data class WarCheckpoint(
    val recordId: String,
    /** 单调递增的步号。每次状态推进 +1，永不复用。 */
    val step: Int,
    /** 当前回合序号，从 1 开始。 */
    val round: Int,
    /** 轮到谁行动。 */
    val turn: WarSide,
    /** 上一回合结束时的完整快照；null 表示还没走出第一回合。 */
    val lastStable: WarStateSnapshot? = null,
    /** 正在推进中的快照，可能为 null。 */
    val current: WarStateSnapshot? = null,
    /** 当前等待谁响应。null 表示无需等待，框架可自行推进。 */
    val awaiting: WarSide? = null,
    /** 等待开始的时间戳，用于判断超时。 */
    val awaitingSince: Long = 0L,
    /** 断线时写入的原因；非空表示这局需要人工或自动恢复。 */
    val interruptedReason: String? = null,
) {
    /** 是否可以安全恢复：必须有稳定快照。 */
    val canResume: Boolean get() = lastStable != null

    /**
     * 回退到上一个稳定状态。
     *
     * 只丢弃 current，保留 lastStable 与步号，
     * 步号不回收是为了让「重复送达」的旧回复永远匹配不上。
     */
    fun rollback(reason: String): WarCheckpoint = copy(
        current = null,
        awaiting = null,
        awaitingSince = 0L,
        interruptedReason = reason,
    )

    /** 回合正常结束：把 current 提升为新的稳定快照。 */
    fun commit(nextRound: Int, nextTurn: WarSide): WarCheckpoint {
        val settled = current ?: lastStable ?: return this
        return copy(
            step = step + 1,
            round = nextRound,
            turn = nextTurn,
            lastStable = settled,
            current = null,
            awaiting = null,
            awaitingSince = 0L,
            interruptedReason = null,
        )
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("recordId", recordId)
        put("step", step)
        put("round", round)
        put("turn", turn.name)
        lastStable?.let { put("lastStable", it.toJson()) }
        current?.let { put("current", it.toJson()) }
        awaiting?.let { put("awaiting", it.name) }
        put("awaitingSince", awaitingSince)
        interruptedReason?.let { put("interruptedReason", it) }
    }

    companion object {
        fun from(json: JSONObject): WarCheckpoint = WarCheckpoint(
            recordId = json.getString("recordId"),
            step = json.getInt("step"),
            round = json.getInt("round"),
            turn = WarSide.valueOf(json.getString("turn")),
            lastStable = json.optJSONObject("lastStable")?.let { parseWarStateSnapshot(it) },
            current = json.optJSONObject("current")?.let { parseWarStateSnapshot(it) },
            awaiting = json.optString("awaiting").takeIf { it.isNotBlank() && it != "null" }
                ?.let { runCatching { WarSide.valueOf(it) }.getOrNull() },
            awaitingSince = json.optLong("awaitingSince"),
            interruptedReason = json.optString("interruptedReason").takeIf { it.isNotBlank() },
        )

        fun fresh(recordId: String): WarCheckpoint = WarCheckpoint(
            recordId = recordId,
            step = 0,
            round = 1,
            turn = WarSide.PLAYER,
        )
    }
}

/**
 * 某一时刻的完整战场快照。
 *
 * 只需要能重建棋盘上的东西即可，不包含渲染信息、界面状态或视野计算结果——
 * 视野每次都能由「谁在什么位置」重新算出，存下来反而会与真实状态不一致。
 */
internal data class WarStateSnapshot(
    val units: List<UnitState>,
    val buildings: List<BuildingState>,
    /** 双方资源。 */
    val playerResources: Int,
    val gattaResources: Int,
    /** 大本营剩余可移动次数，各自独立计算。 */
    val playerBaseMoves: Int,
    val gattaBaseMoves: Int,
    /**
     * 双方大本营当前坐标。
     *
     * 必须进快照：大本营可以被移动，若只存在引擎内存里，
     * 存档恢复后就会回到出生点，之前两次移动等于白费。
     */
    val playerBaseX: Int = -1,
    val playerBaseY: Int = -1,
    val gattaBaseX: Int = -1,
    val gattaBaseY: Int = -1,
)

/** 棋盘上的一个单位。 */
internal data class UnitState(
    /** 本局内唯一且稳定的引用名，存档与行动记录都用它定位。 */
    val ref: String,
    val typeId: String,
    val side: WarSide,
    val x: Int,
    val y: Int,
    val hp: Int,
    /** 本回合是否已行动过，回合切换时全部重置。 */
    val hasMoved: Boolean = false,
    val hasAttacked: Boolean = false,
)

/** 大本营之外的可占领建筑。 */
internal data class BuildingState(
    val x: Int,
    val y: Int,
    /** 当前归属；null 表示中立。 */
    val owner: WarSide? = null,
    /** 占领进度 0–100，达到 100 则归占领方所有。 */
    val progress: Int = 0,
)

// ── 序列化 ──────────────────────────────────────────────

private fun UnitState.toJson(): JSONObject = JSONObject().apply {
    put("ref", ref); put("typeId", typeId); put("side", side.name)
    put("x", x); put("y", y); put("hp", hp)
    put("hasMoved", hasMoved); put("hasAttacked", hasAttacked)
}

private fun unitFrom(json: JSONObject): UnitState = UnitState(
    ref = json.getString("ref"),
    typeId = json.getString("typeId"),
    side = WarSide.valueOf(json.getString("side")),
    x = json.getInt("x"), y = json.getInt("y"),
    hp = json.getInt("hp"),
    hasMoved = json.optBoolean("hasMoved"),
    hasAttacked = json.optBoolean("hasAttacked"),
)

private fun BuildingState.toJson(): JSONObject = JSONObject().apply {
    put("x", x); put("y", y)
    owner?.let { put("owner", it.name) }
    put("progress", progress)
}

private fun buildingFrom(json: JSONObject): BuildingState = BuildingState(
    x = json.getInt("x"), y = json.getInt("y"),
    owner = json.optString("owner").takeIf { it.isNotBlank() && it != "null" }
        ?.let { runCatching { WarSide.valueOf(it) }.getOrNull() },
    progress = json.optInt("progress"),
)

internal fun WarStateSnapshot.toJson(): JSONObject = JSONObject().apply {
    put("units", JSONArray().apply { units.forEach { put(it.toJson()) } })
    put("buildings", JSONArray().apply { buildings.forEach { put(it.toJson()) } })
    put("playerResources", playerResources)
    put("gattaResources", gattaResources)
    put("playerBaseMoves", playerBaseMoves)
    put("gattaBaseMoves", gattaBaseMoves)
    put("playerBaseX", playerBaseX)
    put("playerBaseY", playerBaseY)
    put("gattaBaseX", gattaBaseX)
    put("gattaBaseY", gattaBaseY)
}

internal fun parseWarStateSnapshot(json: JSONObject): WarStateSnapshot {
    val unitsJson = json.optJSONArray("units") ?: JSONArray()
    val buildingsJson = json.optJSONArray("buildings") ?: JSONArray()
    return WarStateSnapshot(
        units = (0 until unitsJson.length()).mapNotNull { i ->
            unitsJson.optJSONObject(i)?.let(::unitFrom)
        },
        buildings = (0 until buildingsJson.length()).mapNotNull { i ->
            buildingsJson.optJSONObject(i)?.let(::buildingFrom)
        },
        playerResources = json.optInt("playerResources"),
        gattaResources = json.optInt("gattaResources"),
        playerBaseMoves = json.optInt("playerBaseMoves", 2),
        gattaBaseMoves = json.optInt("gattaBaseMoves", 2),
        playerBaseX = json.optInt("playerBaseX", -1),
        playerBaseY = json.optInt("playerBaseY", -1),
        gattaBaseX = json.optInt("gattaBaseX", -1),
        gattaBaseY = json.optInt("gattaBaseY", -1),
    )
}
