package io.gatta.core.ui.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.agent.voice.validateSpeechSettings
import io.gatta.core.data.model.AsrProvider
import io.gatta.core.data.model.SpeechSettings
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaOverlayDropdownPreference
import io.gatta.core.ui.components.GattaPreference
import io.gatta.core.ui.components.LocalInstrumentPalette
import io.gatta.core.ui.components.GattaPreferenceColors
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaPreferenceIcon
import io.gatta.core.ui.components.GattaSwitchPreference
import io.gatta.core.ui.components.GattaTextButton
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.components.StatusError
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.gatta.core.ui.components.preferenceIconTint

@Composable
internal fun SpeechRecognitionScreen(onBack: () -> Unit, onOpenOss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SpeechSettingsStore(context, scope) }
    SpeechLifecycle { store.stop() }
    val settings = store.settings

    MiuixScaffoldPage(
        title = stringResource(R.string.speech_recognition_title),
        onBack = onBack,
        modifier = Modifier.imePadding(),
    ) {
        if (!store.loaded) {
            item(key = "loading") { SpeechLoadingState(store.message) }
            return@MiuixScaffoldPage
        }
        item(key = "recognition_enabled") {
            GattaPreferenceGroup {
                GattaSwitchPreference(
                    title = stringResource(R.string.speech_recognition_enabled),
                    summary = stringResource(R.string.speech_recognition_enabled_summary),
                    checked = settings.recognitionEnabled,
                    onCheckedChange = { store.edit(settings.copy(recognitionEnabled = it)) },
                )
            }
        }
        if (settings.recognitionEnabled) {
            item(key = "service_title") {
                GattaPreferenceGroupTitle(stringResource(R.string.speech_group_service))
            }
            item(key = "service") {
                Column {
                    GattaPreferenceGroup {
                        GattaOverlayDropdownPreference(
                            title = stringResource(R.string.speech_service_and_model),
                            items = AsrProvider.entries.map { it.label() },
                            selectedIndex = settings.asr.ordinal,
                            onSelectedIndexChange = { index ->
                                AsrProvider.entries.getOrNull(index)?.let { store.edit(settings.copy(asr = it)) }
                            },
                        )
                    }
                    SpeechNote(
                        stringResource(
                            when (settings.asr) {
                                AsrProvider.SYSTEM -> R.string.speech_asr_note_system
                                AsrProvider.SYSTEM_ON_DEVICE -> R.string.speech_asr_note_on_device
                                AsrProvider.LOCAL_SENSEVOICE -> R.string.speech_asr_note_sensevoice
                                AsrProvider.QWEN_REALTIME, AsrProvider.DOUBAO -> R.string.speech_asr_note_streaming
                                AsrProvider.QWEN_FLASH -> R.string.speech_asr_note_flash
                                AsrProvider.QWEN_FILE -> R.string.speech_asr_note_file
                            },
                        ),
                    )
                }
            }
            if (settings.asr !in setOf(AsrProvider.SYSTEM, AsrProvider.SYSTEM_ON_DEVICE, AsrProvider.LOCAL_SENSEVOICE)) {
                item(key = "connection") {
                    SpeechConnectionSection(store, synthesis = false)
                }
            }
            if (settings.asr !in setOf(AsrProvider.SYSTEM, AsrProvider.SYSTEM_ON_DEVICE, AsrProvider.LOCAL_SENSEVOICE, AsrProvider.DOUBAO)) {
                item(key = "language") {
                    GattaPreferenceGroup {
                        SpeechFieldColumn {
                            SpeechField(
                                label = stringResource(R.string.speech_language_hint),
                                value = settings.language,
                                onChange = { store.edit(settings.copy(language = it.trim())) },
                            )
                        }
                    }
                }
            }
            item(key = "result_title") {
                GattaPreferenceGroupTitle(stringResource(R.string.speech_group_result))
            }
            item(key = "result") {
                SpeechResultSection(store)
            }
            if (settings.asr == AsrProvider.QWEN_FILE) {
                item(key = "oss") {
                    GattaPreferenceGroup {
                        GattaArrowPreference(
                            title = stringResource(R.string.speech_oss_title),
                            summary = settings.oss.bucket.ifBlank { stringResource(R.string.speech_oss_configure) },
                            startAction = {
                                GattaPreferenceIcon(icon = Icons.Rounded.CloudUpload, tint = preferenceIconTint())
                            },
                            onClick = onOpenOss,
                        )
                    }
                }
            }
            item(key = "test") {
                SpeechRecognitionTestSection(store)
            }
        } else {
            item(key = "recognition_disabled_note") {
                SpeechNote(stringResource(R.string.speech_recognition_disabled_note))
            }
        }
        item(key = "save") {
            SpeechSaveBlock(store) {
                validateSpeechSettings(store.settings, store.credentials, synthesis = false)
            }
        }
    }
}

/** 短音频与文件转写只在录音结束后识别，没有停顿判定，因此只对流式与系统识别提供自动发送。 */
@Composable
private fun SpeechResultSection(store: SpeechSettingsStore) {
    val settings = store.settings
    val streaming = settings.asr != AsrProvider.QWEN_FLASH && settings.asr != AsrProvider.QWEN_FILE
    val options = SpeechSettings.AUTO_SEND_SILENCE_OPTIONS
    Column {
        GattaPreferenceGroup {
            if (streaming) {
                GattaOverlayDropdownPreference(
                    title = stringResource(R.string.speech_auto_send_title),
                    items = options.map { millis ->
                        if (millis == 0) {
                            stringResource(R.string.speech_auto_send_off)
                        } else {
                            stringResource(R.string.speech_auto_send_seconds, (millis / 1_000f).toString().removeSuffix(".0"))
                        }
                    },
                    selectedIndex = options.indexOf(settings.autoSendSilenceMs)
                        .takeIf { it >= 0 }
                        ?: options.indexOf(SpeechSettings.DEFAULT_AUTO_SEND_SILENCE_MS),
                    onSelectedIndexChange = { index ->
                        options.getOrNull(index)?.let { store.edit(settings.copy(autoSendSilenceMs = it)) }
                    },
                )
            }
            GattaSwitchPreference(
                title = stringResource(R.string.speech_refine_title),
                summary = stringResource(R.string.speech_refine_summary),
                checked = settings.refineTranscript,
                onCheckedChange = { store.edit(settings.copy(refineTranscript = it)) },
            )
        }
        if (streaming) SpeechNote(stringResource(R.string.speech_auto_send_note))
    }
}

/** 使用当前草稿调用正式识别链路；进行中点击行完成，右侧可取消。 */
@Composable
private fun SpeechRecognitionTestSection(store: SpeechSettingsStore) {
    val state by store.recognition.state.collectAsState()
    val request = rememberSpeechPermission { store.recognition.start(store.settings, store.credentials) }
    val summary = state.error
        ?: state.preview.take(200).ifBlank { state.progress }.ifBlank { null }

    Column {
        GattaPreferenceGroupTitle(stringResource(R.string.speech_test_recognition))
        GattaPreferenceGroup {
            GattaPreference(
                title = stringResource(
                    if (state.active) R.string.speech_test_finish else R.string.speech_test_recognition,
                ),
                summary = summary,
                summaryColor = BasicComponentDefaults.summaryColor(
                    color = if (state.error != null) StatusError else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                ),
                enabled = !store.saving,
                onClick = { if (state.active) store.recognition.finish() else request() },
                endActions = {
                    if (state.active) {
                        GattaTextButton(
                            text = stringResource(R.string.action_cancel),
                            onClick = { store.recognition.cancel() },
                            minWidth = 0.dp,
                            minHeight = 34.dp,
                            cornerRadius = 17.dp,
                            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        )
                    } else if (state.downloadAvailable) {
                        GattaTextButton(
                            text = stringResource(R.string.voice_download_model),
                            onClick = { store.recognition.downloadModel() },
                            minWidth = 0.dp,
                            minHeight = 34.dp,
                            cornerRadius = 17.dp,
                            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        )
                    }
                },
            )
        }
        if (state.systemIssue?.errorCode == android.speech.SpeechRecognizer.ERROR_NETWORK ||
            state.systemIssue?.errorCode == android.speech.SpeechRecognizer.ERROR_NETWORK_TIMEOUT
        ) {
            if (store.settings.asr == AsrProvider.SYSTEM) {
                GattaTextButton(
                    text = stringResource(R.string.speech_switch_on_device),
                    onClick = { store.edit(store.settings.copy(asr = AsrProvider.SYSTEM_ON_DEVICE)) },
                )
            }
        }
        if (store.settings.asr == AsrProvider.LOCAL_SENSEVOICE && state.active && state.phase == io.gatta.core.agent.voice.GattaSpeechPhase.STARTING) {
            LocalAsrDownloadProgressView(state.progress, state.progressFraction, state.progressReceived, state.progressTotal)
        }
        SpeechNote(stringResource(R.string.speech_test_note))
    }
}

@Composable
private fun LocalAsrDownloadProgressView(label: String, fraction: Float?, received: Long, total: Long) {
    val context = LocalContext.current
    val amount = if (total > 0L) {
        "${formatAsrBytes(received)} / ${formatAsrBytes(total)}"
    } else stringResource(R.string.speech_model_progress_indeterminate)
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp)) {
        val percent = fraction?.let { (it * 100f).toInt().coerceIn(0, 100) }
        GattaPreference(
            title = label.ifBlank { stringResource(R.string.speech_model_progress_indeterminate) },
            summary = if (percent == null) amount else context.getString(R.string.speech_model_progress_percent, percent, formatAsrBytes(received), formatAsrBytes(total)),
            enabled = false,
        )
        val palette = LocalInstrumentPalette.current
        Box(
            modifier = Modifier.fillMaxWidth().height(8.dp).background(palette.accentSoft, RoundedCornerShape(4.dp)),
        ) {
            if (fraction != null) {
                Box(modifier = Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(8.dp).background(palette.accent, RoundedCornerShape(4.dp)))
            } else {
                top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

private fun formatAsrBytes(value: Long): String = when {
    value >= 1024L * 1024L -> "%.1f MiB".format(value / (1024f * 1024f))
    value >= 1024L -> "%.0f KiB".format(value / 1024f)
    else -> "$value B"
}

