package io.gatta.core.ui.voice

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.gatta.core.R
import io.gatta.core.data.model.GeminiTtsModel
import io.gatta.core.data.model.MiniMaxTtsModel
import io.gatta.core.data.model.SpeechCredentialField
import io.gatta.core.data.model.TtsProvider
import io.gatta.core.ui.components.GattaOverlayDropdownPreference
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle

@Composable
internal fun GeminiConnectionSection(store: SpeechSettingsStore) {
    val config = store.settings.geminiTts
    SpeechApiKeyConnectionSection(
        baseUrl = config.baseUrl,
        apiKey = store.credentials.geminiTts,
        onBaseUrl = { store.edit(store.settings.copy(geminiTts = config.copy(baseUrl = it))) },
        onApiKey = { store.credential(SpeechCredentialField.GEMINI_TTS, it) },
        note = stringResource(R.string.speech_gemini_connection_note),
    ) {
        GattaOverlayDropdownPreference(
            title = stringResource(R.string.speech_tts_model),
            items = listOf(
                stringResource(R.string.speech_gemini_flash),
                stringResource(R.string.speech_gemini_flash_lite),
            ),
            selectedIndex = config.model.ordinal,
            onSelectedIndexChange = { index ->
                GeminiTtsModel.entries.getOrNull(index)?.let {
                    store.edit(store.settings.copy(geminiTts = config.copy(model = it)))
                }
            },
        )
    }
}

@Composable
internal fun MiniMaxConnectionSection(store: SpeechSettingsStore) {
    val config = store.settings.minimaxTts
    SpeechApiKeyConnectionSection(
        baseUrl = config.baseUrl,
        apiKey = store.credentials.minimaxTts,
        onBaseUrl = { store.edit(store.settings.copy(minimaxTts = config.copy(baseUrl = it))) },
        onApiKey = { store.credential(SpeechCredentialField.MINIMAX_TTS, it) },
        note = stringResource(R.string.speech_minimax_connection_note),
    ) {
        GattaOverlayDropdownPreference(
            title = stringResource(R.string.speech_tts_model),
            items = listOf(
                stringResource(R.string.speech_minimax_turbo),
                stringResource(R.string.speech_minimax_hd),
            ),
            selectedIndex = config.model.ordinal,
            onSelectedIndexChange = { index ->
                MiniMaxTtsModel.entries.getOrNull(index)?.let {
                    store.edit(store.settings.copy(minimaxTts = config.copy(model = it)))
                }
            },
        )
    }
}

@Composable
private fun SpeechApiKeyConnectionSection(
    baseUrl: String,
    apiKey: String,
    onBaseUrl: (String) -> Unit,
    onApiKey: (String) -> Unit,
    note: String,
    model: @Composable () -> Unit,
) {
    Column {
        GattaPreferenceGroupTitle(stringResource(R.string.speech_group_connection))
        GattaPreferenceGroup {
            model()
            GattaPreferenceDivider(hasLeading = false)
            SpeechFieldColumn {
                SpeechField("API Key", apiKey, secret = true, onChange = { onApiKey(it.trim()) })
                SpeechField(stringResource(R.string.speech_base_url), baseUrl, onChange = { onBaseUrl(it.trim()) })
            }
        }
        SpeechNote(note)
    }
}

/** 只呈现该服务实际支持的发声参数。 */
@Composable
internal fun SpeechDeliveryFields(store: SpeechSettingsStore) {
    when (store.settings.tts) {
        TtsProvider.GEMINI -> {
            val config = store.settings.geminiTts
            GattaPreferenceDivider(hasLeading = false)
            SpeechFieldColumn {
                SpeechField(
                    label = stringResource(R.string.speech_gemini_style),
                    value = config.style,
                    singleLine = false,
                    onChange = { store.edit(store.settings.copy(geminiTts = config.copy(style = it))) },
                )
            }
        }
        TtsProvider.MINIMAX -> {
            val config = store.settings.minimaxTts
            val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
                .plus(config.speed).distinct().sorted()
            GattaPreferenceDivider(hasLeading = false)
            GattaOverlayDropdownPreference(
                title = stringResource(R.string.speech_speed),
                items = speeds.map { "$it×" },
                selectedIndex = speeds.indexOf(config.speed),
                onSelectedIndexChange = { index ->
                    speeds.getOrNull(index)?.let {
                        store.edit(store.settings.copy(minimaxTts = config.copy(speed = it)))
                    }
                },
            )
        }
        TtsProvider.SOVITS -> {
            val config = store.settings.sovitsTts
            GattaPreferenceDivider(hasLeading = false)
            SpeechFieldColumn {
                SpeechField(
                    label = stringResource(R.string.speech_sovits_temperature),
                    value = config.temperature.toString(),
                    onChange = { it.trim().toFloatOrNull()?.let { value ->
                        store.edit(store.settings.copy(sovitsTts = config.copy(temperature = value)))
                    } },
                )
                SpeechField(
                    label = stringResource(R.string.speech_sovits_top_k),
                    value = config.topK.toString(),
                    onChange = { it.trim().toIntOrNull()?.let { value ->
                        store.edit(store.settings.copy(sovitsTts = config.copy(topK = value)))
                    } },
                )
                SpeechField(
                    label = stringResource(R.string.speech_sovits_top_p),
                    value = config.topP.toString(),
                    onChange = { it.trim().toFloatOrNull()?.let { value ->
                        store.edit(store.settings.copy(sovitsTts = config.copy(topP = value)))
                    } },
                )
                SpeechField(
                    label = stringResource(R.string.speech_sovits_speed),
                    value = config.speedFactor.toString(),
                    onChange = { it.trim().toFloatOrNull()?.let { value ->
                        store.edit(store.settings.copy(sovitsTts = config.copy(speedFactor = value)))
                    } },
                )
                SpeechField(
                    label = stringResource(R.string.speech_sovits_repetition),
                    value = config.repetitionPenalty.toString(),
                    onChange = { it.trim().toFloatOrNull()?.let { value ->
                        store.edit(store.settings.copy(sovitsTts = config.copy(repetitionPenalty = value)))
                    } },
                )
                SpeechField(
                    label = stringResource(R.string.speech_sovits_sample_rate),
                    value = config.sampleRate.toString(),
                    onChange = { it.trim().toIntOrNull()?.let { value ->
                        store.edit(store.settings.copy(sovitsTts = config.copy(sampleRate = value)))
                    } },
                )
            }
        }
        TtsProvider.NONE, TtsProvider.QWEN, TtsProvider.DOUBAO, TtsProvider.SYSTEM -> Unit
    }
}

/**
 * 本地 GPT-SoVITS：地址与参考音都在这里配，发声参数见 [SpeechDeliveryFields]。
 * 没有 API Key —— 服务在局域网内、默认不鉴权。
 */
@Composable
internal fun SovitsConnectionSection(store: SpeechSettingsStore) {
    val config = store.settings.sovitsTts
    Column {
        GattaPreferenceGroupTitle(stringResource(R.string.speech_group_connection))
        GattaPreferenceGroup {
            SpeechFieldColumn {
                SpeechField(
                    label = stringResource(R.string.speech_base_url),
                    value = config.baseUrl,
                    onChange = { store.edit(store.settings.copy(sovitsTts = config.copy(baseUrl = it.trim()))) },
                )
                SpeechField(
                    label = stringResource(R.string.speech_sovits_ref_audio),
                    value = config.refAudioPath,
                    singleLine = false,
                    onChange = { store.edit(store.settings.copy(sovitsTts = config.copy(refAudioPath = it.trim()))) },
                )
                SpeechField(
                    label = stringResource(R.string.speech_sovits_prompt_text),
                    value = config.promptText,
                    singleLine = false,
                    onChange = { store.edit(store.settings.copy(sovitsTts = config.copy(promptText = it.trim()))) },
                )
            }
        }
        SpeechNote(stringResource(R.string.speech_sovits_connection_note))
    }
}
