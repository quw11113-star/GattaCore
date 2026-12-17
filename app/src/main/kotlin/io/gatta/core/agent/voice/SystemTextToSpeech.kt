package io.gatta.core.agent.voice

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Uses Android's selected TTS engine; Samsung SMT is used when selected by One UI. */
internal suspend fun playSystemSpeech(context: Context, chunks: List<String>, volume: Int, onStarted: () -> Unit) = withTimeout(180_000L) {
    var created: TextToSpeech? = null
    val engine = suspendCancellableCoroutine<TextToSpeech> { continuation ->
        try {
            created = TextToSpeech(context.applicationContext) { status ->
                if (!continuation.isActive) return@TextToSpeech
                if (status == TextToSpeech.SUCCESS) continuation.resume(created!!)
                else continuation.resumeWithException(SpeechFailure(SpeechErrorCode.SERVER, "Android 系统语音引擎初始化失败"))
            }
            continuation.invokeOnCancellation { created?.shutdown() }
        } catch (_: Exception) {
            continuation.resumeWithException(SpeechFailure(SpeechErrorCode.SERVER, "Android 系统语音引擎不可用"))
        }
    }
    try {
        val language = engine.setLanguage(Locale.getDefault())
        if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) {
            throw SpeechFailure(SpeechErrorCode.CONFIGURATION, "系统语音引擎不支持当前语言，请在系统 TTS 设置中安装语音数据")
        }
        var started = false
        var current: CompletableDeferred<Unit>? = null
        val lock = Any()
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { if (!started) { started = true; onStarted() } }
            override fun onDone(utteranceId: String?) { synchronized(lock) { current?.complete(Unit) } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { synchronized(lock) { current?.completeExceptionally(SpeechFailure(SpeechErrorCode.SERVER, "系统语音合成失败")) } }
            override fun onError(utteranceId: String?, errorCode: Int) = onError(utteranceId)
        })
        chunks.forEachIndexed { index, text ->
            val done = CompletableDeferred<Unit>()
            synchronized(lock) { current = done }
            val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0, 100) / 100f) }
            val result = engine.speak(text, if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, params, "gatta-system-tts-$index")
            if (result == TextToSpeech.ERROR) throw SpeechFailure(SpeechErrorCode.SERVER, "系统语音引擎拒绝播报")
            done.await()
        }
    } finally { engine.stop(); engine.shutdown() }
}