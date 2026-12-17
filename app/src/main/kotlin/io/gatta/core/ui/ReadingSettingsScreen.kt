package io.gatta.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import io.gatta.core.R
import io.gatta.core.data.model.MAX_BODY_FONT_SIZE
import io.gatta.core.data.model.MAX_BODY_LETTER_SPACING
import io.gatta.core.data.model.MAX_BODY_LINE_HEIGHT
import io.gatta.core.data.model.MAX_MESSAGE_MAX_WIDTH
import io.gatta.core.data.model.MAX_PARAGRAPH_SPACING
import io.gatta.core.data.model.MIN_BODY_FONT_SIZE
import io.gatta.core.data.model.MIN_BODY_LETTER_SPACING
import io.gatta.core.data.model.MIN_BODY_LINE_HEIGHT
import io.gatta.core.data.model.MIN_PARAGRAPH_SPACING
import io.gatta.core.data.model.ReadingPreset
import io.gatta.core.data.model.ReadingSettings
import io.gatta.core.data.model.toSettings
import io.gatta.core.data.repository.ReadingSettingsRepository
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaSliderPreference
import io.gatta.core.ui.components.GattaSwitchPreference
import io.gatta.core.ui.components.MiuixScaffoldPage
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 阅读设置页。
 *
 * 只放「读起来累不累」相关的项：字号、行高、字距、段距、正文宽度、等宽、对比度。
 * 视觉风格（配色、背景、模糊）仍归外观设置页，两者不混。
 *
 * 所有滑块的取值范围直接引用数据层常量，保证「能拖到哪」与「会被接受成什么」一致。
 */
@Composable
internal fun ReadingSettingsScreen(
    onBack: () -> Unit,
) {
    val settings by ReadingSettingsRepository.settingsFlow()
        .collectAsState(initial = ReadingSettings())
    val coroutineScope = rememberCoroutineScope()
    // 预设在本次组合内不会变化，提起一次避免在 items 中重复过滤。
    val presetOptions = remember { ReadingPreset.entries.filter { it != ReadingPreset.CUSTOM } }

    fun update(transform: (ReadingSettings) -> ReadingSettings) {
        coroutineScope.launch {
            ReadingSettingsRepository.update { current ->
                // 任何手动调整都意味着离开预设值，标记为 CUSTOM。
                transform(current).copy(preset = ReadingPreset.CUSTOM)
            }
        }
    }

    fun applyPreset(preset: ReadingPreset) {
        coroutineScope.launch {
            ReadingSettingsRepository.update(preset.toSettings())
        }
    }

    MiuixScaffoldPage(
        title = stringResource(R.string.reading_settings_title),
        onBack = onBack,
    ) {
        item { GattaPreferenceGroupTitle(stringResource(R.string.reading_group_preset)) }
        items(presetOptions.size) { index ->
            val preset = presetOptions[index]
            GattaArrowPreference(
                title = stringResource(preset.titleRes()),
                summary = stringResource(preset.summaryRes()),
                endActions = {
                    if (settings.preset == preset) {
                        Text(
                            text = stringResource(R.string.reading_preset_active),
                            fontSize = MiuixTheme.textStyles.body2.fontSize,
                            color = MiuixTheme.colorScheme.primary,
                        )
                    }
                },
                onClick = { applyPreset(preset) },
            )
            if (index < presetOptions.lastIndex) {
                GattaPreferenceDivider(hasLeading = false)
            }
        }

        item { GattaPreferenceGroupTitle(stringResource(R.string.reading_group_typography)) }
        item {
            GattaSliderPreference(
                title = stringResource(R.string.reading_font_size),
                value = settings.bodyFontSize,
                valueRange = MIN_BODY_FONT_SIZE..MAX_BODY_FONT_SIZE,
                valueLabel = { "${it.toInt()} sp" },
                summary = stringResource(R.string.reading_font_size_summary),
                onValueCommit = { value -> update { it.copy(bodyFontSize = value) } },
            )
        }
        item { GattaPreferenceDivider(hasLeading = false) }
        item {
            GattaSliderPreference(
                title = stringResource(R.string.reading_line_height),
                value = settings.bodyLineHeight,
                valueRange = MIN_BODY_LINE_HEIGHT..MAX_BODY_LINE_HEIGHT,
                valueLabel = { String.format("%.2f", it) },
                summary = stringResource(R.string.reading_line_height_summary),
                showKeyPoints = true,
                keyPoints = listOf(1.3f, 1.5f, 1.6f, 1.8f, 2.0f),
                onValueCommit = { value -> update { it.copy(bodyLineHeight = value) } },
            )
        }
        item { GattaPreferenceDivider(hasLeading = false) }
        item {
            GattaSliderPreference(
                title = stringResource(R.string.reading_letter_spacing),
                value = settings.bodyLetterSpacing,
                valueRange = MIN_BODY_LETTER_SPACING..MAX_BODY_LETTER_SPACING,
                valueLabel = { String.format("%.3f em", it) },
                onValueCommit = { value -> update { it.copy(bodyLetterSpacing = value) } },
            )
        }
        item { GattaPreferenceDivider(hasLeading = false) }
        item {
            GattaSliderPreference(
                title = stringResource(R.string.reading_paragraph_spacing),
                value = settings.paragraphSpacing,
                valueRange = MIN_PARAGRAPH_SPACING..MAX_PARAGRAPH_SPACING,
                valueLabel = { "${it.toInt()} dp" },
                onValueCommit = { value -> update { it.copy(paragraphSpacing = value) } },
            )
        }

        item { GattaPreferenceGroupTitle(stringResource(R.string.reading_group_layout)) }
        item {
            // 文案必须先在这里取好：valueLabel 是普通 lambda，
            // 不是 @Composable 作用域，里面不能调用 stringResource。
            val unlimitedLabel = stringResource(R.string.reading_max_width_unlimited)
            GattaSliderPreference(
                title = stringResource(R.string.reading_max_width),
                value = settings.messageMaxWidth.toFloat(),
                valueRange = 0f..MAX_MESSAGE_MAX_WIDTH.toFloat(),
                valueLabel = { width ->
                    if (width <= 0f) unlimitedLabel
                    else "${width.toInt()} dp"
                },
                summary = stringResource(R.string.reading_max_width_summary),
                showKeyPoints = true,
                keyPoints = listOf(0f, 560f, 720f, 900f),
                onValueCommit = { value -> update { it.copy(messageMaxWidth = value.toInt()) } },
            )
        }
        item { GattaPreferenceDivider(hasLeading = false) }
        item {
            GattaSwitchPreference(
                title = stringResource(R.string.reading_code_monospace),
                summary = stringResource(R.string.reading_code_monospace_summary),
                checked = settings.codeMonospace,
                onCheckedChange = { enabled -> update { it.copy(codeMonospace = enabled) } },
            )
        }
        item { GattaPreferenceDivider(hasLeading = false) }
        item {
            GattaSwitchPreference(
                title = stringResource(R.string.reading_contrast_boost),
                summary = stringResource(R.string.reading_contrast_boost_summary),
                checked = settings.contrastBoost,
                onCheckedChange = { enabled -> update { it.copy(contrastBoost = enabled) } },
            )
        }
    }
}

private fun ReadingPreset.titleRes(): Int = when (this) {
    ReadingPreset.DEFAULT -> R.string.reading_preset_default
    ReadingPreset.COMFORTABLE -> R.string.reading_preset_comfortable
    ReadingPreset.COMPACT -> R.string.reading_preset_compact
    ReadingPreset.TERMINAL -> R.string.reading_preset_terminal
    ReadingPreset.CUSTOM -> R.string.reading_preset_default
}

private fun ReadingPreset.summaryRes(): Int = when (this) {
    ReadingPreset.DEFAULT -> R.string.reading_preset_default_summary
    ReadingPreset.COMFORTABLE -> R.string.reading_preset_comfortable_summary
    ReadingPreset.COMPACT -> R.string.reading_preset_compact_summary
    ReadingPreset.TERMINAL -> R.string.reading_preset_terminal_summary
    ReadingPreset.CUSTOM -> R.string.reading_preset_default_summary
}
