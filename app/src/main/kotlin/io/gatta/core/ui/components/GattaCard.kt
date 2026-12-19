package io.gatta.core.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardColors
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.utils.PressFeedbackType

internal object GattaCardDefaults {
    val CornerRadius = 20.dp
}

@Composable
internal fun GattaCard(
    modifier: Modifier = Modifier,
    insideMargin: PaddingValues = CardDefaults.InsideMargin,
    colors: CardColors = CardDefaults.defaultColors(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    val shadowShape = RoundedCornerShape(GattaCardDefaults.CornerRadius)
    Card(
        modifier = modifier
            .dropShadow(
                shadowShape,
                Shadow(radius = 2.dp, color = palette.shadow, offset = DpOffset(0.dp, 1.dp), alpha = palette.shadowAlpha * 0.5f),
            )
            .dropShadow(
                shadowShape,
                Shadow(radius = 16.dp, color = palette.shadow, offset = DpOffset(0.dp, 4.dp), alpha = palette.shadowAlpha * 0.6f),
            )
            .squircleBorder(
                width = 0.75.dp,
                color = palette.lineSubtle,
                cornerRadius = GattaCardDefaults.CornerRadius,
            )
            .topSpecular(palette.highlight, GattaCardDefaults.CornerRadius),
        cornerRadius = GattaCardDefaults.CornerRadius,
        insideMargin = insideMargin,
        colors = colors,
        content = content,
    )
}

@Composable
internal fun GattaCard(
    modifier: Modifier = Modifier,
    insideMargin: PaddingValues = CardDefaults.InsideMargin,
    colors: CardColors = CardDefaults.defaultColors(),
    pressFeedbackType: PressFeedbackType = PressFeedbackType.None,
    showIndication: Boolean = false,
    holdDownState: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    val shadowShape = RoundedCornerShape(GattaCardDefaults.CornerRadius)
    Card(
        modifier = modifier
            .dropShadow(
                shadowShape,
                Shadow(radius = 2.dp, color = palette.shadow, offset = DpOffset(0.dp, 1.dp), alpha = palette.shadowAlpha * 0.5f),
            )
            .dropShadow(
                shadowShape,
                Shadow(radius = 16.dp, color = palette.shadow, offset = DpOffset(0.dp, 4.dp), alpha = palette.shadowAlpha * 0.6f),
            )
            .squircleBorder(
                width = if (holdDownState) 1.dp else 0.75.dp,
                color = if (holdDownState) palette.accent else palette.lineSubtle,
                cornerRadius = GattaCardDefaults.CornerRadius,
            )
            .topSpecular(palette.highlight, GattaCardDefaults.CornerRadius),
        cornerRadius = GattaCardDefaults.CornerRadius,
        insideMargin = insideMargin,
        colors = colors,
        pressFeedbackType = pressFeedbackType,
        showIndication = showIndication,
        holdDownState = holdDownState,
        onClick = onClick,
        onLongPress = onLongPress,
        content = content,
    )
}
