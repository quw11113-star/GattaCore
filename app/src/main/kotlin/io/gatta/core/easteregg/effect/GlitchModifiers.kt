package io.gatta.core.easteregg.effect

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.easteregg.state.CorrosionSlot
import io.gatta.core.easteregg.state.LocalInfectionParams
import kotlin.random.Random
import kotlinx.coroutines.delay

fun Modifier.infectionJitter(): Modifier = composed {
    val params = LocalInfectionParams.current
    val maxPx = with(LocalDensity.current) { params.jitterDp.dp.toPx() }
    var ox by remember { mutableFloatStateOf(0f) }
    var oy by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(maxPx, params.reducedMotion) {
        if (maxPx <= 0f || params.reducedMotion) { ox = 0f; oy = 0f; return@LaunchedEffect }
        val rng = Random(System.nanoTime())
        while (true) {
            delay(rng.nextLong(140L, 420L))
            ox = (rng.nextFloat() * 2f - 1f) * maxPx
            oy = (rng.nextFloat() * 2f - 1f) * (maxPx * 0.55f)
            delay(36L)
            ox = 0f; oy = 0f
        }
    }
    graphicsLayer { translationX = ox; translationY = oy }
}

fun Modifier.redChromaticGhost(): Modifier = composed {
    val params = LocalInfectionParams.current
    if (params.redGhostOffsetDp <= 0f || params.redGhostAlpha <= 0f) return@composed this
    drawWithContent {
        val dx = params.redGhostOffsetDp.dp.toPx()
        val dy = (params.redGhostOffsetDp * 0.35f).dp.toPx()
        translate(dx, dy) { drawRect(Color(0xFFFF2A2A).copy(alpha = params.redGhostAlpha * 0.14f), size = size) }
        drawContent()
        translate(-dx * 0.6f, 0f) {
            drawRect(Color(0xFFFF2A2A).copy(alpha = params.redGhostAlpha * 0.08f), size = size, blendMode = BlendMode.Screen)
        }
    }
}

fun Modifier.screenGlitchOverlay(
    overrideTearIntensity: Float? = null,
    overrideScanlineAlpha: Float? = null,
    overrideRedTint: Float? = null,
): Modifier = composed {
    val params = LocalInfectionParams.current
    val tear = (overrideTearIntensity ?: params.horizontalTearIntensity).coerceIn(0f, 1f)
    val scanline = (overrideScanlineAlpha ?: params.scanlineAlpha).coerceIn(0f, 1f)
    val redTint = (overrideRedTint ?: params.redTintStrength).coerceIn(0f, 1f)
    var tearTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(tear, params.reducedMotion) {
        if (tear <= 0f || params.reducedMotion) return@LaunchedEffect
        val rng = Random(System.nanoTime())
        while (true) { delay(rng.nextLong(90L, 260L)); tearTick++ }
    }

    drawWithContent {
        drawContent()
        if (tear > 0f && !params.reducedMotion) {
            val rng = Random(tearTick * 997 + 17)
            val slices = (1 + (tear * 4f).toInt()).coerceAtMost(5)
            repeat(slices) {
                val top = rng.nextFloat() * size.height
                val h = 8.dp.toPx() + rng.nextFloat() * 34.dp.toPx()
                val shiftX = (rng.nextFloat() * 2f - 1f) * (18.dp.toPx() * tear)
                clipRect(0f, top, size.width, (top + h).coerceAtMost(size.height)) {
                    // 嵌套 draw scope 里隐式 receiver 是 DrawScope，必须显式指回外层 ContentDrawScope。
                    translate(shiftX, 0f) { this@drawWithContent.drawContent() }
                    drawRect(Color(0xFFFF2A2A).copy(alpha = 0.28f * tear), Offset(0f, top), Size(size.width, 1.5.dp.toPx()))
                }
            }
        }
        if (redTint > 0f) {
            drawRect(Color(0xFF990000).copy(alpha = redTint * 0.24f), size = size, blendMode = BlendMode.SrcAtop)
        }
        if (scanline > 0f) {
            val step = 4.dp.toPx().coerceAtLeast(3f)
            val c = Color.Black.copy(alpha = scanline)
            var y = 0f
            while (y < size.height) { drawLine(c, Offset(0f, y), Offset(size.width, y), 1f); y += step }
        }
    }
}

fun Modifier.corrodeSlot(slot: CorrosionSlot): Modifier = composed {
    val global = LocalInfectionParams.current.corrosionProgress
    if (global <= 0.001f) return@composed this
    val local = ((global - slot.collapseStart) / (slot.collapseEnd - slot.collapseStart)).coerceIn(0f, 1f)
    if (local >= 0.99f) return@composed graphicsLayer { alpha = 0f }

    drawWithContent {
        if (local < 0.72f) drawContent()
        if (local > 0.02f) {
            val cell = 9.dp.toPx().coerceAtLeast(8f)
            val cols = (size.width / cell).toInt().coerceAtLeast(1)
            val rows = (size.height / cell).toInt().coerceAtLeast(1)
            val rng = Random(slot.ordinal * 4099 + (local * 12).toInt())
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val s = rng.nextFloat()
                    if (s < local * 1.15f) {
                        val color = if (s > local * 0.65f) Color(0xFFFF2A2A).copy(alpha = (1f - local * 0.4f).coerceIn(0.2f, 0.9f))
                        else Color.Black.copy(alpha = 0.92f)
                        drawRect(color, Offset(c * cell, r * cell), Size(cell * 0.92f, cell * 0.85f))
                    }
                }
            }
        }
    }.graphicsLayer { alpha = if (local > 0.72f) ((1f - local) / 0.28f).coerceIn(0f, 1f) else 1f }
}

@Composable
fun rememberInfectedShape(normalCorner: Dp): Shape {
    val scale = LocalInfectionParams.current.cornerScale
    return remember(normalCorner, scale) { RoundedCornerShape(normalCorner * scale) }
}

@Composable
fun infectedElevation(normalElevation: Dp): Dp = normalElevation * LocalInfectionParams.current.elevationScale

private val FAKE_STATUS_LOGS = listOf(
    "[KLOG] io.gatta.core.runtime: heap_guard=WARN",
    "[KLOG] surface_mask: rounded_rect_shader detached",
    "[KLOG] tty0_bridge: unknown_observer_pid=0000",
    "[KLOG] NextSkeletonApp: facade_integrity=31%",
    "[KLOG] binder_hook: raw_stream_bleed detected",
)

@Composable
fun StatusBarSystemLogOverlay(modifier: Modifier = Modifier) {
    val params = LocalInfectionParams.current
    if (!params.showStatusBarLog) return
    var idx by remember { mutableIntStateOf(0) }
    LaunchedEffect(params.reducedMotion) {
        val period = if (params.reducedMotion) 950L else 380L
        while (true) { delay(period); idx = (idx + 1) % FAKE_STATUS_LOGS.size }
    }
    Box(
        modifier = modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.85f))
            .statusBarsPadding().padding(horizontal = 10.dp, vertical = 3.dp)
    ) {
        BasicText(
            text = FAKE_STATUS_LOGS[idx], maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = TextStyle(color = Color(0xFFFF2A2A), fontSize = 10.sp, fontFamily = FontFamily.Monospace),
        )
    }
}
