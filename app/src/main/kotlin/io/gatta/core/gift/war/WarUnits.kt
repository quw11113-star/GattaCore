package io.gatta.core.gift.war

/**
 * 战场地形。
 *
 * 每个地形只描述「是什么样的地」，不描述「谁能通过」——
 * 通行规则由各单位自己的 [Traits.movement] 决定，
 * 这样新增单位类型不需要改地形，符合可扩展性要求。
 */
internal enum class Terrain(val glyph: String, val displayName: String) {
    /** 平原：所有地面单位可通行。 */
    PLAIN("·", "平原"),

    /** 树林：可通行，但视野受限。 */
    FOREST("♣", "树林"),

    /** 高地：步兵可上，载具上不去；站在上面射程更远。 */
    HIGHLAND("▲", "高地"),

    /** 水域：地面单位一律不可通行，空中单位可越过。 */
    WATER("≈", "水域"),

    /** 建筑群：步兵可进入，获得防御加成；可被占领。 */
    URBAN("#", "建筑"),
}

/**
 * 单位的移动类型。
 *
 * 与 [Terrain] 组合决定可通行性，例如 HIGHLAND 对 FOOT 可走、对 TRACKED 不可走。
 */
internal enum class MovementType {
    /** 徒步：不能过水，能上高地与建筑。 */
    FOOT,

    /** 车辆：只能走平原与建筑外的开阔地，上不了高地、进不了水和树林。 */
    TRACKED,

    /** 空中：无视一切地形限制。 */
    AIR,
}

/** 单位的攻击目标类型。 */
internal enum class TargetClass {
    INFANTRY,
    ARMOR,
    AIR,
    STRUCTURE,
}

/**
 * 一个作战单位类型的静态定义。
 *
 * 所有数值都在这里集中，战斗结算只读取不推导，
 * 调整平衡性时只改这一处。
 */
internal data class UnitType(
    val id: String,
    val displayName: String,
    /** 单字标记，用于在格子里显示。 */
    val glyph: String,
    val movement: MovementType,
    /** 对各类目标的攻击力；未列出的类型视为无法攻击。 */
    val attack: Map<TargetClass, Int>,
    val hp: Int,
    /** 每回合最大移动格数。 */
    val moveRange: Int,
    /** 攻击距离（格）。1 为贴身，>1 为远程。 */
    val attackRange: Int,
    /** 视野半径，用于战争迷雾与发现。 */
    val vision: Int,
    /** 生产花费。 */
    val cost: Int,
    /** 是否能占领建筑。 */
    val canCapture: Boolean = false,
    /** 受到伤害时的减免百分比，0 表示无减免。 */
    val damageReduction: Float = 0f,
    /**
     * 能否察觉敌方的空中单位。
     *
     * 默认 false：地面单位抬头看不见天上来的是什么，
     * 只有专门的对空单位（防空导弹）与同样在空中的单位才具备这个能力。
     * 这样「制空」才有意义——否则人人都能反飞机，飞机就只是个飞得快的步兵。
     */
    val canSeeAir: Boolean = false,
    /**
     * 该单位的攻击是否属于「对空」。
     *
     * 与 [canSeeAir] 分开：能看见不代表能打，
     * 侦察兵看得见飞机，但对它毫无办法。
     */
    val canTargetAir: Boolean = false,
)

/**
 * 全部单位定义。
 *
 * 克制关系靠 [UnitType.attack] 的取值表达，不写死成矩阵：
 * 反装甲兵对 ARMOR 高、对 INFANTRY 低，载具反之，三角关系自然成立。
 */
internal object UnitCatalog {

    val RIFLEMAN = UnitType(
        id = "rifleman",
        displayName = "步枪兵",
        glyph = "步",
        movement = MovementType.FOOT,
        attack = mapOf(
            TargetClass.INFANTRY to 55,
            TargetClass.ARMOR to 35,
            TargetClass.STRUCTURE to 30,
        ),
        hp = 100,
        moveRange = 2,
        attackRange = 1,
        vision = 3,
        cost = 100,
        canCapture = true,
    )

    val ANTI_ARMOR = UnitType(
        id = "anti_armor",
        displayName = "反装甲兵",
        glyph = "反",
        movement = MovementType.FOOT,
        attack = mapOf(
            TargetClass.INFANTRY to 25,
            TargetClass.ARMOR to 90,
            TargetClass.STRUCTURE to 40,
        ),
        hp = 100,
        moveRange = 1,
        attackRange = 1,
        vision = 2,
        cost = 150,
        canCapture = true,
    )

    val TANK = UnitType(
        id = "tank",
        displayName = "主战载具",
        glyph = "坦",
        movement = MovementType.TRACKED,
        attack = mapOf(
            TargetClass.INFANTRY to 80,
            TargetClass.ARMOR to 60,
            TargetClass.STRUCTURE to 50,
        ),
        hp = 160,
        moveRange = 3,
        attackRange = 1,
        vision = 2,
        cost = 300,
        damageReduction = 0.1f,
    )

    val ARTILLERY = UnitType(
        id = "artillery",
        displayName = "火炮",
        glyph = "炮",
        movement = MovementType.TRACKED,
        attack = mapOf(
            TargetClass.INFANTRY to 85,
            TargetClass.ARMOR to 45,
            TargetClass.STRUCTURE to 70,
        ),
        hp = 90,
        moveRange = 1,
        attackRange = 3,
        vision = 3,
        cost = 250,
    )

    val SCOUT = UnitType(
        id = "scout",
        displayName = "侦察兵",
        glyph = "侦",
        movement = MovementType.FOOT,
        attack = mapOf(
            TargetClass.INFANTRY to 25,
        ),
        hp = 60,
        moveRange = 3,
        attackRange = 1,
        vision = 5,
        cost = 80,
        canCapture = true,
    )

    val ENGINEER = UnitType(
        id = "engineer",
        displayName = "工兵",
        glyph = "工",
        movement = MovementType.FOOT,
        attack = mapOf(
            TargetClass.INFANTRY to 20,
            TargetClass.STRUCTURE to 85,
        ),
        hp = 90,
        moveRange = 2,
        attackRange = 1,
        vision = 2,
        cost = 120,
        canCapture = true,
    )

    /**
     * 防空导弹。
     *
     * 唯一的制空手段：对 AIR 极高，对地面几乎无还手之力，
     * 且造价不低。带它就要牺牲地面战力，这是设计上的取舍而非数值失误。
     */
    val SAM = UnitType(
        id = "sam",
        displayName = "防空导弹",
        glyph = "防",
        movement = MovementType.FOOT,
        attack = mapOf(
            TargetClass.AIR to 120,
            TargetClass.INFANTRY to 15,
            TargetClass.ARMOR to 10,
        ),
        hp = 80,
        moveRange = 1,
        /** 加长到 4：防空是唯一的制空手段，够不着就没人能拦飞机。 */
        attackRange = 4,
        /** 视野比射程再远一格，先看见再开火。 */
        vision = 5,
        cost = 220,
        canSeeAir = true,
        canTargetAir = true,
    )

    val ATTACK_AIRCRAFT = UnitType(
        id = "attack_aircraft",
        displayName = "攻击机",
        glyph = "机",
        movement = MovementType.AIR,
        attack = mapOf(
            TargetClass.INFANTRY to 75,
            TargetClass.ARMOR to 70,
            TargetClass.STRUCTURE to 45,
        ),
        hp = 110,
        moveRange = 5,
        /**
         * 从 1 提到 2：原先必须贴到步兵脸上对射，空中优势全无。
         * 2 格意味着「打了还能走」，配合 moveRange 5 才有战术纵深。
         * 想再远就改成 3，但会和火炮（3 格）的定位重叠，先取 2。
         */
        attackRange = 2,
        vision = 4,
        cost = 400,
        canSeeAir = true,
    )

    /** 全部可生产单位，顺序即界面展示顺序。 */
    val all: List<UnitType> = listOf(
        RIFLEMAN, ANTI_ARMOR, SCOUT, ENGINEER, TANK, ARTILLERY, SAM, ATTACK_AIRCRAFT,
    )

    fun byId(id: String): UnitType? = all.firstOrNull { it.id == id }

    /** 判断某单位能否进入某地形。空中无视一切限制。 */
    fun canEnter(type: UnitType, terrain: Terrain): Boolean = when (type.movement) {
        MovementType.AIR -> true
        MovementType.FOOT -> terrain != Terrain.WATER
        MovementType.TRACKED -> terrain == Terrain.PLAIN
    }

    /** 该单位属于哪一类目标，供对方结算攻击时查表。 */
    fun targetClassOf(type: UnitType): TargetClass = when (type.movement) {
        MovementType.AIR -> TargetClass.AIR
        MovementType.TRACKED -> TargetClass.ARMOR
        MovementType.FOOT -> TargetClass.INFANTRY
    }
}
