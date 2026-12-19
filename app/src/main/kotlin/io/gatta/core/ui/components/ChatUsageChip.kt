package io.gatta.core.ui.components

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.ui.model.TokenUsageUi
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowListPopup

/**
 * 顶栏的本轮用量胶囊。
 *
 * 底板刻意与 [ApiQuotaChip] 同形同料（34dp 起高、17dp 圆角、白 6.5% 填充 + 白 13% 描边），
 * 两者并排在顶栏时看起来是一对，而不是两种风格的玻璃。
 *
 * 收起态只放一个最值得一眼看到的数字：缓存命中率。命中率高说明请求前缀稳定，
 * 系统提示与历史没有被改动；这比「命中 225K」这种绝对值更能说明问题。
 * 没有用量数据时不渲染，不在顶栏留一个空壳。
 */
@Composable
internal fun ChatUsageChip(
    usage: TokenUsageUi?,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (usage == null || usage.isEmpty) return
    var showDetail by remember { mutableStateOf(false) }
    val cached = usage.cachedTokens
    val input = usage.inputTokens
    val hitRate = cacheHitRate(usage)
    val label = if (hitRate != null) "${hitRate.toInt()}%" else "—"

    Box(modifier = modifier) {
        val palette = LocalInstrumentPalette.current
        Box(
            modifier = Modifier
                .heightIn(min = 34.dp)
                .widthIn(min = 42.dp, max = if (compact) 72.dp else 92.dp)
                .clip(RoundedCornerShape(17.dp))
                .background(palette.surface)
                .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(17.dp))
                .clickable { showDetail = true }
                .padding(horizontal = if (compact) 8.dp else 11.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = MiuixTheme.colorScheme.onSurface,
                fontSize = if (compact) 11.sp else 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        WindowListPopup(
            show = showDetail,
            alignment = PopupPositionProvider.Align.End,
            onDismissRequest = { showDetail = false },
        ) {
            ListPopupColumn {
                Column(
                    modifier = Modifier
                        .widthIn(min = 250.dp, max = 300.dp)
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                ) {
                    Text(
                        text = AppStrings.get(R.string.cuc_000),
                        color = MiuixTheme.colorScheme.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    UsageLine(AppStrings.get(R.string.cuc_001), input?.let(::formatTokens) ?: "—")
                    UsageLine(AppStrings.get(R.string.cuc_002), cached?.let(::formatTokens) ?: "—")
                    UsageLine(AppStrings.get(R.string.cuc_003), hitRate?.let { "${it.toInt()}%" } ?: "—")
                    UsageLine(AppStrings.get(R.string.cuc_004), usage.outputTokens?.let(::formatTokens) ?: "—")
                    usage.reasoningTokens?.let { UsageLine(AppStrings.get(R.string.cuc_005), formatTokens(it)) }
                    usage.contextTokens?.let { UsageLine(AppStrings.get(R.string.cuc_006), formatTokens(it)) }
                }
            }
        }
    }
}

/**
 * 缓存命中率。
 *
 * 各家对 `prompt_tokens` 的口径不一致：OpenAI 官方口径已包含缓存命中，
 * 部分中转站只填未缓存部分。两种情况分母不同，写死任何一种都会算错。
 * 这里用 `contextTokens` 反推：provider 侧 `contextTokens` 一律是「完整输入占用」
 * （见 OpenAiChatCompletionsProvider.parseUsage 与 contextTokens 的两种来源），
 * 因此
 *   context ≈ input + output  → input 已含 cached，分母用 input
 *   context ≈ input + cached + output → input 不含 cached，分母用 input + cached
 * 容差取 [CONTEXT_TOLERANCE]，覆盖 output 之外的零碎计数差异。
 */
internal fun cacheHitRate(usage: TokenUsageUi?): Double? {
    val cached = usage?.cachedTokens?.takeIf { it > 0 } ?: return null
    val base = cacheDenominator(
        inputTokens = usage?.inputTokens,
        cachedTokens = cached,
        contextTokens = usage?.contextTokens,
        outputTokens = usage?.outputTokens,
    ) ?: return null
    if (base <= 0) return null
    return cached.toDouble() / base * 100.0
}

/** 单行口径：`input` 已含缓存时就是它本身，否则要补上缓存部分。 */
internal fun cacheDenominator(
    inputTokens: Int?,
    cachedTokens: Int,
    contextTokens: Int?,
    outputTokens: Int?,
): Int? {
    val input = inputTokens ?: return null
    if (input <= 0) return null
    val context = contextTokens ?: return input
    val output = outputTokens ?: 0
    // context 明显大于「输入 + 输出」时，说明 input 里没有缓存那部分，要补回去。
    //
    // 容差按输出规模放大：provider 之间对 context 的口径差异通常量级与输出同源，
    // 固定 64 在超大输出（长文、代码块）时会被真实差值淹没，在小输出时又可能放过误判。
    val gap = context - (input + output)
    val tolerance = maxOf(CONTEXT_TOLERANCE, output / 16)
    return if (gap > tolerance) input + cachedTokens else input
}

/** 判定口径时允许的偏差：只吸收计数零头，不掩盖真正的重复计入。 */
internal const val CONTEXT_TOLERANCE = 64

/** 紧凑写法：一万以下原样，一万以上按千/兆缩写。数字只会出现在这个弹层里，不需要更复杂。 */
internal fun formatTokens(value: Int): String = when {
    value < 10_000 -> value.toString()
    value < 1_000_000 -> "%.1fK".format(value / 1_000.0).replace(".0K", "K")
    else -> "%.2fM".format(value / 1_000_000.0).replace(".00M", "M")
}

@Composable
private fun UsageLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            fontSize = 12.sp,
            maxLines = 1,
        )
        Text(
            text = value,
            color = MiuixTheme.colorScheme.onSurface,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}
