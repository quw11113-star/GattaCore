package io.gatta.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 对话页顶栏的后台任务胶囊：`● 2 · 1`（运行中 2 个、1 条新结果）。
 *
 * 和 ChatUsageChip 同形同料（34dp 起高、17dp 圆角、白 6.5% 填充 + 白 13% 描边），
 * 两者并排时是一对，而不是两种风格的玻璃。
 *
 * 只回答一件事：现在后台有没有活、有没有我没看的结果。点一下进任务中心，
 * 不在顶栏摊开列表——对话页本来就满了。
 */
@Composable
internal fun ChatSubagentCapsule(
    running: Int,
    unread: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (running <= 0 && unread <= 0) return
    val colors = MiuixTheme.colorScheme
    val palette = LocalInstrumentPalette.current
    Row(
        modifier = modifier
            .heightIn(min = 34.dp)
            .widthIn(min = 46.dp, max = 96.dp)
            .clip(RoundedCornerShape(17.dp))
            .background(palette.surface)
            .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(17.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (running > 0) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(colors.primary),
            )
            Text(
                text = running.toString(),
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurface,
                maxLines = 1,
            )
        }
        if (unread > 0) {
            if (running > 0) {
                Text(
                    text = "·",
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary.copy(alpha = 0.6f),
                    maxLines = 1,
                )
            }
            Text(
                text = unread.toString(),
                style = MiuixTheme.textStyles.footnote2,
                color = colors.primary,
                maxLines = 1,
            )
        }
    }
}
