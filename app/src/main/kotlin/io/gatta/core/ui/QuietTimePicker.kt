package io.gatta.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.ui.components.GattaWindowDialog
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 安静时段的时间选择器。
 *
 * 用上下加减代替滚轮：滚轮在这个高度上滑动精度差，而时段调整通常只差半小时，
 * 步进按钮反而更好按。步长固定 15 分钟，覆盖绝大多数使用习惯。
 *
 * 结果以「一天中的第几分钟」返回，由调用方决定写入方式，
 * 组件本身不持久化、不校验跨午夜关系——那是数据层的职责。
 */
@Composable
internal fun QuietTimePicker(
    initialMinutes: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var minutes by remember(initialMinutes) { mutableIntStateOf(initialMinutes.coerceIn(0, MINUTES_PER_DAY - 1)) }

    GattaWindowDialog(
        show = true,
        title = stringResource(R.string.gatta_gifts_quiet_picker_title),
        onDismissRequest = onDismiss,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StepColumn(
                label = stringResource(R.string.gatta_gifts_hour),
                value = minutes / 60,
                onStep = { delta ->
                    val hour = ((minutes / 60) + delta + 24) % 24
                    minutes = hour * 60 + minutes % 60
                },
            )
            Text(
                text = ":",
                style = MiuixTheme.textStyles.title2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            StepColumn(
                label = stringResource(R.string.gatta_gifts_minute),
                value = minutes % 60,
                onStep = { delta ->
                    val minute = ((minutes % 60) + delta * STEP_MINUTES + 60) % 60
                    minutes = (minutes / 60) * 60 + minute
                },
            )
        }
        Text(
            text = "%02d:%02d".format(minutes / 60, minutes % 60),
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(text = stringResource(R.string.gatta_gifts_cancel), onClick = onDismiss)
            TextButton(
                text = stringResource(R.string.gatta_gifts_confirm),
                onClick = { onConfirm(minutes) },
            )
        }
    }
}

@Composable
private fun StepColumn(
    label: String,
    value: Int,
    onStep: (Int) -> Unit,
) {
    androidx.compose.foundation.layout.Column(
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TextButton(text = "+", onClick = { onStep(1) })
        Text(
            text = "%02d".format(value),
            style = MiuixTheme.textStyles.title2,
        )
        TextButton(text = "−", onClick = { onStep(-1) })
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

private const val MINUTES_PER_DAY = 24 * 60

/** 分钟步进：60 分钟 / 4 = 15 分钟。 */
private const val STEP_MINUTES = 4
