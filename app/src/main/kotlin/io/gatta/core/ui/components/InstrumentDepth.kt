package io.gatta.core.ui.components

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isUnspecified
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur

internal object InstrumentMotion {
    val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
    const val SHORT = 160
    const val MEDIUM = 240
    const val LONG = 320

    fun <T> soft(): SpringSpec<T> = spring(dampingRatio = 0.88f, stiffness = 420f)
    fun <T> snappy(): SpringSpec<T> = spring(dampingRatio = 0.72f, stiffness = 900f)

    fun expandVertical(): EnterTransition =
        expandVertically(
            animationSpec = tween(220, easing = Emphasized),
            expandFrom = Alignment.Top,
        ) + fadeIn(tween(150, easing = EmphasizedDecelerate))

    fun collapseVertical(): ExitTransition =
        shrinkVertically(
            animationSpec = tween(170, easing = EmphasizedAccelerate),
            shrinkTowards = Alignment.Top,
        ) + fadeOut(tween(100, easing = EmphasizedAccelerate))
}

enum class InstrumentElevation { Flat, Raised, Floating, Overlay }

/** 层次表面：双层柔和阴影 + 顶亮底暗的细腻渐变底色 + 顶边受光的渐变描边。 */
@Composable
internal fun Modifier.instrumentSurface(
    shape: Shape,
    elevation: InstrumentElevation = InstrumentElevation.Raised,
    borderColor: Color? = null,
    fill: Brush? = null,
): Modifier {
    val p = LocalInstrumentPalette.current
    val floating = elevation == InstrumentElevation.Floating || elevation == InstrumentElevation.Overlay
    val bottom = if (floating) p.elevated else p.surface
    val top = (if (floating) p.elevatedTop else p.surfaceTop).takeOrElse { bottom }
    var m = this
    val (radius, dy, alpha) = when (elevation) {
        InstrumentElevation.Flat -> Triple(0.dp, 0.dp, 0f)
        InstrumentElevation.Raised -> Triple(16.dp, 4.dp, p.shadowAlpha * 0.6f)
        InstrumentElevation.Floating -> Triple(28.dp, 10.dp, p.shadowAlpha)
        InstrumentElevation.Overlay -> Triple(40.dp, 16.dp, (p.shadowAlpha * 1.2f).coerceAtMost(1f))
    }
    if (alpha > 0f) {
        m = m.dropShadow(
            shape,
            Shadow(
                radius = 2.dp,
                color = p.shadow,
                offset = DpOffset(0.dp, 1.dp),
                alpha = p.shadowAlpha * 0.5f,
            ),
        ).dropShadow(
            shape,
            Shadow(
                radius = radius,
                color = p.shadow,
                offset = DpOffset(0.dp, dy),
                alpha = alpha,
            ),
        )
    }
    return m.clip(shape)
        .background(fill ?: Brush.verticalGradient(listOf(top, bottom)))
        .border(0.75.dp, Brush.verticalGradient(listOf(p.highlight, borderColor ?: p.lineSubtle)), shape)
}

/** 给 squircle（Miuix Card）这类拿不到 Shape 的容器补一条顶边高光。 */
internal fun Modifier.topSpecular(color: Color, cornerRadius: Dp): Modifier = drawWithContent {
    drawContent()
    val r = cornerRadius.toPx()
    val y = 0.75.dp.toPx() / 2f
    if (size.width > r * 2) {
        drawLine(
            brush = Brush.horizontalGradient(
                listOf(Color.Transparent, color, Color.Transparent),
                startX = r * 0.5f,
                endX = size.width - r * 0.5f,
            ),
            start = Offset(r * 0.5f, y),
            end = Offset(size.width - r * 0.5f, y),
            strokeWidth = 0.75.dp.toPx(),
        )
    }
}

/** 按压时轻微缩小。必须和 clickable 共用同一个 interactionSource。 */
internal fun Modifier.pressScale(source: InteractionSource, pressedScale: Float = 0.96f): Modifier = composed {
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(
        if (pressed) pressedScale else 1f,
        InstrumentMotion.snappy(),
        label = "press_scale",
    )
    graphicsLayer {
        scaleX = s
        scaleY = s
    }
}

/** 画布背景用的细腻纵向渐变；Veil 下返回 null（用透明，透出壁纸）。 */
internal fun InstrumentPalette.canvasBrush(): Brush? =
    if (mode == InstrumentSurfaceMode.VEIL || canvasTop.isUnspecified) null
    else Brush.verticalGradient(listOf(canvasTop, canvasBottom))

@Composable
private fun animPaletteColor(target: Color, label: String): Color {
    if (target.isUnspecified) return target
    val animated by animateColorAsState(
        targetValue = target,
        animationSpec = tween(360, easing = InstrumentMotion.Emphasized),
        label = label,
    )
    return animated
}

/** 切换表皮时所有颜色在 360ms 内过渡，而不是瞬间跳变。 */
@Composable
internal fun animatedInstrumentPalette(target: InstrumentPalette): InstrumentPalette {
    val canvasTopTarget = target.canvasTop.takeOrElse { target.canvas }
    val canvasBottomTarget = target.canvasBottom.takeOrElse { target.canvas }
    return InstrumentPalette(
        mode = target.mode,
        canvas = animPaletteColor(target.canvas, "pal_canvas"),
        surface = animPaletteColor(target.surface, "pal_surface"),
        elevated = animPaletteColor(target.elevated, "pal_elevated"),
        code = animPaletteColor(target.code, "pal_code"),
        headerBg = animPaletteColor(target.headerBg, "pal_headerBg"),
        dockBg = animPaletteColor(target.dockBg, "pal_dockBg"),
        lineSubtle = animPaletteColor(target.lineSubtle, "pal_lineSubtle"),
        lineStrong = animPaletteColor(target.lineStrong, "pal_lineStrong"),
        textPrimary = animPaletteColor(target.textPrimary, "pal_textPrimary"),
        textSecondary = animPaletteColor(target.textSecondary, "pal_textSecondary"),
        textMuted = animPaletteColor(target.textMuted, "pal_textMuted"),
        accent = animPaletteColor(target.accent, "pal_accent"),
        accentSoft = animPaletteColor(target.accentSoft, "pal_accentSoft"),
        ok = animPaletteColor(target.ok, "pal_ok"),
        veilOverlay = animPaletteColor(target.veilOverlay, "pal_veilOverlay"),
        surfaceTop = if (target.surfaceTop.isUnspecified) Color.Unspecified else animPaletteColor(target.surfaceTop, "pal_surfaceTop"),
        elevatedTop = if (target.elevatedTop.isUnspecified) Color.Unspecified else animPaletteColor(target.elevatedTop, "pal_elevatedTop"),
        highlight = animPaletteColor(target.highlight, "pal_highlight"),
        shadow = animPaletteColor(target.shadow, "pal_shadow"),
        shadowAlpha = target.shadowAlpha,
        canvasTop = if (target.canvasTop.isUnspecified) Color.Unspecified else animPaletteColor(canvasTopTarget, "pal_canvasTop"),
        canvasBottom = if (target.canvasBottom.isUnspecified) Color.Unspecified else animPaletteColor(canvasBottomTarget, "pal_canvasBottom"),
    )
}

internal val LocalWallpaperBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

/** 悬浮雕塑胶囊顶栏材质：VEIL 开启模糊时用受包裹毛玻璃 + 阴影 + 顶边高光描边；其余模式用 Floating 层次表面。 */
@Composable
internal fun Modifier.instrumentFloatingBar(
    shape: Shape = RoundedCornerShape(22.dp),
): Modifier {
    val palette = LocalInstrumentPalette.current
    val wallpaperBackdrop = LocalWallpaperBackdrop.current
    return if (wallpaperBackdrop != null) {
        this
            .dropShadow(
                shape,
                Shadow(
                    radius = 16.dp,
                    color = palette.shadow,
                    offset = DpOffset(0.dp, 4.dp),
                    alpha = palette.shadowAlpha * 0.65f,
                ),
            )
            .textureBlur(
                backdrop = wallpaperBackdrop,
                shape = shape,
                blurRadius = 22f,
                colors = BlurColors(
                    blendColors = listOf(BlendColorEntry(palette.dockBg)),
                ),
            )
            .border(
                0.75.dp,
                Brush.verticalGradient(listOf(palette.highlight, palette.lineStrong)),
                shape,
            )
    } else {
        this.instrumentSurface(
            shape = shape,
            elevation = InstrumentElevation.Floating,
        )
    }
}

/** 列表/滚动视口上下边缘平滑渐入渐出遮罩（使用 Offscreen + DstIn，适配纯色与 VEIL 壁纸）。 */
internal fun Modifier.verticalEdgeFade(
    top: () -> Float,
    bottom: () -> Float,
    edgeHeight: Dp = 28.dp,
): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val edge = minOf(edgeHeight.toPx(), size.height / 3f)
        if (edge <= 0f || size.height <= 0f) return@drawWithContent
        val topAlpha = top().coerceIn(0f, 1f)
        val bottomAlpha = bottom().coerceIn(0f, 1f)
        if (topAlpha > 0.001f || bottomAlpha > 0.001f) {
            val edgeFrac = edge / size.height
            val midFrac = edgeFrac * 0.45f
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 1f - topAlpha),
                    midFrac to Color.Black.copy(alpha = 1f - topAlpha * 0.35f),
                    edgeFrac to Color.Black,
                    (1f - edgeFrac) to Color.Black,
                    (1f - midFrac) to Color.Black.copy(alpha = 1f - bottomAlpha * 0.35f),
                    1f to Color.Black.copy(alpha = 1f - bottomAlpha),
                ),
                blendMode = BlendMode.DstIn,
            )
        }
    }
