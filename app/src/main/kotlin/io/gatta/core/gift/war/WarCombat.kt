package io.gatta.core.gift.war

import kotlin.math.roundToInt

/**
 * 单次战斗结算。
 *
 * 伤害完全确定，没有随机浮动。这是刻意的：
 * 复盘时如果出现「这一发本该打死却差一点」，那一局的胜负就说不清了。
 * 确定性让每一次失败都能归因到具体决策，而不是运气。
 */
internal object WarCombat {

    /** 一次结算的结果。 */
    data class Outcome(
        val damage: Int,
        val remainingHp: Int,
        val killed: Boolean,
        /** 无法攻击时的原因；成功时为 null。 */
        val failure: String? = null,
    ) {
        val ok: Boolean get() = failure == null
    }

    /**
     * 计算攻击方对防守方的伤害。
     *
     * 结算顺序：
     * 1. 攻击方是否具备攻击该类目标的能力（查 [UnitType.attack]）。
     * 2. 是否在射程内。
     * 3. 地形减伤：建筑内防守方减免 25%，高地防守方减免 15%。
     * 4. 单位自身减伤（如载具的 10%）。
     *
     * 空中单位攻击地面目标时不吃地形减免——飞机从上方打，
     * 对方躲在树林里没有意义。
     */
    fun resolve(
        attacker: UnitState,
        defender: UnitState,
        board: WarBoard,
    ): Outcome {
        val attackerType = UnitCatalog.byId(attacker.typeId)
            ?: return Outcome(0, defender.hp, false, "攻击方单位类型未知")
        val defenderType = UnitCatalog.byId(defender.typeId)
            ?: return Outcome(0, defender.hp, false, "防守方单位类型未知")

        if (attacker.hp <= 0) return Outcome(0, defender.hp, false, "攻击方已阵亡")
        if (defender.hp <= 0) return Outcome(0, defender.hp, false, "目标已阵亡")

        val targetClass = UnitCatalog.targetClassOf(defenderType)
        // 能看见不等于能打：对空是专门能力，不靠伤害表里有没有那一条来暗示。
        // 这条校验放在伤害表之前，玩家看到的提示才说得清原因。
        if (targetClass == TargetClass.AIR && !attackerType.canTargetAir) {
            return Outcome(0, defender.hp, false, "该单位没有对空能力")
        }
        val basePower = attackerType.attack[targetClass]
            ?: return Outcome(0, defender.hp, false, "该单位无法攻击此类目标")

        val distance = board.distance(attacker.x, attacker.y, defender.x, defender.y)
        // 射程要经过地形修正：站在高地上打得更远。
        // 空中单位在高地之上，不受高地加成。
        val range = effectiveRange(attackerType, attacker, board)
        if (distance > range) {
            return Outcome(0, defender.hp, false, "超出射程（距离 $distance，上限 $range）")
        }
        if (distance == 0) {
            return Outcome(0, defender.hp, false, "不能攻击自己所在的格子")
        }

        // 残血单位攻击力按血量比例衰减，避免「一个血皮单位打出满额伤害」。
        val vitality = attacker.hp.toFloat() / attackerType.hp.coerceAtLeast(1)
        var damage = basePower * vitality

        // 地形减免对空中攻击无效。
        if (attackerType.movement != MovementType.AIR) {
            when (board.terrainAt(defender.x, defender.y)) {
                Terrain.URBAN -> damage *= 0.75f
                Terrain.HIGHLAND -> damage *= 0.85f
                else -> Unit
            }
        }
        // 单位自身减伤。
        damage *= (1f - defenderType.damageReduction)

        val finalDamage = damage.roundToInt().coerceAtLeast(1)
        val remaining = (defender.hp - finalDamage).coerceAtLeast(0)
        return Outcome(finalDamage, remaining, remaining == 0)
    }

    /**
     * 单位的实际射程。
     *
     * 站在高地上射程 +1——这是高地的战术价值：
     * 「站得高打得远」。空中单位本身就在高处，不再叠加。
     */
    fun effectiveRange(type: UnitType, attacker: UnitState, board: WarBoard): Int {
        if (type.movement == MovementType.AIR) return type.attackRange
        return if (board.terrainAt(attacker.x, attacker.y) == Terrain.HIGHLAND) {
            type.attackRange + 1
        } else {
            type.attackRange
        }
    }

    /**
     * 判断攻击方能否攻击该目标，不产生副作用。
     *
     * 界面用它来高亮「可攻击目标」，因此必须与 [resolve] 使用完全一致的判定，
     * 否则会出现「高亮了却打不中」的错误提示。
     */
    fun canAttack(
        attacker: UnitState,
        defender: UnitState,
        board: WarBoard,
    ): Boolean = resolve(attacker, defender, board).ok
}

/**
 * 移动合法性。
 *
 * 采用广度优先搜索，成本按地形计算，不做「直线穿透」的简化：
 * 玩家看到单位绕开山脉走，是符合直觉的。
 */
internal object WarMovement {

    /** 进入某格所需的移动力；返回 null 表示不可进入。 */
    fun moveCost(unitType: UnitType, terrain: Terrain): Int? {
        if (!UnitCatalog.canEnter(unitType, terrain)) return null
        return when (terrain) {
            Terrain.PLAIN -> 1
            Terrain.FOREST -> 2
            Terrain.HIGHLAND -> 2
            Terrain.URBAN -> 1
            Terrain.WATER -> null
        }
    }

    /**
     * 计算某单位本回合可以到达的全部格子。
     *
     * 移动规则：
     * - 地面单位可以斜走，但**不能穿过墙角**：从 (x,y) 斜到 (x+1,y+1) 时，
     *   (x+1,y) 与 (x,y+1) 至少要有一个可通行，否则视为两堵墙夹住的死角。
     * - 堵角只由地形决定，**不因单位占位而改变**：单位会移动，地形不会，
     *   若让单位参与堵角，就变成「站个兵把人锁死」的卡位技巧，超出地形规则的本意。
     * - 空中单位不受堵角限制，可任意斜飞。
     * - 空中单位可飞越一切单位与地形；落点可以是己方或敌方的地面单位头顶，
     *   但两个空中单位不能叠在同一格——这与 [WarEngine] 的招募规则一致，
     *   否则「招得来却飞不过去」就成了说不清的矛盾。
     *
     * 距离与移动统一使用切比雪夫度量（斜走一步算 1 格），
     * 因此玩家看到斜对面一格，就知道能打到。
     */
    fun reachable(
        unit: UnitState,
        board: WarBoard,
        allUnits: List<UnitState>,
    ): Map<Pair<Int, Int>, Int> {
        val type = UnitCatalog.byId(unit.typeId) ?: return emptyMap()
        // 记下每格上站着的是什么类型的单位，而不是只记「这格有人」：
        // 空中单位可以停在己方地面单位头上，但两个空中单位不能叠在一起。
        // 只存布尔值就区分不出这两种情况。
        val occupantMovement = allUnits
            .filter { it.hp > 0 && it.ref != unit.ref }
            .mapNotNull { other ->
                UnitCatalog.byId(other.typeId)?.let { (other.x to other.y) to it.movement }
            }
            .toMap()
        val flying = type.movement == MovementType.AIR

        val cost = HashMap<Pair<Int, Int>, Int>()
        val start = unit.x to unit.y
        cost[start] = 0
        val queue = ArrayDeque<Pair<Int, Int>>()
        queue.addLast(start)

        while (queue.isNotEmpty()) {
            val (cx, cy) = queue.removeFirst()
            val spent = cost[cx to cy] ?: continue
            for (dy in -1..1) {
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = cx + dx
                    val ny = cy + dy
                    if (!board.inBounds(nx, ny)) continue
                    val next = nx to ny

                    // 空中单位不受堵角限制，也不用考虑地形通行性。
                    if (!flying) {
                        val terrain = board.terrainAt(nx, ny) ?: continue
                        val step = moveCost(type, terrain) ?: continue
                        // 斜走需要至少一侧可通行，否则是从两堵墙的缝隙里穿过去。
                        if (dx != 0 && dy != 0) {
                            val sideA = board.terrainAt(cx + dx, cy)?.let { moveCost(type, it) } != null
                            val sideB = board.terrainAt(cx, cy + dy)?.let { moveCost(type, it) } != null
                            if (!sideA && !sideB) continue
                        }
                        applyStep(cost, queue, next, spent + step, type.moveRange, next in occupantMovement, flying = false)
                    } else {
                        // 空中单位：地面目标可以飞越也可以停上去，空中目标只能飞越不能停。
                        val blockedByAir = occupantMovement[next] == MovementType.AIR
                        applyStep(cost, queue, next, spent + 1, type.moveRange, blockedByAir, flying = true)
                    }
                }
            }
        }
        cost.remove(start)
        return cost
    }

    /**
     * 记录一步移动。
     *
     * [blocked] 为 true 表示落点有别的单位：空中单位仍可继续向外扩展
     * （飞越该格），但不把它记为可达落点；地面单位则直接不走这条路。
     */
    private fun applyStep(
        cost: MutableMap<Pair<Int, Int>, Int>,
        queue: ArrayDeque<Pair<Int, Int>>,
        next: Pair<Int, Int>,
        stepCost: Int,
        maxCost: Int,
        blocked: Boolean,
        flying: Boolean,
    ) {
        if (stepCost > maxCost) return
        if (blocked && !flying) return
        val existing = cost[next]
        if (existing != null && existing <= stepCost) return
        if (!blocked) cost[next] = stepCost
        queue.addLast(next)
    }
}
