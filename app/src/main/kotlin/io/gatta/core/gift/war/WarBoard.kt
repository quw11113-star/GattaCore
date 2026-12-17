package io.gatta.core.gift.war

/**
 * 战场棋盘。
 *
 * 坐标约定：x 为横轴、y 为纵轴，原点在左上角。
 * 地图以字符画定义，读取时逐字映射为 [Terrain]，
 * 因此新增地图只需在同一文件里加一段字符画，不需要改动任何逻辑。
 */
internal class WarBoard(
    val width: Int,
    val height: Int,
    private val cells: List<Terrain>,
) {
    init {
        require(cells.size == width * height) {
            "地图尺寸不符：期望 ${width * height} 格，实际 ${cells.size}"
        }
    }

    fun terrainAt(x: Int, y: Int): Terrain? =
        if (x in 0 until width && y in 0 until height) cells[y * width + x] else null

    fun inBounds(x: Int, y: Int): Boolean = x in 0 until width && y in 0 until height

    /** 四邻与斜邻，共八个方向。 */
    fun neighbors(x: Int, y: Int): List<Pair<Int, Int>> = buildList {
        for (dy in -1..1) {
            for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val nx = x + dx
                val ny = y + dy
                if (inBounds(nx, ny)) add(nx to ny)
            }
        }
    }

    /**
     * 切比雪夫距离：斜向移动也算一步。
     *
     * 移动、视野、射程全部使用这一套度量。
     * 之所以不用曼哈顿距离：单位可以斜走，若距离仍按「横竖相加」计算，
     * 玩家斜对面站着一格却打不到，会产生无法解释的违和感。
     */
    fun distance(x1: Int, y1: Int, x2: Int, y2: Int): Int =
        maxOf(kotlin.math.abs(x1 - x2), kotlin.math.abs(y1 - y2))

    companion object {
        /**
         * 默认战场，16×12。
         *
         * 布置意图：
         * - 中央一条纵向水域把战场分成两翼，逼迫双方分兵，而不是中路堆兵对撞。
         * - 两翼各有一处高地和一片树林，谁先占高地谁拿到射程优势。
         * - 上下两侧各留建筑群：占领它们需要步兵，逼玩家分出工兵或步枪兵。
         * - 高地与水域对车辆都是死地，载具只能走平原线，路线因此可预测、可埋伏。
         *
         * 注意：此字符串不得缩进。解析时按原样逐字读取，
         * 任何前导空白都会被当成地图内容。
         */
        const val DEFAULT_LAYOUT: String = "··♣·▲·≈·≈··▲·♣··\n" +
            "····▲·≈·≈···▲···\n" +
            "·#····≈·≈······#\n" +
            "·#··············\n" +
            "··♣·····≈≈···♣··\n" +
            "····▲··≈≈≈·▲····\n" +
            "····▲··≈≈≈·▲····\n" +
            "··♣·····≈≈···♣··\n" +
            "·#··············\n" +
            "·#····≈·≈······#\n" +
            "····▲·≈·≈···▲···\n" +
            "··♣·▲·≈·≈··▲·♣··"

        fun default(): WarBoard = parse(DEFAULT_LAYOUT)

        /** 解析字符画。空白与换行被忽略，其余每个字符必须能映射到一种地形。 */
        fun parse(layout: String): WarBoard {
            val lines = layout.trimIndent()
                .lines()
                .map { it.filterNot { ch -> ch.isWhitespace() } }
                .filter { it.isNotEmpty() }
            require(lines.isNotEmpty()) { "地图为空" }
            val height = lines.size
            val width = lines.first().length
            require(lines.all { it.length == width }) { "地图各行长度不一致" }
            val cells = ArrayList<Terrain>(width * height)
            lines.forEach { line ->
                line.forEach { ch ->
                    val terrain = terrainOf(ch)
                        ?: throw IllegalArgumentException("无法识别的地形字符：$ch")
                    cells += terrain
                }
            }
            return WarBoard(width, height, cells)
        }

        private fun terrainOf(ch: Char): Terrain? = when (ch) {
            '·' -> Terrain.PLAIN
            '♣' -> Terrain.FOREST
            '▲' -> Terrain.HIGHLAND
            '≈' -> Terrain.WATER
            '#' -> Terrain.URBAN
            else -> null
        }
    }
}
