package io.gatta.core.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.TheaterComedy
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.CardColors
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal object GattaPreferenceColors {
    val Blue = Color(0xFF0080FF)
    val Green = StatusSuccess
    val Orange = Color(0xFFFF7700)
    val Yellow = StatusWarning
}

internal object GattaPreferenceDefaults {
    val SidePadding = 16.dp
    val GroupSpacing = 14.dp
    val IconSize = 28.dp
    val IconTextGap = 12.dp
    val ContentStart = SidePadding + IconSize + IconTextGap
    fun contentStart(hasLeading: Boolean) = if (hasLeading) ContentStart else SidePadding
    val RowMinHeight = 52.dp
}

@Composable
internal fun GattaPreferenceTheme(content: @Composable () -> Unit) {
    val palette = LocalInstrumentPalette.current
    val base = MiuixTheme.colorScheme
    val solidBg = if (palette.mode == InstrumentSurfaceMode.VEIL) Color(0xFF0B0D12) else palette.canvas
    val pageColors = base.copy(
        background = solidBg,
        onBackground = palette.textPrimary,
        surface = palette.surface,
        onSurface = palette.textPrimary,
        surfaceVariant = palette.code,
        surfaceContainer = palette.surface,
        surfaceContainerHigh = palette.elevated,
        surfaceContainerHighest = palette.code,
        onSurfaceVariantSummary = palette.textSecondary,
        onSurfaceVariantActions = palette.textSecondary,
        primary = palette.accent,
        onPrimary = Color.White,
        primaryContainer = palette.accentSoft,
        outline = palette.lineStrong,
        dividerLine = palette.lineSubtle,
    )
    MiuixTheme(colors = pageColors, content = content)
}

@Composable
internal fun GattaPreferenceGroup(
    modifier: Modifier = Modifier
        .padding(horizontal = GattaPreferenceDefaults.SidePadding)
        .padding(bottom = GattaPreferenceDefaults.GroupSpacing),
    insideMargin: PaddingValues = PaddingValues(0.dp),
    colors: CardColors = CardDefaults.defaultColors(),
    content: @Composable ColumnScope.() -> Unit,
) {
    GattaCard(modifier = modifier, insideMargin = insideMargin, colors = colors, content = content)
}

@Composable
internal fun GattaPreferenceGroupTitle(text: String, modifier: Modifier = Modifier) {
    val palette = LocalInstrumentPalette.current
    Text(
        text = text,
        style = InstrumentType.sectionHeader,
        color = palette.textMuted,
        modifier = modifier.padding(start = 22.dp, end = 22.dp, top = 6.dp, bottom = 7.dp),
    )
}

@Composable
internal fun GattaPreferenceIcon(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color = LocalInstrumentPalette.current.textPrimary,
    enabled: Boolean = true,
) {
    val palette = LocalInstrumentPalette.current
    val glyphSize = when (icon) {
        Icons.Rounded.Extension, Icons.Rounded.TheaterComedy, Icons.AutoMirrored.Rounded.MenuBook -> 15.dp
        else -> 16.dp
    }
    val shape = RoundedCornerShape(9.dp)
    Box(
        modifier = modifier
            .size(GattaPreferenceDefaults.IconSize)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(palette.elevatedTop.takeOrElse { palette.elevated }, palette.surface),
                ),
            )
            .border(0.5.dp, Brush.verticalGradient(listOf(palette.highlight, palette.lineSubtle)), shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(glyphSize),
            tint = if (enabled) tint else palette.textMuted.copy(alpha = 0.45f),
        )
    }
}

@Composable
internal fun GattaPreferenceIcon(
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    tint: Color = LocalInstrumentPalette.current.textPrimary,
    enabled: Boolean = true,
) {
    val palette = LocalInstrumentPalette.current
    val shape = RoundedCornerShape(9.dp)
    Box(
        modifier = modifier
            .size(GattaPreferenceDefaults.IconSize)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(palette.elevatedTop.takeOrElse { palette.elevated }, palette.surface),
                ),
            )
            .border(0.5.dp, Brush.verticalGradient(listOf(palette.highlight, palette.lineSubtle)), shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = if (enabled) tint else palette.textMuted.copy(alpha = 0.45f),
        )
    }
}

@Composable
internal fun GattaPreferenceDivider(hasLeading: Boolean = true, modifier: Modifier = Modifier) {
    val palette = LocalInstrumentPalette.current
    HorizontalDivider(
        modifier = modifier.padding(
            start = GattaPreferenceDefaults.contentStart(hasLeading),
            end = GattaPreferenceDefaults.SidePadding,
        ),
        thickness = 0.5.dp,
        color = palette.lineSubtle,
    )
}

@Composable
internal fun preferenceIconTint(): Color = LocalInstrumentPalette.current.textSecondary
