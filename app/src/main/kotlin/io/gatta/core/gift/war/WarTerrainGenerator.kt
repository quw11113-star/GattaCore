package io.gatta.core.gift.war

import kotlin.random.Random

/**
 * 地图尺寸档位。
 *
 * 三档的差别不只是格子数量，还有地形密度：地图越大，
 * 水域和高地越容易把战场切成互不相通的区域，
 * 因此大地图的地形密度反而要略低，否则会出现「绕不过去的墙」。
 */
internal enum class WarMapSize(
    val displayName: String,
    val width: Int,
    val height: Int,
    /** 水域占全图的比例。 */
    val waterRatio: Float,
    /** 高地比例。 */
    val highlandRatio: Float,
    /** 树林比例。 */
    val forestRatio: Float,
    /** 建筑比例。 */
    val urbanRatio: Float,
) {
    SMALL("小型", 16, 12, 0.06f, 0.08f, 0.10f, 0.04f),
    MEDIUM("中型", 32, 32, 0.05f, 0.09f, 0.12f, 0.04f),
    LARGE("大型", 56, 56, 0.04f, 0.10f, 0.13f, 0.03f),
}

/**
 * 随机地形生成。
 *
 * 生成的不是「每个格子独立掷骰子」，那样会得到一堆散落的孤岛，
 * 既不可读也不好玩。这里用**种子生长**：
 * 先撒少量种子点，再向四邻扩散，形成成片的水域和树林，
 * 让地形呈现可辨认的形状，玩家能记住「西边有湖」。
 *
 * 生成结果必须保证双方大本营连通，否则会出现一方被困死的局面；
 * 不连通时重试，重试上限内仍失败则退化为全平原——
 * 一张平淡的地图也比一张打不了的地图好。
 */
internal object WarTerrainGenerator {

    private const val MAX_ATTEMPTS = 12

    /** 生成结果：棋盘 + 双方大本营位置。 */
    data class Generated(
        val board: WarBoard,
        val playerBase: Pair<Int, Int>,
        val gattaBase: Pair<Int, Int>,
    )

    fun generate(size: WarMapSize, seed: Long): Generated {
        val random = Random(seed)
        repeat(MAX_ATTEMPTS) {
            val cells = MutableList(size.width * size.height) { Terrain.PLAIN }
            // 顺序有讲究：水体先铺底，树林其次，高地最后。
            // 高地放在最后是因为它必须出现在林地之上——否则会被树林占满格子而长不出来，
            // 这在小地图上尤其明显（16×12 只有 192 格，循环几次就没地方了）。
            growBlobs(cells, size, Terrain.WATER, size.waterRatio, random)
            growBlobs(cells, size, Terrain.FOREST, size.forestRatio, random)
            growBlobs(cells, size, Terrain.HIGHLAND, size.highlandRatio, random, allowOverwrite = true)
            placeUrban(cells, size, random)

            val playerBase = basePosition(size, fromNorth = true)!!
            val gattaBase = basePosition(size, fromNorth = false)!!
            // 大本营脚下必须是平地，否则单位生成后会立刻被判为不可通行。
            cells[index(size, playerBase)] = Terrain.PLAIN
            cells[index(size, gattaBase)] = Terrain.PLAIN

            val board = WarBoard(size.width, size.height, cells)
            if (isConnected(board, playerBase, gattaBase)) {
                return Generated(board, playerBase, gattaBase)
            }
        }
        // 兜底：全平原，保证两侧连通。
        val flat = MutableList(size.width * size.height) { Terrain.PLAIN }
        val playerBase = basePosition(size, fromNorth = true)!!
        val gattaBase = basePosition(size, fromNorth = false)!!
        return Generated(WarBoard(size.width, size.height, flat), playerBase, gattaBase)
    }

    /**
     * 种子生长。
     *
     * 种子数量按目标面积反推：每 40 格一颗种子，保证小地图也能铺出成片地形；
     * 再逐圈扩散到目标数量，因此地形块大小稳定，不随地图放大而碎掉。
     *
     * [allowOverwrite] 为 true 时允许覆盖树林，用于保证高地必然出现；
     * 水域永远不被覆盖，因为它决定了单位能否通行，改动它会让连通性失效。
     */
    private fun growBlobs(
        cells: MutableList<Terrain>,
        size: WarMapSize,
        terrain: Terrain,
        ratio: Float,
        random: Random,
        allowOverwrite: Boolean = false,
    ) {
        val total = cells.size
        val target = (total * ratio).toInt()
        if (target <= 0) return
        val seeds = (target / 40).coerceAtLeast(1)
        repeat(seeds) {
            val x = random.nextInt(size.width)
            val y = random.nextInt(size.height)
            var remaining = target / seeds
            val frontier = ArrayDeque<Pair<Int, Int>>()
            frontier.addLast(x to y)
            while (frontier.isNotEmpty() && remaining > 0) {
                val (cx, cy) = frontier.removeFirst()
                if (cx !in 0 until size.width || cy !in 0 until size.height) continue
                val idx = cy * size.width + cx
                val existing = cells[idx]
                if (existing == Terrain.WATER) continue
                if (existing != Terrain.PLAIN && !(allowOverwrite && existing == Terrain.FOREST)) continue
                cells[idx] = terrain
                remaining--
                // 先纵向扩散再横向，避免生成过长的细条。
                frontier.addLast(cx to cy - 1)
                frontier.addLast(cx to cy + 1)
                frontier.addLast(cx + 1 to cy)
                frontier.addLast(cx - 1 to cy)
            }
        }
    }

    /** 建筑成对散布在四条边内侧，便于双方都有可争夺的据点。 */
    private fun placeUrban(cells: MutableList<Terrain>, size: WarMapSize, random: Random) {
        val count = (cells.size * size.urbanRatio).toInt().coerceAtLeast(4)
        val margin = (size.width / 6).coerceAtLeast(2)
        repeat(count) {
            val x = random.nextInt(margin, (size.width - margin).coerceAtLeast(margin + 1))
            val y = random.nextInt(margin, (size.height - margin).coerceAtLeast(margin + 1))
            val idx = index(size, x to y)
            if (cells[idx] == Terrain.PLAIN) cells[idx] = Terrain.URBAN
        }
    }

    /** 大本营放在中线上，纵向贴近己方一侧，但留出两格边距避免贴边。 */
    private fun basePosition(size: WarMapSize, fromNorth: Boolean): Pair<Int, Int>? {
        val y = if (fromNorth) minOf(2, size.height - 1) else maxOf(size.height - 3, 0)
        val x = size.width / 2
        return if (x in 0 until size.width && y in 0 until size.height) x to y else null
    }

    private fun index(size: WarMapSize, p: Pair<Int, Int>): Int = p.second * size.width + p.first

    /**
     * 判断两处是否连通。
     *
     * 只把水域视为隔断，因为空中单位可以越过一切，
     * 而地面部队至少需要一条陆路能把兵力送上去。
     */
    private fun isConnected(board: WarBoard, from: Pair<Int, Int>, to: Pair<Int, Int>): Boolean {
        val visited = HashSet<Pair<Int, Int>>()
        val queue = ArrayDeque<Pair<Int, Int>>()
        queue.addLast(from)
        visited += from
        while (queue.isNotEmpty()) {
            val (x, y) = queue.removeFirst()
            if (x == to.first && y == to.second) return true
            // 只走四邻，斜穿水域不算连通。
            listOf(x + 1 to y, x - 1 to y, x to y + 1, x to y - 1).forEach { next ->
                if (next in visited) return@forEach
                val terrain = board.terrainAt(next.first, next.second) ?: return@forEach
                if (terrain == Terrain.WATER) return@forEach
                visited += next
                queue.addLast(next)
            }
        }
        return false
    }
}
