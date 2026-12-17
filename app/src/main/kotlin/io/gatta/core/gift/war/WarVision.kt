package io.gatta.core.gift.war

/**
 * 视野计算。
 *
 * 规则只有一条：**以单位为中心的圆形范围**，用曼哈顿距离判定，
 * 因此视野呈现菱形而不是正方形——这和移动、射程用的是同一套距离度量，
 * 玩家在心里换算时不需要切换两套算法。
 *
 * 遮挡考虑：
 * - 树林自身会降低 1 点视野强度（站在林地里的单位看得更近）。
 * - 高地提供 +1 视野，站得高看得远。
 * - 不做视线遮挡（山体后看不见）——在格子制的小地图上，
 *   视线遮挡带来的挫败感远大于策略收益，玩家会因为「明明在旁边却看不见」而恼火。
 */
internal object WarVision {

    /**
     * 系统熵池。
     *
     * 模糊区域必须真随机：如果用可预测的种子，玩家能把周围候选坐标逐个
     * 代入同一套算法，看哪个能复现出屏幕上的问号区域，从而精确定位飞机。
     * SecureRandom 走内核 CSPRNG，反推不出种子。
     */
    private val entropy = java.security.SecureRandom()

    /** 某单位实际能看多远。 */
    fun visionOf(unit: UnitState, board: WarBoard): Int {
        val base = UnitCatalog.byId(unit.typeId)?.vision ?: 1
        return when (board.terrainAt(unit.x, unit.y)) {
            Terrain.FOREST -> (base - 1).coerceAtLeast(1)
            Terrain.HIGHLAND -> base + 1
            else -> base
        }
    }

    /**
     * 某一方当前能看见的全部格子。
     *
     * 空中单位的视野不受地形影响，但仍受自身基础视野限制：
     * 飞机看得远是因为飞得高，不是因为它能透视。
     */
    fun visibleTiles(
        board: WarBoard,
        units: List<UnitState>,
        side: WarSide,
    ): Set<Pair<Int, Int>> {
        val visible = HashSet<Pair<Int, Int>>()
        units.filter { it.side == side && it.hp > 0 }.forEach { unit ->
            val range = visionOf(unit, board)
            for (dy in -range..range) {
                for (dx in -range..range) {
                    val x = unit.x + dx
                    val y = unit.y + dy
                    if (!board.inBounds(x, y)) continue
                    if (board.distance(unit.x, unit.y, x, y) <= range) visible += x to y
                }
            }
        }
        return visible
    }

    /**
     * 某一方是否具备察觉空中目标的能力。
     *
     * 只要有一个带 [UnitType.canSeeAir] 的单位还活着就算——
     * 防空雷达是共享的，不必让每一支小队都抬头看天。
     */
    fun canPerceiveAir(units: List<UnitState>, side: WarSide): Boolean = units.any { unit ->
        unit.side == side && unit.hp > 0 &&
            UnitCatalog.byId(unit.typeId)?.canSeeAir == true
    }

    /** 某一方的全部对空单位（雷达站），视野即雷达半径。 */
    private fun radarsOf(units: List<UnitState>, side: WarSide): List<UnitState> = units.filter {
        it.side == side && it.hp > 0 && UnitCatalog.byId(it.typeId)?.canSeeAir == true
    }

    /**
     * 某个空中目标是否被某一方的雷达精确锁定。
     *
     * 判据是「落在某个对空单位的视野内」，而不是「己方存在对空单位」：
     * 雷达有覆盖范围，离得远的飞机只能看到一片模糊的告警，看不到确切的格子。
     */
    fun isAirLockedBy(
        board: WarBoard,
        units: List<UnitState>,
        side: WarSide,
        air: UnitState,
    ): Boolean = radarsOf(units, side).any { radar ->
        val radius = UnitCatalog.byId(radar.typeId)?.vision ?: 0
        board.distance(radar.x, radar.y, air.x, air.y) <= radius
    }

    private fun isAirUnit(unit: UnitState): Boolean =
        UnitCatalog.byId(unit.typeId)
            ?.let { UnitCatalog.targetClassOf(it) == TargetClass.AIR } == true

    /**
     * 某一方当前观察到的全部敌方空中目标。
     *
     * 与陆军视野的差别只在精度，不在有无：
     * 飞机从头顶飞过是一定会被注意到的，只是说不清在哪一格。
     * 因此这里不复用 [perceptibleEnemies] 的「看不见就整条剔除」，
     * 那会让对方的空军变成隐形单位，玩家连「有飞机来了」都不知道。
     *
     * [seed] 为 null 时从系统熵池取一个真随机种子（SecureRandom）：
     * 模糊区域必须不可预测，否则玩家能把候选坐标逐个代入算法反推出真实位置。
     * 显式传 seed 只用于测试复现，正常对局不应传。
     */
    fun airContacts(
        board: WarBoard,
        units: List<UnitState>,
        side: WarSide,
        seed: Long? = null,
    ): List<AirContact> {
        val visible = visibleTiles(board, units, side)
        val shuffled = seed ?: entropy.nextLong()
        return units
            .filter { it.side != side && it.hp > 0 && isAirUnit(it) }
            .filter { (it.x to it.y) in visible }
            .map { air ->
                val locked = isAirLockedBy(board, units, side, air)
                AirContact(
                    exactCell = if (locked) air.x to air.y else null,
                    guessCells = if (locked) emptySet() else guessRegion(air, board, visible, shuffled),
                )
            }
    }

    /**
     * 推断出来的可能区域。
     *
     * 三条约束：
     * - 必须包含真实位置，否则以后真被雷达锁定时会出现「区域里根本没有」的矛盾。
     * - 形状不规整：从周围候选格里随机抽取，而不是画一个整齐的方框。
     * - 真实位置不落在正中心：抽取是随机的，重心自然偏移，
     *   因此玩家没法靠「区域的几何中心」反推。
     *
     * 随机源必须是**不可预测的熵**，不能用「引用名 + 坐标」这类确定性哈希：
     * 那种种子能反推——周围候选格只有二十来个，把每个坐标分别代入算法，
     * 看哪个能复现出看到的区域，就精确定位了飞机。等于问号白画。
     *
     * 稳定性由调用方负责：界面用 remember 缓存，同一回合内不会每帧重新抽。
     * 换回合或换格才重算，此时区域刷新一次，本来就该像重新听一次告警。
     */
    private fun guessRegion(
        air: UnitState,
        board: WarBoard,
        visible: Set<Pair<Int, Int>>,
        seed: Long,
    ): Set<Pair<Int, Int>> {
        val candidates = mutableListOf<Pair<Int, Int>>()
        for (dy in -2..2) {
            for (dx in -2..2) {
                val x = air.x + dx
                val y = air.y + dy
                if (!board.inBounds(x, y)) continue
                // 只在自己能看到的范围里猜：没人能给出视野外的坐标。
                if ((x to y) !in visible) continue
                candidates += x to y
            }
        }
        if (candidates.isEmpty()) return setOf(air.x to air.y)

        // 用 Kotlin 的 Random 而不是 java.util.Random：
        // MutableList.shuffle 的带随机源重载只接受 kotlin.random.Random，
        // 传 java.util.Random 会编译不过。
        // 同一个 seed 下掺入 ref 的哈希，让同批次的不同飞机抽出不同形状。
        val random = kotlin.random.Random(seed * 31L + air.ref.hashCode())
        candidates.shuffle(random)

        // 区域 3–5 格：太少等于直接点名，太多就等于没有信息。
        val wanted = (3 + random.nextInt(3)).coerceAtMost(candidates.size)
        val picked = LinkedHashSet<Pair<Int, Int>>()
        picked += air.x to air.y
        for (cell in candidates) {
            if (picked.size >= wanted) break
            picked += cell
        }
        return picked
    }

    /**
     * 某一方实际能察觉到、并且能动手的敌方单位。
     *
     * 与 [visibleTiles] 的区别：视野只是「能看到这块地」，
     * 而这里回答「能锁定的到底是谁」。敌方空中单位只有在
     * 己方防空雷达的覆盖范围内才算被锁定——否则无从瞄准，
     * 界面也就不会给出可攻击的高亮。
     */
    fun perceptibleEnemies(
        board: WarBoard,
        units: List<UnitState>,
        side: WarSide,
    ): List<UnitState> {
        val visible = visibleTiles(board, units, side)
        return units.filter { unit ->
            if (unit.side == side || unit.hp <= 0) return@filter false
            if ((unit.x to unit.y) !in visible) return@filter false
            !isAirUnit(unit) || isAirLockedBy(board, units, side, unit)
        }
    }

    /**
     * 把完整状态裁剪成某一方能看到的部分。
     *
     * 这是 [WarCheckpoint] 断点机制与「逐步接入」的配套：
     * 发给我或发给玩家之前，都先过一遍这里，
     * 双方都只拿到自己视野内的信息，不存在信息不对等。
     *
     * 己方单位永远可见；敌方单位只有在被视野覆盖的格子上才会出现，
     * 且未被防空雷达锁定的敌方空中单位不下发——
     * 那种目标只能以 [AirContact] 的模糊区域表达，没有确切坐标可给。
     * 建筑不裁剪——建筑是固定地形，看不看得见它都在那里。
     */
    fun projectFor(
        snapshot: WarStateSnapshot,
        board: WarBoard,
        side: WarSide,
    ): WarStateSnapshot {
        val perceived = perceptibleEnemies(board, snapshot.units, side).map { it.ref }.toSet()
        return snapshot.copy(
            units = snapshot.units.filter { unit ->
                unit.side == side || unit.ref in perceived
            },
            // 敌方资源同样不下发：知道对方还有多少钱，等于知道他在攒什么。
            gattaResources = if (side == WarSide.GATTA) snapshot.gattaResources else 0,
            playerResources = if (side == WarSide.PLAYER) snapshot.playerResources else 0,
        )
    }

    /** 某格是否处在指定方的视野内。 */
    fun isVisible(
        board: WarBoard,
        units: List<UnitState>,
        side: WarSide,
        x: Int,
        y: Int,
    ): Boolean = visibleTiles(board, units, side).contains(x to y)
}

/**
 * 一次空中接触。
 *
 * 地面单位抬头只能「看见有什么东西飞过去了」，判断不出确切位置，
 * 因此 [exactCell] 为 null 时会给出 [guessCells] 一片可能区域；
 * 被防空雷达锁定时 [exactCell] 有值，[guessCells] 为空。
 *
 * 定义在 [WarVision] 之外，是为了让界面层直接引用这个类型，
 * 而不必写成长长的 WarVision.AirContact。
 */
internal data class AirContact(
    /** 雷达锁定时的确切位置；未锁定时为 null。 */
    val exactCell: Pair<Int, Int>?,
    /** 未锁定时给出的可能区域；恒含真实位置，且不保证以它为中心。 */
    val guessCells: Set<Pair<Int, Int>>,
)
