package io.gatta.core.ui.voice

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.gatta.core.R
import io.gatta.core.agent.voice.SpeechFailure
import io.gatta.core.agent.voice.SpeechInputController
import io.gatta.core.agent.voice.SpeechPlaybackController
import io.gatta.core.data.model.SpeechCredentialField
import io.gatta.core.data.model.SpeechCredentials
import io.gatta.core.data.model.SpeechSettings
import io.gatta.core.data.repository.SpeechCredentialsUnavailable
import io.gatta.core.data.repository.SpeechSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 单个子页面的语音配置草稿：进入页面时加载，编辑只改内存，点击保存先执行页面自己的
 * 校验再整体落盘。跨页面不共享草稿，未保存的修改离开页面即丢弃。
 */
internal class SpeechSettingsStore(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    var settings by mutableStateOf(SpeechSettings())
        private set
    var credentials by mutableStateOf(SpeechCredentials())
        private set
    var credentialsUnavailable by mutableStateOf(false)
        private set
    private var credentialsEdited = false
    var loaded by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var messageIsError by mutableStateOf(false)
        private set
    val recognition = SpeechInputController(context, scope, onResult = {
        message = context.getString(R.string.speech_test_result, it)
        messageIsError = false
    })
    val playback = SpeechPlaybackController(context, scope)

    init {
        scope.launch {
            try {
                settings = SpeechSettingsRepository.settings()
                try {
                    credentials = SpeechSettingsRepository.credentials(context)
                    credentialsUnavailable = false
                } catch (_: SpeechCredentialsUnavailable) {
                    credentials = SpeechCredentials()
                    credentialsUnavailable = true
                    if (SpeechSettingsRepository.asrRequiresCredentials(settings.asr) ||
                        SpeechSettingsRepository.ttsRequiresCredentials(settings.tts)
                    ) {
                        message = context.getString(R.string.speech_credentials_lost)
                        messageIsError = true
                    }
                }
                loaded = true
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                message = context.getString(R.string.speech_load_failed)
                messageIsError = true
            }
        }
    }

    fun edit(value: SpeechSettings) {
        stop()
        settings = value
        message = null
    }

    fun credential(field: SpeechCredentialField, value: String) {
        stop()
        credentials = credentials.withValue(field, value)
        credentialsEdited = true
        message = null
    }

    fun stop() {
        recognition.cancel()
        playback.stop()
    }

    /** [validate] 由页面按自己的方向提供（识别 / 播报 / 不校验），校验失败即中断保存。 */
    fun save(validate: () -> Unit) {
        if (!loaded || saving) return
        val config = settings
        val secrets = credentials
        // If decryption failed and the user only changes a provider option, keep the
        // unrecoverable ciphertext untouched. Re-encrypt only after an explicit credential edit.
        val shouldRewriteCredentials = !credentialsUnavailable || credentialsEdited
        stop()
        try {
            validate()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            val reason = (error as? SpeechFailure)?.userMessage
                ?: context.getString(R.string.speech_save_retry)
            message = context.getString(R.string.speech_save_failed, reason)
            messageIsError = true
            return
        }
        saving = true
        scope.launch {
            try {
                if (shouldRewriteCredentials) {
                    SpeechSettingsRepository.saveCredentials(context, secrets)
                }
                SpeechSettingsRepository.save(config)
                if (!shouldRewriteCredentials) {
                    message = context.getString(R.string.speech_credentials_lost)
                    messageIsError = true
                } else {
                    credentialsUnavailable = false
                    credentialsEdited = false
                    message = context.getString(
                        if (settings === config && credentials === secrets) {
                            R.string.speech_saved
                        } else {
                            R.string.speech_saved_with_pending
                        },
                    )
                    messageIsError = false
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                val reason = (error as? SpeechFailure)?.userMessage
                    ?: context.getString(R.string.speech_save_retry)
                message = context.getString(R.string.speech_save_failed, reason)
                messageIsError = true
            } finally {
                saving = false
            }
        }
    }
}
