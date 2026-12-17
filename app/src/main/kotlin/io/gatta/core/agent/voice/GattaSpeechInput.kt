package io.gatta.core.agent.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.ModelDownloadListener
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import io.gatta.core.core.AndroidAgentLogger
import java.util.Locale

internal enum class GattaSpeechIssueKind { RECOGNITION, NO_SERVICE, SERVICE_TIMEOUT, DOWNLOAD_AVAILABLE, DOWNLOAD_PENDING }

internal data class GattaSpeechIssue(
    val errorCode: Int,
    val kind: GattaSpeechIssueKind = GattaSpeechIssueKind.RECOGNITION,
)

internal enum class GattaSpeechDownloadStatus { DOWNLOADING, SCHEDULED, READY, FAILED }

internal enum class GattaSpeechSupportDecision { START, DOWNLOAD, PENDING }

internal fun speechSupportDecision(support: RecognitionSupport, languageTag: String): GattaSpeechSupportDecision {
    val requested = Locale.forLanguageTag(languageTag)
    fun List<String>.containsLanguage() = any { offered ->
        val available = Locale.forLanguageTag(offered)
        available.language.equals(requested.language, ignoreCase = true) &&
            (available.country.isEmpty() || requested.country.isEmpty() ||
                available.country.equals(requested.country, ignoreCase = true)) &&
            (available.script.isEmpty() || requested.script.isEmpty() ||
                available.script.equals(requested.script, ignoreCase = true))
    }
    if (support.installedOnDeviceLanguages.containsLanguage() || support.onlineLanguages.containsLanguage()) {
        return GattaSpeechSupportDecision.START
    }
    if (support.pendingOnDeviceLanguages.containsLanguage()) return GattaSpeechSupportDecision.PENDING
    if (support.supportedOnDeviceLanguages.containsLanguage()) return GattaSpeechSupportDecision.DOWNLOAD
    // 服务给出的语言列表可能不完整；最终能否识别仍由 startListening 的回调决定。
    return GattaSpeechSupportDecision.START
}

/** 单次识别由浮窗持有；关闭、切换输入方式和重新唤醒都会使旧回调失效。 */
internal class GattaSpeechInput(
    private val context: Context,
    private val onListening: () -> Unit,
    private val onRecognizing: () -> Unit,
    private val onLevel: (Float) -> Unit,
    private val onPartial: (String) -> Unit,
    private val onResult: (String) -> Unit,
    private val onError: (GattaSpeechIssue) -> Unit,
    private val onDownloadStatus: (GattaSpeechDownloadStatus) -> Unit,
    /** 期望的说完判定静音时长；系统服务可以忽略该提示，结果仍以服务回调为准。 */
    private val completeSilenceMs: Int? = null,
    private val onDeviceOnly: Boolean = false,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var downloadRecognizer: SpeechRecognizer? = null
    private var downloadSource: SystemSpeechRecognizer.Source? = null
    private var generation = 0
    private var preflightTimeout: Runnable? = null
    private var recognitionTimeout: Runnable? = null
    private var listeningStarted = false
    private var startedAt = 0L
    private var startupLatencyMs: Long? = null
    private val languageTag = Locale.getDefault().toLanguageTag()

    fun start() {
        cancel()
        startedAt = SystemClock.elapsedRealtime()
        val session = generation
        val selection = try {
            SystemSpeechRecognizer.select(context, onDeviceOnly = onDeviceOnly)
        } catch (error: RuntimeException) {
            AndroidAgentLogger.warn("Gatta speech service selection failed: type=${error.javaClass.simpleName}")
            onError(GattaSpeechIssue(
                if (error is SecurityException) SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                else SpeechRecognizer.ERROR_CLIENT,
            ))
            return
        }
        if (selection == null) {
            AndroidAgentLogger.warn("Gatta speech unavailable: reason=no_service")
            onError(GattaSpeechIssue(SpeechRecognizer.ERROR_CLIENT, GattaSpeechIssueKind.NO_SERVICE))
            return
        }
        val delegate = selection.recognizer
        val source = selection.source
        val intent = recognitionIntent()
        recognizer = delegate
        AndroidAgentLogger.info("Gatta speech selected: source=${source.label}")

        fun current() = generation == session && recognizer === delegate
        fun fail(issue: GattaSpeechIssue) {
            if (!current()) return
            if (issue.kind == GattaSpeechIssueKind.DOWNLOAD_AVAILABLE) downloadSource = source
            AndroidAgentLogger.warn(
                "Gatta speech failed: source=${source.label} code=${issue.errorCode} kind=${issue.kind} " +
                    "startupMs=${startupLatencyMs ?: SystemClock.elapsedRealtime() - startedAt}",
            )
            releaseRecognition()
            onError(issue)
        }
        fun begin() {
            if (!current() || listeningStarted) return
            preflightTimeout?.let(handler::removeCallbacks)
            preflightTimeout = null
            listeningStarted = true
            recognitionTimeout = Runnable {
                fail(GattaSpeechIssue(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, GattaSpeechIssueKind.SERVICE_TIMEOUT))
            }.also { handler.postDelayed(it, RECOGNITION_TIMEOUT_MS) }
            try {
                delegate.startListening(intent)
            } catch (error: RuntimeException) {
                AndroidAgentLogger.warn("Gatta speech start failed: source=${source.label} type=${error.javaClass.simpleName}")
                fail(GattaSpeechIssue(
                    if (error is SecurityException) SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                    else SpeechRecognizer.ERROR_CLIENT,
                ))
            }
        }

        var listenerSet = false
        try {
            delegate.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (!current()) return
                    startupLatencyMs = SystemClock.elapsedRealtime() - startedAt
                    AndroidAgentLogger.info(
                        "Gatta speech ready: source=${source.label} startupMs=$startupLatencyMs",
                    )
                    onListening()
                }
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) {
                    if (current()) onLevel((rmsdB / 10f).coerceIn(0f, 1f))
                }
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    if (current()) onRecognizing()
                }
                override fun onError(error: Int) = fail(GattaSpeechIssue(error))
                override fun onResults(results: Bundle?) {
                    if (!current()) return
                    val text = results.text()
                    AndroidAgentLogger.info("Gatta speech completed: source=${source.label}")
                    releaseRecognition()
                    if (text.isBlank()) onError(GattaSpeechIssue(SpeechRecognizer.ERROR_NO_MATCH)) else onResult(text)
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    if (current()) partialResults.text().takeIf(String::isNotBlank)?.let(onPartial)
                }
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            listenerSet = true
            preflightTimeout = Runnable {
                if (current() && !listeningStarted) {
                    AndroidAgentLogger.info("Gatta speech support timed out: source=${source.label}")
                    begin()
                }
            }.also { handler.postDelayed(it, SUPPORT_TIMEOUT_MS) }
            delegate.checkRecognitionSupport(intent, context.mainExecutor, object : RecognitionSupportCallback {
                override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                    if (!current() || listeningStarted) return
                    val decision = speechSupportDecision(recognitionSupport, languageTag)
                    AndroidAgentLogger.info("Gatta speech support: source=${source.label} decision=$decision")
                    when (decision) {
                        GattaSpeechSupportDecision.START -> begin()
                        GattaSpeechSupportDecision.DOWNLOAD -> fail(
                            GattaSpeechIssue(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, GattaSpeechIssueKind.DOWNLOAD_AVAILABLE),
                        )
                        GattaSpeechSupportDecision.PENDING -> fail(
                            GattaSpeechIssue(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, GattaSpeechIssueKind.DOWNLOAD_PENDING),
                        )
                    }
                }
                override fun onError(error: Int) {
                    if (!current() || listeningStarted) return
                    AndroidAgentLogger.info("Gatta speech support unavailable: source=${source.label} code=$error")
                    begin()
                }
            })
        } catch (error: RuntimeException) {
            AndroidAgentLogger.warn(
                "Gatta speech setup failed: source=${source.label} phase=${if (listenerSet) "support" else "listener"} " +
                    "type=${error.javaClass.simpleName}",
            )
            if (listenerSet) begin() else fail(GattaSpeechIssue(SpeechRecognizer.ERROR_CLIENT))
        }
    }

    fun downloadModel() {
        val source = downloadSource ?: return
        releaseDownload()
        val delegate = try {
            SystemSpeechRecognizer.create(context, source)
        } catch (error: RuntimeException) {
            AndroidAgentLogger.warn("Gatta speech model request failed: source=${source.label} type=${error.javaClass.simpleName}")
            onDownloadStatus(GattaSpeechDownloadStatus.FAILED)
            return
        }
        downloadRecognizer = delegate
        onDownloadStatus(GattaSpeechDownloadStatus.DOWNLOADING)
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                delegate.triggerModelDownload(recognitionIntent())
                downloadSource = null
                // Android 13 没有下载回调，保留识别器到入口取消，避免服务连接前请求就被销毁。
                onDownloadStatus(GattaSpeechDownloadStatus.SCHEDULED)
                return
            }
            delegate.triggerModelDownload(recognitionIntent(), context.mainExecutor, object : ModelDownloadListener {
                private fun current() = downloadRecognizer === delegate
                override fun onProgress(completedPercent: Int) {
                    if (current()) onDownloadStatus(GattaSpeechDownloadStatus.DOWNLOADING)
                }
                override fun onSuccess() {
                    if (!current()) return
                    AndroidAgentLogger.info("Gatta speech model ready: source=${source.label}")
                    downloadSource = null
                    releaseDownload()
                    onDownloadStatus(GattaSpeechDownloadStatus.READY)
                }
                override fun onScheduled() {
                    if (!current()) return
                    AndroidAgentLogger.info("Gatta speech model scheduled: source=${source.label}")
                    downloadSource = null
                    releaseDownload()
                    onDownloadStatus(GattaSpeechDownloadStatus.SCHEDULED)
                }
                override fun onError(error: Int) {
                    if (!current()) return
                    AndroidAgentLogger.warn("Gatta speech model request failed: source=${source.label} code=$error")
                    releaseDownload()
                    onDownloadStatus(GattaSpeechDownloadStatus.FAILED)
                }
            })
        } catch (error: RuntimeException) {
            AndroidAgentLogger.warn("Gatta speech model request failed: source=${source.label} type=${error.javaClass.simpleName}")
            releaseDownload()
            onDownloadStatus(GattaSpeechDownloadStatus.FAILED)
        }
    }

    fun finish() {
        if (!listeningStarted) {
            cancel()
            onError(GattaSpeechIssue(SpeechRecognizer.ERROR_NO_MATCH))
            return
        }
        try {
            recognizer?.stopListening()
            onRecognizing()
        } catch (error: RuntimeException) {
            AndroidAgentLogger.warn("Gatta speech stop failed: type=${error.javaClass.simpleName}")
            releaseRecognition()
            onError(GattaSpeechIssue(SpeechRecognizer.ERROR_CLIENT))
        }
    }

    fun cancel() {
        releaseRecognition()
        releaseDownload()
        downloadSource = null
    }

    private fun releaseRecognition() {
        generation++
        preflightTimeout?.let(handler::removeCallbacks)
        recognitionTimeout?.let(handler::removeCallbacks)
        preflightTimeout = null
        recognitionTimeout = null
        listeningStarted = false
        startedAt = 0L
        startupLatencyMs = null
        val previous = recognizer
        recognizer = null
        try {
            previous?.destroy()
        } catch (error: RuntimeException) {
            AndroidAgentLogger.warn("Gatta speech release failed: type=${error.javaClass.simpleName}")
        }
    }

    private fun releaseDownload() {
        val previous = downloadRecognizer
        downloadRecognizer = null
        try {
            previous?.destroy()
        } catch (error: RuntimeException) {
            AndroidAgentLogger.warn("Gatta speech model release failed: type=${error.javaClass.simpleName}")
        }
    }

    private fun recognitionIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        .apply {
            completeSilenceMs?.let {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, it.toLong())
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, it.toLong())
            }
        }

    private fun Bundle?.text(): String =
        this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()

    private companion object {
        const val SUPPORT_TIMEOUT_MS = 750L
        const val RECOGNITION_TIMEOUT_MS = 30_000L
    }
}
