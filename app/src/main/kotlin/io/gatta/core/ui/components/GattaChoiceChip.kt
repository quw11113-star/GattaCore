package io.gatta.core.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text

/**
 * 极简仪器风筛选胶囊标签：等宽字 + 朱红选中高亮。
 */
@Composable
internal fun GattaChoiceChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val palette = LocalInstrumentPalette.current
    val container by animateColorAsState(
        targetValue = if (selected) palette.accentSoft else palette.surface,
        animationSpec = tween(durationMillis = 160),
        label = "choice_chip_container",
    )
    val content by animateColorAsState(
        targetValue = when {
            !enabled -> palette.textMuted.copy(alpha = 0.45f)
            selected -> palette.accent
            else -> palette.textSecondary
        },
        animationSpec = tween(durationMillis = 160),
        label = "choice_chip_content",
    )
    val border by animateColorAsState(
        targetValue = if (selected) palette.accent else palette.lineSubtle,
        animationSpec = tween(durationMillis = 160),
        label = "choice_chip_border",
    )
    Text(
        text = text,
        style = InstrumentType.monoCaption.copy(
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        ),
        color = content,
        maxLines = 1,
        modifier = modifier
            .semantics { this.selected = selected }
            .clip(CircleShape)
            .background(container)
            .border(width = if (selected) 1.dp else 0.75.dp, color = border, shape = CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}
