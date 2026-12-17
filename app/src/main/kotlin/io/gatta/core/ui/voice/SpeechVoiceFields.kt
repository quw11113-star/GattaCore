package io.gatta.core.ui.voice

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.gatta.core.R
import io.gatta.core.data.model.TtsProvider
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaDropdownPreference
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 播报音色：预设音色或自定义音色 ID。 */
@Composable
internal fun SpeechVoiceSection(store: SpeechSettingsStore) {
    val settings = store.settings
    // 本地自训练音色由参考音频决定，没有可选音色 ID，只呈现发声参数。
    if (settings.tts == TtsProvider.SYSTEM) {
        Column {
            GattaPreferenceGroupTitle(stringResource(R.string.speech_group_voice))
            GattaPreferenceGroup {
                SpeechDeliveryFields(store)
                SpeechVolumeSlider(store)
            }
            SpeechNote(stringResource(R.string.speech_tts_system_note))
        }
        return
    }
    if (settings.tts == TtsProvider.SOVITS) {
        Column {
            GattaPreferenceGroupTitle(stringResource(R.string.speech_group_voice))
            GattaPreferenceGroup {
                SpeechDeliveryFields(store)
                SpeechVolumeSlider(store)
            }
            SpeechNote(stringResource(R.string.speech_sovits_voice_note))
        }
        return
    }
    val voice = when (settings.tts) {
        TtsProvider.NONE, TtsProvider.SOVITS, TtsProvider.SYSTEM -> return
        TtsProvider.QWEN -> settings.qwenVoice
        TtsProvider.DOUBAO -> settings.doubaoVoice
        TtsProvider.GEMINI -> settings.geminiTts.voice
        TtsProvider.MINIMAX -> settings.minimaxTts.voice
    }
    val presets = SpeechVoicePresets.forProvider(settings.tts)
    val presetIndex = presets.indexOfFirst { it.id == voice }
    var editingCustom by rememberSaveable(settings.tts) { mutableStateOf(false) }
    val custom = editingCustom || presetIndex < 0
    val change: (String) -> Unit = {
        store.edit(when (settings.tts) {
            TtsProvider.NONE -> settings
            TtsProvider.QWEN -> settings.copy(qwenVoice = it)
            TtsProvider.DOUBAO -> settings.copy(doubaoVoice = it)
            TtsProvider.GEMINI -> settings.copy(geminiTts = settings.geminiTts.copy(voice = it))
            TtsProvider.MINIMAX -> settings.copy(minimaxTts = settings.minimaxTts.copy(voice = it))
            TtsProvider.SOVITS, TtsProvider.SYSTEM -> settings
        })
    }

    Column {
        GattaPreferenceGroupTitle(stringResource(R.string.speech_group_voice))
        GattaPreferenceGroup {
            GattaDropdownPreference(
                title = stringResource(R.string.speech_voice),
                items = presets.map { preset ->
                    DropdownItem(text = stringResource(preset.name), summary = stringResource(preset.summary))
                } + DropdownItem(text = stringResource(R.string.speech_voice_custom)),
                selectedIndex = if (custom) presets.size else presetIndex,
                useWindow = false,
                onSelectedIndexChange = { index ->
                    val preset = presets.getOrNull(index)
                    editingCustom = preset == null
                    if (preset != null) change(preset.id) else if (!custom) change("")
                },
            )
            AnimatedVisibility(visible = custom) {
                Column {
                    GattaPreferenceDivider(hasLeading = false)
                    SpeechFieldColumn {
                        SpeechField(
                            label = stringResource(R.string.speech_voice_id),
                            value = voice,
                            onChange = { change(it.trim()) },
                        )
                    }
                }
            }
            SpeechDeliveryFields(store)
            SpeechVolumeSlider(store)
        }
        SpeechNote(
            stringResource(
                when (settings.tts) {
                    TtsProvider.QWEN -> R.string.speech_qwen_voice_note
                    TtsProvider.DOUBAO -> R.string.speech_doubao_voice_note
                    TtsProvider.GEMINI -> R.string.speech_gemini_voice_note
                    TtsProvider.MINIMAX -> R.string.speech_minimax_voice_note
                    TtsProvider.SOVITS -> R.string.speech_sovits_voice_note
                    TtsProvider.SYSTEM -> R.string.speech_tts_system_note
                    TtsProvider.NONE -> error("No synthesis provider")
                },
            ),
        )
    }
}

/**
 * 播报音量。用 AudioTrack.setVolume 实现，**不碰系统音量**——
 * 2026-11-09 曾把系统音量拉满，把用户后台播放的音乐一起放大了。
 */
@Composable
internal fun SpeechVolumeSlider(store: SpeechSettingsStore) {
    val current = store.settings.volume.coerceIn(0, 100)
    var draft by rememberSaveable { mutableStateOf(current.toFloat()) }
    GattaPreferenceDivider(hasLeading = false)
    GattaArrowPreference(
        title = stringResource(R.string.speech_volume),
        summary = stringResource(R.string.speech_volume_summary),
        endActions = {
            Text(
                text = "${draft.roundToInt()}%",
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = MiuixTheme.colorScheme.onSurfaceVariantActions,
            )
        },
        bottomAction = {
            Slider(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.fillMaxWidth(),
                valueRange = 0f..100f,
                onValueChangeFinished = {
                    store.edit(store.settings.copy(volume = draft.roundToInt().coerceIn(0, 100)))
                },
                showKeyPoints = true,
                keyPoints = listOf(0f, 50f, 100f),
                magnetThreshold = 1f,
                hapticEffect = SliderDefaults.SliderHapticEffect.Step,
            )
        },
        onClick = {},
    )
}
