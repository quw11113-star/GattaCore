package io.gatta.core.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextButtonColors
import top.yukonga.miuix.kmp.layout.DialogDefaults
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.window.WindowDialog

internal object GattaControlDefaults {
    val ButtonCornerRadius = 12.dp
    val ButtonMinHeight = 42.dp
    val ButtonPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
    val DialogInsideMargin = DpSize(24.dp, 24.dp)
    val DialogOutsideMargin = DpSize(16.dp, 16.dp)
}

@Composable
internal fun GattaTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = GattaControlDefaults.ButtonCornerRadius,
    minWidth: Dp = ButtonDefaults.MinWidth,
    minHeight: Dp = GattaControlDefaults.ButtonMinHeight,
    colors: TextButtonColors = ButtonDefaults.textButtonColors(),
    insideMargin: PaddingValues = GattaControlDefaults.ButtonPadding,
    textStyle: TextStyle? = null,
    interactionSource: MutableInteractionSource? = null,
    indication: Indication? = LocalIndication.current,
) = TextButton(
    text = text,
    onClick = onClick,
    modifier = modifier,
    enabled = enabled,
    cornerRadius = cornerRadius,
    minWidth = minWidth,
    minHeight = minHeight,
    colors = colors,
    insideMargin = insideMargin,
    textStyle = textStyle ?: InstrumentType.label.copy(fontWeight = FontWeight.SemiBold),
    interactionSource = interactionSource,
    indication = indication,
)

@Composable
internal fun GattaWindowDialog(
    show: Boolean,
    title: String? = null,
    summary: String? = null,
    modifier: Modifier = Modifier,
    onDismissRequest: (() -> Unit)? = null,
    onDismissFinished: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    GattaPreferenceTheme {
        val palette = LocalInstrumentPalette.current
        WindowDialog(
            show = show,
            title = title,
            summary = summary,
            modifier = modifier,
            backgroundColor = palette.elevated,
            onDismissRequest = onDismissRequest,
            onDismissFinished = onDismissFinished,
            cornerRadius = DialogDefaults.CornerRadius,
            insideMargin = GattaControlDefaults.DialogInsideMargin,
            outsideMargin = GattaControlDefaults.DialogOutsideMargin,
            maxWidth = DialogDefaults.MaxWidth,
            content = { GattaPreferenceTheme { content() } },
        )
    }
}

@Composable
internal fun GattaOverlayDialog(
    show: Boolean,
    title: String? = null,
    summary: String? = null,
    modifier: Modifier = Modifier,
    onDismissRequest: (() -> Unit)? = null,
    onDismissFinished: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    GattaPreferenceTheme {
        val palette = LocalInstrumentPalette.current
        OverlayDialog(
            show = show,
            title = title,
            summary = summary,
            modifier = modifier,
            backgroundColor = palette.elevated,
            onDismissRequest = onDismissRequest,
            onDismissFinished = onDismissFinished,
            cornerRadius = DialogDefaults.CornerRadius,
            insideMargin = GattaControlDefaults.DialogInsideMargin,
            outsideMargin = GattaControlDefaults.DialogOutsideMargin,
            maxWidth = DialogDefaults.MaxWidth,
            content = { GattaPreferenceTheme { content() } },
        )
    }
}

/**
 * 全应用统一硬件拨动开关（朱红激活态 + 弹簧位移 + 触觉反馈）。
 * 当 onCheckedChange 为 null 时（例如嵌在 GattaSwitchPreference 整行 toggleable 内）
 * 仅作视觉呈现，避免双击冲突。
 */
@Composable
internal fun GattaSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val palette = LocalInstrumentPalette.current
    val haptic = LocalHapticFeedback.current
    val trackColor by animateColorAsState(
        targetValue = if (checked) palette.accentSoft else palette.code,
        animationSpec = tween(180, easing = InstrumentMotion.Emphasized),
        label = "gatta_switch_track",
    )
    val borderColor by animateColorAsState(
        targetValue = if (checked) palette.accent else palette.lineStrong,
        animationSpec = tween(180, easing = InstrumentMotion.Emphasized),
        label = "gatta_switch_border",
    )
    val knobColor by animateColorAsState(
        targetValue = if (checked) palette.accent else palette.textSecondary,
        animationSpec = tween(180, easing = InstrumentMotion.Emphasized),
        label = "gatta_switch_knob",
    )
    val knobOffset by animateDpAsState(
        targetValue = if (checked) 18.dp else 0.dp,
        animationSpec = InstrumentMotion.soft(),
        label = "gatta_switch_offset",
    )

    val clickModifier = if (onCheckedChange != null) {
        Modifier.clickable(
            enabled = enabled,
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
        ) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onCheckedChange(!checked)
        }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .width(42.dp)
            .height(24.dp)
            .clip(CircleShape)
            .background(trackColor)
            .border(1.dp, borderColor, CircleShape)
            .then(clickModifier)
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = knobOffset)
                .size(16.dp)
                .clip(CircleShape)
                .background(knobColor),
        )
    }
}
