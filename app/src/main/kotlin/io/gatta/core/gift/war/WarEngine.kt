package io.gatta.core.gift.war

/**
 * 一局对战的状态机。
 *
 * 只做规则判定，不碰界面、不碰网络、不碰存档——
 * 所有输入都是纯数据，所有输出都可以写入 [WarCheckpoint]。
 * 这样断点恢复、AI 接入、界面渲染三者互不干扰。
 */
internal class WarEngine(
    private val board: WarBoard,
    private val size: WarMapSize,
    initial: WarStateSnapshot,
    private val playerBase: Pair<Int, Int>,
    private val gattaBase: Pair<Int, Int>,
) {

    var state: WarStateSnapshot = initial
        private set

    /** 当前回合，从 1 开始，不设上限。 */
    var round: Int = 1
        private set

    var turn: WarSide = WarSide.PLAYER
        private set

    private val log = mutableListOf<WarAction>()

    /** 大本营的当前位置（可能因移动而改变）。 */
    var activePlayerBase: Pair<Int, Int> = playerBase
        private set
    var activeGattaBase: Pair<Int, Int> = gattaBase
        private set

    init {
        // 若初始快照里带了坐标（例如从存档恢复），以快照为准，
        // 否则沿用构造参数给的出生点。坐标 -1 表示未记录。
        if (initial.playerBaseX >= 0 && initial.playerBaseY >= 0) {
            activePlayerBase = initial.playerBaseX to initial.playerBaseY
        }
        if (initial.gattaBaseX >= 0 && initial.gattaBaseY >= 0) {
            activeGattaBase = initial.gattaBaseX to initial.gattaBaseY
        }
    }

    /** 本局行动记录，供战后复盘。 */
    fun actions(): List<WarAction> = log.toList()

    /** 大本营被摧毁的方；null 表示尚未分出胜负。 */
    private var destroyedSide: WarSide? = null

    /** 认输的那一方；null 表示无人认输。 */
    private var surrenderedSide: WarSide? = null

    /**
     * 在当前回合内执行一个行动。
     *
     * 返回 null 表示执行成功；返回字符串表示被拒绝及原因。
     * 拒绝时状态不变，调用方可直接提示玩家。
     */
    fun apply(action: WarAction): String? {
        if (outcome() != null) return "对局已结束"
        if (action.round != round) return "行动回合不符（当前第 $round 回合）"

        return when (action) {
            is WarAction.Recruit -> applyRecruit(action)
            is WarAction.Move -> applyMove(action)
            is WarAction.Attack -> applyAttack(action)
            is WarAction.Capture -> applyCapture(action)
            is WarAction.EndTurn -> applyEndTurn(action)
        }
    }

    private fun applyRecruit(action: WarAction.Recruit): String? {
        if (action.side != turn) return "现在不是 ${action.side} 的回合"
        val type = UnitCatalog.byId(action.unitId) ?: return "未知单位：${action.unitId}"
        val cell = board.terrainAt(action.x, action.y) ?: return "坐标越界"
        if (!UnitCatalog.canEnter(type, cell)) return "${type.displayName} 无法部署在此地形"

        val occupant = state.units.firstOrNull { it.hp > 0 && it.x == action.x && it.y == action.y }
        // 空中单位可以与地面单位同格；同类重叠一律禁止。
        if (occupant != null && !(type.movement == MovementType.AIR) && !(occupantTypeIsAir(occupant))) {
            return "该格已有单位"
        }
        if (occupant != null && occupantTypeIsAir(occupant) && type.movement == MovementType.AIR) {
            return "该格已有空中单位"
        }

        val resources = if (action.side == WarSide.PLAYER) state.playerResources else state.gattaResources
        if (resources < type.cost) return "资源不足（需要 ${type.cost}，现有 $resources）"

        // 只能在己方大本营两格范围内补员，避免任何位置凭空出兵。
        val base = if (action.side == WarSide.PLAYER) activePlayerBase else activeGattaBase
        if (board.distance(base.first, base.second, action.x, action.y) > DEPLOY_RADIUS) {
            return "只能在大本营 $DEPLOY_RADIUS 格范围内部署"
        }

        val ref = "${action.side.name.lowercase()}-${action.unitId}-${state.units.size + 1}"
        state = state.copy(
            units = state.units + UnitState(
                ref = ref,
                typeId = type.id,
                side = action.side,
                x = action.x,
                y = action.y,
                hp = type.hp,
                hasMoved = true,
                hasAttacked = true,
            ),
            playerResources = if (action.side == WarSide.PLAYER) resources - type.cost else state.playerResources,
            gattaResources = if (action.side == WarSide.GATTA) resources - type.cost else state.gattaResources,
        )
        log += action
        return null
    }

    private fun occupantTypeIsAir(unit: UnitState): Boolean =
        UnitCatalog.byId(unit.typeId)?.movement == MovementType.AIR

    private fun applyMove(action: WarAction.Move): String? {
        if (action.side != turn) return "现在不是 ${action.side} 的回合"
        val unit = state.units.firstOrNull { it.ref == action.unitRef } ?: return "找不到该单位"
        if (unit.side != action.side) return "不能操作对方单位"
        if (unit.hp <= 0) return "该单位已阵亡"
        if (unit.hasMoved) return "该单位本回合已移动"

        val reachableMap = WarMovement.reachable(unit, board, state.units)
        // 只校验可达性，具体步数不参与后续逻辑，因此不对返回值另作处理。
        if (reachableMap[action.toX to action.toY] == null) {
            return "该位置本回合无法到达"
        }

        val moved = unit.copy(
            x = action.toX,
            y = action.toY,
            hasMoved = true,
            // 移动后不能攻击，除非单位射程大于 1（远程单位可以边走边打）。
            hasAttacked = unit.hasAttacked || (UnitCatalog.byId(unit.typeId)?.attackRange ?: 1) <= 1,
        )
        state = state.copy(units = state.units.map { if (it.ref == moved.ref) moved else it })
        log += action.copy(round = round)
        return null
    }

    private fun applyAttack(action: WarAction.Attack): String? {
        if (action.side != turn) return "现在不是 ${action.side} 的回合"
        val attacker = state.units.firstOrNull { it.ref == action.unitRef } ?: return "找不到攻击方"
        val defender = state.units.firstOrNull { it.ref == action.targetRef } ?: return "找不到目标"
        if (attacker.side != action.side) return "不能操作对方单位"
        if (attacker.side == defender.side) return "不能攻击己方单位"
        if (attacker.hasAttacked) return "该单位本回合已攻击"
        if (attacker.hp <= 0) return "攻击方已阵亡"

        val result = WarCombat.resolve(attacker, defender, board)
        if (!result.ok) return result.failure

        val updatedDefender = defender.copy(hp = result.remainingHp)
        state = state.copy(
            units = state.units.map { unit ->
                when (unit.ref) {
                    attacker.ref -> unit.copy(hasAttacked = true, hasMoved = true)
                    updatedDefender.ref -> updatedDefender
                    else -> unit
                }
            }.filterNot { it.hp <= 0 },
        )
        log += action.copy(
            round = round,
            damage = result.damage,
            targetRemainingHp = result.remainingHp,
        )

        // 大本营位置上的单位若被清空且该格属于大本营，判定为攻破。
        if (result.killed) checkBaseFall(updatedDefender)
        return null
    }

    private fun checkBaseFall(unit: UnitState) {
        if (unit.x == activePlayerBase.first && unit.y == activePlayerBase.second) {
            if (isBaseUndefended(WarSide.PLAYER)) destroyedSide = WarSide.PLAYER
        }
        if (unit.x == activeGattaBase.first && unit.y == activeGattaBase.second) {
            if (isBaseUndefended(WarSide.GATTA)) destroyedSide = WarSide.GATTA
        }
    }

    /** 大本营格子上是否还有其他己方单位守着。 */
    private fun isBaseUndefended(side: WarSide): Boolean {
        val base = if (side == WarSide.PLAYER) activePlayerBase else activeGattaBase
        return state.units.none { it.side == side && it.hp > 0 && it.x == base.first && it.y == base.second }
    }

    private fun applyCapture(action: WarAction.Capture): String? {
        if (action.side != turn) return "现在不是 ${action.side} 的回合"
        val unit = state.units.firstOrNull { it.ref == action.unitRef } ?: return "找不到该单位"
        val type = UnitCatalog.byId(unit.typeId) ?: return "未知单位类型"
        if (!type.canCapture) return "${type.displayName} 无法占领"

        val building = state.buildings.firstOrNull { it.x == action.x && it.y == action.y }
            ?: return "该格不是可占领建筑"
        if (building.owner == action.side) return "该建筑已属己方"

        // 占领进度每次推进 50，两回合拿下一个据点。
        val progress = (building.progress + CAPTURE_STEP).coerceAtMost(100)
        val owner = if (progress >= 100) action.side else building.owner
        state = state.copy(
            buildings = state.buildings.map { b ->
                if (b.x == action.x && b.y == action.y) b.copy(progress = progress, owner = owner) else b
            },
        )
        log += action
        return null
    }

    private fun applyEndTurn(action: WarAction.EndTurn): String? {
        if (action.side != turn) return "现在不是 ${action.side} 的回合"
        if (action.side == WarSide.PLAYER) {
            turn = WarSide.GATTA
        } else {
            // 双方都结束 → 进入下一回合，重置行动状态并结算收入。
            turn = WarSide.PLAYER
            round += 1
            state = state.copy(
                units = state.units.map { it.copy(hasMoved = false, hasAttacked = false) },
                playerResources = state.playerResources + incomeOf(WarSide.PLAYER),
                gattaResources = state.gattaResources + incomeOf(WarSide.GATTA),
            )
        }
        log += action.copy(round = round)
        return null
    }

    /** 每回合收入 = 基础值 + 己方建筑数 × 系数。 */
    private fun incomeOf(side: WarSide): Int {
        val owned = state.buildings.count { it.owner == side }
        return BASE_INCOME + owned * BUILDING_INCOME
    }

    /** 当前对局结果；null 表示仍在进行。 */
    fun outcome(): WarResult? = when {
        surrenderedSide == WarSide.PLAYER -> WarResult.GATTA_WIN
        surrenderedSide == WarSide.GATTA -> WarResult.PLAYER_WIN
        destroyedSide == WarSide.PLAYER -> WarResult.GATTA_WIN
        destroyedSide == WarSide.GATTA -> WarResult.PLAYER_WIN
        else -> null
    }

    /** 认输。任一方都可调用，包括 AI。 */
    fun surrender(side: WarSide) {
        surrenderedSide = side
    }

    /**
     * 移动大本营。
     *
     * 只允许走 3 格以内、且目标格必须是可通行的空地。
     * 每方各有 [WarStateSnapshot.playerBaseMoves] 次机会，
     * 用尽后大本营固定在原地——这让「躲」成为一种有限资源，
     * 而不是无限拖延。
     */
    fun moveBase(side: WarSide, toX: Int, toY: Int): String? {
        val remaining = if (side == WarSide.PLAYER) state.playerBaseMoves else state.gattaBaseMoves
        if (remaining <= 0) return "大本营已无移动次数"
        val current = if (side == WarSide.PLAYER) activePlayerBase else activeGattaBase
        if (board.distance(current.first, current.second, toX, toY) > BASE_MOVE_RANGE) {
            return "大本营最多移动 $BASE_MOVE_RANGE 格"
        }
        val terrain = board.terrainAt(toX, toY) ?: return "坐标越界"
        if (terrain == Terrain.WATER) return "大本营不能移动到水域"
        if (state.units.any { it.hp > 0 && it.x == toX && it.y == toY }) return "该格已有单位"

        val newPlayer = if (side == WarSide.PLAYER) toX to toY else activePlayerBase
        val newGatta = if (side == WarSide.GATTA) toX to toY else activeGattaBase
        state = state.copy(
            playerBaseMoves = if (side == WarSide.PLAYER) remaining - 1 else state.playerBaseMoves,
            gattaBaseMoves = if (side == WarSide.GATTA) remaining - 1 else state.gattaBaseMoves,
            // 坐标写进状态，保证存档与恢复后位置不丢。
            playerBaseX = newPlayer.first,
            playerBaseY = newPlayer.second,
            gattaBaseX = newGatta.first,
            gattaBaseY = newGatta.second,
        )
        activePlayerBase = newPlayer
        activeGattaBase = newGatta
        return null
    }

    /** 结束时的局势快照，写入存档供列表展示。 */
    fun snapshot(): WarSnapshot {
        val playerUnits = state.units.count { it.side == WarSide.PLAYER && it.hp > 0 }
        val gattaUnits = state.units.count { it.side == WarSide.GATTA && it.hp > 0 }
        val ratio = if (gattaUnits == 0) 99f else playerUnits.toFloat() / gattaUnits
        return WarSnapshot(
            playerUnits = playerUnits,
            playerBuildings = state.buildings.count { it.owner == WarSide.PLAYER },
            gattaUnits = gattaUnits,
            gattaBuildings = state.buildings.count { it.owner == WarSide.GATTA },
            rounds = round,
            strengthRatio = ratio,
        )
    }

    private companion object {
        /** 大本营两格内可补员。 */
        const val DEPLOY_RADIUS = 2
        /** 每次占领推进的进度。 */
        const val CAPTURE_STEP = 50
        /** 每回合基础收入。 */
        const val BASE_INCOME = 120
        /** 每座建筑的额外收入。 */
        const val BUILDING_INCOME = 30
        /** 大本营单次可移动格数。 */
        const val BASE_MOVE_RANGE = 3
    }
}
