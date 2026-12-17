package io.gatta.core.ui.screens.trucksim

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 车机仪表盘专用绘制件与配色。
 *
 * 3.9.7 清理：原来的 `RoundGauge` / `LevelBar` / `SegBar` / `TruckDashboard` /
 * `DrivePanel` / `WindowKnob` 一共 1000 多行，从来没有被任何地方调用过
 * ——竖屏手机塞圆形指针表本来就挤，实际走的是「大数字 + 横条」路线。
 * 与其留着让人误以为在用，不如删掉。只保留真正在用的颜色与面板皮肤。
 */

// ── 仪表配色（深夜驾驶舱：蓝黑底 + 暖橙主光） ──────────────
internal val DashBg = Color(0xFF0A0D12)
internal val DashBgTop = Color(0xFF121925)
internal val DashPanel = Color(0xFF12171F)
internal val DashPanelTop = Color(0xFF19202B)
internal val DashPanelHi = Color(0xFF1F2734)
internal val DashHairline = Color(0x17FFFFFF)
internal val DashAmber = Color(0xFFFFA24C)
internal val DashAmberDim = Color(0xFFFFA24C).copy(alpha = 0.28f)
internal val DashGreen = Color(0xFF4ADE80)
internal val DashRed = Color(0xFFFF5A5A)
internal val DashBlue = Color(0xFF4DA3FF)
internal val DashInk = Color(0xFFE9EEF5)
internal val DashInkDim = Color(0xFF8A94A6)
internal val DashTrack = Color(0xFF2A3444)

/**
 * 统一面板皮肤：自上而下的微渐变 + 1dp 发丝描边。
 * 纯色块贴在纯黑底上像剪纸；加一道很淡的边和高光，层次就出来了。
 */
internal fun Modifier.dashPanel(radius: Dp): Modifier {
    val shape = RoundedCornerShape(radius)
    return this
        .background(Brush.verticalGradient(listOf(DashPanelTop, DashPanel)), shape)
        .border(1.dp, DashHairline, shape)
}

/**
 * 转向箭头。亮起来时跟 `blinkPhase` 一起闪。
 *
 * 这是本文件里唯一还在用的图形件——放在顶条两端，
 * 看一眼就知道灯开没开，比再堆一行文字划算。
 */
@Composable
internal fun BlinkArrow(left: Boolean, on: Boolean, blinkPhase: Boolean) {
    val visible = on && blinkPhase
    val color = if (visible) DashGreen else DashInkDim.copy(alpha = 0.2f)
    Canvas(modifier = Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val p = Path().apply {
            if (left) {
                moveTo(w * 0.15f, h * 0.5f)
                lineTo(w * 0.6f, h * 0.15f)
                lineTo(w * 0.6f, h * 0.37f)
                lineTo(w * 0.95f, h * 0.37f)
                lineTo(w * 0.95f, h * 0.63f)
                lineTo(w * 0.6f, h * 0.63f)
                lineTo(w * 0.6f, h * 0.85f)
            } else {
                moveTo(w * 0.85f, h * 0.5f)
                lineTo(w * 0.4f, h * 0.15f)
                lineTo(w * 0.4f, h * 0.37f)
                lineTo(w * 0.05f, h * 0.37f)
                lineTo(w * 0.05f, h * 0.63f)
                lineTo(w * 0.4f, h * 0.63f)
                lineTo(w * 0.4f, h * 0.85f)
            }
            close()
        }
        drawPath(p, color)
    }
}
