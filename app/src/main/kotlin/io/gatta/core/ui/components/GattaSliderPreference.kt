package io.gatta.core.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 带标题、实时数值与滑块的可调偏好项。
 *
 * 采用「草稿 + 松手提交」模式，与现有界面缩放项的写法和手感保持一致：
 * 拖动过程中只更新草稿以驱动回显，松手才写盘。实时提交会让每次
 * 像素级移动都触发一次持久化，既卡顿又耗电。
 *
 * [value] 变化时（例如预设切换）草稿会跟随刷新，避免显示旧值。
 */
@Composable
internal fun GattaSliderPreference(
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueCommit: (Float) -> Unit,
    valueLabel: (Float) -> String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    showKeyPoints: Boolean = false,
    keyPoints: List<Float> = emptyList(),
    enabled: Boolean = true,
    valueColor: Color = MiuixTheme.colorScheme.primary,
) {
    // 草稿与外部值同步：外部变化时重建，用户拖动时以草稿为准。
    var draft by remember(value) { mutableFloatStateOf(value.coerceIn(valueRange)) }
    GattaPreference(
        title = title,
        summary = summary,
        modifier = modifier,
        enabled = enabled,
        endActions = {
            Text(
                text = valueLabel(draft),
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = if (enabled) valueColor else MiuixTheme.colorScheme.onSurfaceVariantActions,
                textAlign = TextAlign.End,
            )
        },
        bottomAction = {
            Slider(
                value = draft,
                onValueChange = { if (enabled) draft = it.coerceIn(valueRange) },
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                valueRange = valueRange,
                onValueChangeFinished = { onValueCommit(draft) },
                showKeyPoints = showKeyPoints,
                keyPoints = keyPoints,
                magnetThreshold = 0.01f,
                hapticEffect = SliderDefaults.SliderHapticEffect.Step,
                enabled = enabled,
            )
        },
    )
}
