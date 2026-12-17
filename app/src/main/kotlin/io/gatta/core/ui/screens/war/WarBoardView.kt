package io.gatta.core.ui.screens.war

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import io.gatta.core.gift.war.AirContact
import io.gatta.core.gift.war.MovementType
import io.gatta.core.gift.war.Terrain
import io.gatta.core.gift.war.UnitCatalog
import io.gatta.core.gift.war.WarBoard
import io.gatta.core.gift.war.WarSide
import io.gatta.core.gift.war.WarStateSnapshot
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 战场视图。
 *
 * 用单个 Canvas 绘制整张地图，而不是每格一个 Composable：
 * 56×56 是 3136 个格子，用组件树渲染会明显掉帧，而 Canvas 一次画完没有这个问题。
 *
 * 缩放与拖动用 `graphicsLayer` 施加在整块画布上，
 * 因此缩放只影响显示，不改变「格子坐标 ↔ 屏幕坐标」的映射逻辑本身——
 * 点选换算时按当前缩放反推即可。
 */
@Composable
internal fun WarBoardView(
    board: WarBoard,
    snapshot: WarStateSnapshot,
    /* 当前方能看到哪些格子；视野外的敌方单位不绘制。 */
    visible: Set<Pair<Int, Int>>,
    /*
     * 当前方观察到的敌方空中目标。
     *
     * 精确锁定的照常画实体；只有模糊告警的画成问号区域——
     * 这是「士兵看得到有东西飞过、但说不清在哪」的唯一表现层，
     * 因此不再单独传「能不能看见空中单位」的布尔值。
     */
    airContacts: List<AirContact>,
    playerBase: Pair<Int, Int>,
    gattaBase: Pair<Int, Int>,
    selected: Pair<Int, Int>?,
    reachable: Map<Pair<Int, Int>, Int>,
    attackable: Set<Pair<Int, Int>>,
    onTap: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    // 首次布局时按视口算出「刚好塞下整张地图」的缩放，避免开局只看到左上角。
    // 只做一次：之后用户的缩放拖动不应被布局变化覆盖。
    var fitted by remember { mutableStateOf(false) }

    // 格子边长随地图尺寸变化：小地图画大些，大地图整体缩小后再由手势放大。
    val cellSizePx = with(density) { BASE_CELL_DP.dp.toPx() }.coerceAtLeast(8f)

    val scheme = MiuixTheme.colorScheme
    val palette = WarPalette(
        plain = scheme.surface,
        forest = scheme.surfaceContainer,
        highland = scheme.surfaceContainerHigh,
        water = scheme.primary,
        urban = scheme.surfaceVariant,
        primary = scheme.primary,
        text = scheme.onSurface,
        grid = scheme.outline,
    )
    val textStyle = TextStyle(
        fontSize = with(density) { (BASE_CELL_DP * 0.55f).dp.toSp() },
        color = palette.text,
    )

    // 三层结构，各管一件事：
    //   最外层 Box —— 只挂手势，坐标即视口坐标，不受缩放影响；
    //   中间层     —— 只做 graphicsLayer 变换；
    //   内层 Canvas —— 只画内容。
    // 把手势和变换拆开，是为了让点击坐标只有一次换算：
    // 若两者挂在同一 Modifier 链上，Compose 的命中测试会先逆变换一次，
    // 代码里再手算一次，就变成两次反算——初始状态恰好等价，缩放后必然错格。
    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { size ->
                if (!fitted && size.width > 0 && size.height > 0) {
                    val boardW = board.width * cellSizePx
                    val boardH = board.height * cellSizePx
                    val fit = minOf(size.width / boardW, size.height / boardH)
                    scale = fit.coerceIn(MIN_SCALE, MAX_SCALE)
                    // 居中：地图缩放后的尺寸与视口之差的一半。
                    offset = Offset(
                        (size.width - boardW * scale) / 2f,
                        (size.height - boardH * scale) / 2f,
                    )
                    fitted = true
                }
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
                    offset += pan
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { position ->
                    // 视口坐标 → 棋盘坐标：先去掉平移，再按缩放折算。
                    // 只在这里做一次，因为手势层不带任何变换。
                    val localX = (position.x - offset.x) / scale
                    val localY = (position.y - offset.y) / scale
                    val gx = (localX / cellSizePx).toInt()
                    val gy = (localY / cellSizePx).toInt()
                    if (board.inBounds(gx, gy)) onTap(gx, gy)
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    // 以左上角为原点，平移量与上面的换算公式对应。
                    transformOrigin = TransformOrigin(0f, 0f)
                    translationX = offset.x
                    translationY = offset.y
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawTerrain(board, cellSizePx, palette, visible)
                drawOverlays(reachable, attackable, selected, cellSizePx, palette)
                // 问号区域画在单位下面：它描述的是「某处可能有」，不该盖住已知的东西。
                drawAirContacts(airContacts, cellSizePx, palette, textMeasurer, textStyle)
                drawUnits(
                    snapshot, visible,
                    airContacts.mapNotNull { it.exactCell }.toSet(),
                    cellSizePx, textMeasurer, textStyle,
                )
                drawBases(playerBase, gattaBase, cellSizePx, palette)
                drawGrid(board, cellSizePx, palette)
            }
        }
    }
}

/** 地形底色。不可通行的水与可埋伏的林地用明显不同的色调，便于一眼分辨。 */
private fun DrawScope.drawTerrain(
    board: WarBoard,
    cell: Float,
    palette: WarPalette,
    visible: Set<Pair<Int, Int>>,
) {
    for (y in 0 until board.height) {
        for (x in 0 until board.width) {
            val terrain = board.terrainAt(x, y) ?: continue
            val known = (x to y) in visible
            // 未探索与已探索但无视野区分：前者更暗，让玩家知道哪片区域是摸黑的。
            val base = when (terrain) {
                Terrain.PLAIN -> palette.plain
                Terrain.FOREST -> palette.forest
                Terrain.HIGHLAND -> palette.highland
                Terrain.WATER -> palette.water.copy(alpha = 0.25f)
                Terrain.URBAN -> palette.urban
            }
            val color = if (known) base else base.copy(alpha = base.alpha * 0.45f)
            drawRect(
                color = color,
                topLeft = Offset(x * cell, y * cell),
                size = Size(cell, cell),
            )
        }
    }
}

/** 可达格、可攻击格、当前选中格的叠加标记。 */
private fun DrawScope.drawOverlays(
    reachable: Map<Pair<Int, Int>, Int>,
    attackable: Set<Pair<Int, Int>>,
    selected: Pair<Int, Int>?,
    cell: Float,
    palette: WarPalette,
) {
    reachable.keys.forEach { (x, y) ->
        drawRect(
            color = palette.primary.copy(alpha = 0.20f),
            topLeft = Offset(x * cell, y * cell),
            size = Size(cell, cell),
        )
    }
    attackable.forEach { (x, y) ->
        drawRect(
            color = Color(0xFFD9534F).copy(alpha = 0.30f),
            topLeft = Offset(x * cell, y * cell),
            size = Size(cell, cell),
        )
    }
    selected?.let { (x, y) ->
        drawRect(
            color = palette.primary,
            topLeft = Offset(x * cell, y * cell),
            size = Size(cell, cell),
            style = Stroke(width = cell * 0.08f),
        )
    }
}

/**
 * 敌机的模糊告警区。
 *
 * 地面士兵看得见有东西从头顶飞过，但判断不出具体在哪一格，
 * 于是把「可能的位置」画成一片问号区域——形状不规整、真实位置也不在正中心，
 * 玩家没法靠区域的几何中心反推。
 * 装了防空雷达且目标进入覆盖范围时，[AirContact.exactCell] 有值，
 * 这片区域就不会出现，改由 [drawUnits] 画实体。
 */
private fun DrawScope.drawAirContacts(
    contacts: List<AirContact>,
    cell: Float,
    palette: WarPalette,
    textMeasurer: TextMeasurer,
    textStyle: TextStyle,
) {
    val regions = contacts.filter { it.exactCell == null }.map { it.guessCells }
    if (regions.isEmpty()) return

    regions.forEach { cells ->
        cells.forEach { (x, y) ->
            drawRect(
                color = palette.primary.copy(alpha = 0.16f),
                topLeft = Offset(x * cell + cell * 0.06f, y * cell + cell * 0.06f),
                size = Size(cell * 0.88f, cell * 0.88f),
            )
            drawRect(
                color = palette.primary.copy(alpha = 0.45f),
                topLeft = Offset(x * cell + cell * 0.06f, y * cell + cell * 0.06f),
                size = Size(cell * 0.88f, cell * 0.88f),
                style = Stroke(width = cell * 0.05f),
            )
        }
        // 问号画在区域的重心格上，而不是真实位置：
        // 画在真实位置就等于直接把答案交出去了。
        // 重心用「到各格曼哈顿距离之和最小」来找，区域不规整时它会自然偏向密集处。
        val anchor = cells.minByOrNull { (x, y) ->
            cells.sumOf { (ox, oy) -> kotlin.math.abs(x - ox) + kotlin.math.abs(y - oy) }
        } ?: return@forEach
        val layout = textMeasurer.measure("?", textStyle.copy(color = palette.primary))
        drawText(
            textLayoutResult = layout,
            topLeft = Offset(
                anchor.first * cell + (cell - layout.size.width) / 2f,
                anchor.second * cell + (cell - layout.size.height) / 2f,
            ),
        )
    }
}

/** 单位。视野外的敌方单位不画——这是战争迷雾的核心表现。 */
private fun DrawScope.drawUnits(
    snapshot: WarStateSnapshot,
    visible: Set<Pair<Int, Int>>,
    /* 已被防空雷达精确锁定的空中目标位置；不在这里的敌机只以问号区域出现。 */
    lockedAirCells: Set<Pair<Int, Int>>,
    cell: Float,
    textMeasurer: TextMeasurer,
    textStyle: TextStyle,
) {
    snapshot.units.forEach { unit ->
        val type = UnitCatalog.byId(unit.typeId) ?: return@forEach
        // 己方永远可见；敌方只有在视野覆盖的格子上才显示。
        // 空中目标还要再过一道：地面单位看得见有东西飞过，却说不清在哪一格，
        // 那种情况交给问号区域表达，这里不画实体。
        val isAir = type.movement == MovementType.AIR
        val visibleToMe = unit.side == WarSide.PLAYER ||
            ((unit.x to unit.y) in visible && (!isAir || (unit.x to unit.y) in lockedAirCells))
        if (!visibleToMe) return@forEach

        // 空中单位可以与地面单位同格，两个都画在同一位置上会互相盖住。
        // 把空中的那个缩一点、往上偏一点，叠在一起时看得出是两层。
        val inset = if (isAir) cell * 0.22f else cell * 0.1f
        val boxSize = cell - inset * 2f
        val lift = if (isAir) cell * 0.1f else 0f
        val color = if (unit.side == WarSide.PLAYER) Color(0xFF2D7FF9) else Color(0xFFD9534F)
        drawRect(
            color = color.copy(alpha = 0.85f),
            topLeft = Offset(unit.x * cell + inset, unit.y * cell + inset - lift),
            size = Size(boxSize, boxSize),
        )
        val layout = textMeasurer.measure(type.glyph, textStyle.copy(color = Color.White))
        drawText(
            textLayoutResult = layout,
            topLeft = Offset(
                unit.x * cell + (cell - layout.size.width) / 2f,
                unit.y * cell + (cell - layout.size.height) / 2f - lift,
            ),
        )
        // 血条：剩余生命比例，低于半血变红。空中单位的血条缩窄，免得和地面单位的粘在一起。
        val ratio = unit.hp.toFloat() / (type.hp.coerceAtLeast(1))
        val barWidth = if (isAir) cell * 0.5f else cell * 0.8f
        drawRect(
            color = if (ratio > 0.5f) Color(0xFF4CAF50) else Color(0xFFE53935),
            topLeft = Offset(unit.x * cell + (cell - barWidth) / 2f, unit.y * cell + cell * 0.86f - lift),
            size = Size(barWidth * ratio.coerceIn(0f, 1f), cell * 0.08f),
        )
    }
}

/** 双方大本营，用描边圈出，和普通单位区分。 */
private fun DrawScope.drawBases(
    playerBase: Pair<Int, Int>,
    gattaBase: Pair<Int, Int>,
    cell: Float,
    palette: WarPalette,
) {
    listOf(playerBase to Color(0xFF2D7FF9), gattaBase to Color(0xFFD9534F)).forEach { (pos, color) ->
        drawRect(
            color = color,
            topLeft = Offset(pos.first * cell + cell * 0.05f, pos.second * cell + cell * 0.05f),
            size = Size(cell * 0.9f, cell * 0.9f),
            style = Stroke(width = cell * 0.1f),
        )
    }
}

private fun DrawScope.drawGrid(
    board: WarBoard,
    cell: Float,
    palette: WarPalette,
) {
    val lineColor = palette.grid.copy(alpha = 0.25f)
    for (x in 0..board.width) {
        drawLine(
            color = lineColor,
            start = Offset(x * cell, 0f),
            end = Offset(x * cell, board.height * cell),
            strokeWidth = 1f,
        )
    }
    for (y in 0..board.height) {
        drawLine(
            color = lineColor,
            start = Offset(0f, y * cell),
            end = Offset(board.width * cell, y * cell),
            strokeWidth = 1f,
        )
    }
}

/** 单格基础边长。大地图靠手势缩放，因此这里取一个偏小的固定值。 */
private const val BASE_CELL_DP = 36f
private const val MIN_SCALE = 0.3f
private const val MAX_SCALE = 3f

/**
 * 战场配色。
 *
 * 不直接传 MiuixTheme 的 colorScheme 对象，而是先在调用处取成具体颜色：
 * 一来不必依赖该对象的具体类型名，二来绘制函数只关心「用什么颜色」，
 * 不需要知道主题体系长什么样。
 */
internal data class WarPalette(
    val plain: Color,
    val forest: Color,
    val highland: Color,
    val water: Color,
    val urban: Color,
    val primary: Color,
    val text: Color,
    val grid: Color,
)
