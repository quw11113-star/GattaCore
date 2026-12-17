package io.gatta.core.agent.voice

import android.content.Context
import io.gatta.core.R
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.data.model.AsrProvider
import io.gatta.core.data.model.SpeechCredentials
import io.gatta.core.data.model.SpeechSettings
import io.gatta.core.data.repository.SpeechSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

internal data class SpeechInputState(
    val phase: GattaSpeechPhase = GattaSpeechPhase.IDLE,
    val preview: String = "",
    val level: Float = 0f,
    val progress: String = "",
    val progressFraction: Float? = null,
    val progressReceived: Long = 0L,
    val progressTotal: Long = 0L,
    val error: String? = null,
    val systemIssue: GattaSpeechIssue? = null,
    val configureAvailable: Boolean = false,
    val downloadAvailable: Boolean = false,
) {
    val active: Boolean get() = phase != GattaSpeechPhase.IDLE
}

internal class SpeechInputController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val automaticEndpoint: Boolean = false,
    private val beforeCapture: () -> Unit = {},
    private val afterCapture: () -> Unit = {},
    private val refiner: SpeechTranscriptRefiner = SpeechTranscriptRefiner(),
    private val onResult: (String) -> Unit,
) {
    private val mutableState = MutableStateFlow(SpeechInputState())
    val state = mutableState.asStateFlow()
    private var generation = 0L
    private var finishRequested = false
    private var pendingSystemResult: String? = null
    private var job: Job? = null
    private var delivery: Job? = null
    private var recorder: SpeechRecorder? = null
    private var system: GattaSpeechInput? = null
    private var lease: SpeechAudioLease? = null
    private var capturing = false
    private var autoSubmit = false
    private var refineTranscript = false

    /**
     * [holdToTalk] 表示用户按住说话：松手才结束，期间的停顿不会自动发送。
     * 停顿自动发送只对构造时声明 [automaticEndpoint] 的入口生效，聊天听写始终等待用户确认。
     */
    fun start(settings: SpeechSettings? = null, credentials: SpeechCredentials? = null, holdToTalk: Boolean = false) {
        cancel()
        val session = generation
        mutableState.value = SpeechInputState(phase = GattaSpeechPhase.STARTING, progress = "正在连接")
        job = scope.launch(Dispatchers.Main.immediate) {
            try {
                val config = settings ?: SpeechSettingsRepository.settings()
                if (!config.recognitionEnabled) return@launch
                lease = SpeechAudioLease(context) { cancel() }.also { it.acquire(playback = false) }
                val secrets = credentials ?: if (SpeechSettingsRepository.asrRequiresCredentials(config.asr)) {
                    SpeechSettingsRepository.credentials(context)
                } else {
                    SpeechCredentials()
                }
                validateSpeechSettings(config, secrets, synthesis = false)
                val endpointSilenceMs = if (automaticEndpoint && !holdToTalk) config.autoSendSilenceMs else 0
                autoSubmit = endpointSilenceMs > 0
                refineTranscript = config.refineTranscript
                if (config.asr == AsrProvider.SYSTEM || config.asr == AsrProvider.SYSTEM_ON_DEVICE) {
                    startSystem(session, endpointSilenceMs, onDeviceOnly = config.asr == AsrProvider.SYSTEM_ON_DEVICE)
                    awaitCancellation()
                } else if (config.asr == AsrProvider.LOCAL_SENSEVOICE) {
                    val text = recognizeLocalSenseVoice(session, endpointSilenceMs, updateState = { transform ->
                        if (generation == session) mutableState.value = transform(mutableState.value)
                    })
                    if (text.isBlank()) throw SpeechFailure(SpeechErrorCode.NO_SPEECH, "没有识别到语音，请重试")
                    val final = refined(session, text)
                    if (generation == session) {
                        cancel()
                        onResult(final)
                    }
                } else {
                    val audio = SpeechRecorder()
                    recorder = audio
                    fun update(transform: (SpeechInputState) -> SpeechInputState) {
                        scope.launch(Dispatchers.Main.immediate) {
                            if (generation == session) mutableState.value = transform(mutableState.value)
                        }
                    }
                    val text = coroutineScope {
                        var recording: Job? = null
                        val begin = {
                            if (recording == null) {
                                beforeCapture()
                                capturing = true
                                recording = launch {
                                    try {
                                        audio.record(
                                            onReady = { update { it.copy(phase = GattaSpeechPhase.LISTENING, progress = "正在聆听，点击完成结束") } },
                                            onLevel = { level -> update { it.copy(level = level) } },
                                        )
                                    } finally {
                                        if (generation == session) releaseCapture()
                                    }
                                    update { it.copy(phase = GattaSpeechPhase.RECOGNIZING, level = 0f, progress = "正在识别") }
                                }
                            }
                            Unit
                        }
                        try {
                            if (config.asr == AsrProvider.QWEN_REALTIME || config.asr == AsrProvider.DOUBAO) {
                                recognizeSpeechStream(config, secrets, audio.frames, begin,
                                    onPreview = { preview -> update { it.copy(preview = preview) } },
                                    onEndpoint = { audio.finish() }, endpointSilenceMs = endpointSilenceMs)
                            } else {
                                begin()
                                val wav = withTimeout(65_000) { collectSpeechAudio(audio.frames) }
                                recognizeSpeechFile(context, config, secrets, wav) { progress ->
                                    update { it.copy(phase = GattaSpeechPhase.RECOGNIZING, progress = progress) }
                                }
                            }
                        } finally {
                            audio.cancel()
                            recording?.cancel()
                        }
                    }
                    if (text.isBlank()) throw SpeechFailure(SpeechErrorCode.NO_SPEECH, "没有识别到语音，请重试")
                    val final = refined(session, text)
                    if (generation == session) {
                        cancel()
                        onResult(final)
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException && error !is kotlinx.coroutines.TimeoutCancellationException) throw error
                if (generation == session) {
                    val failure = error.speechFailure()
                    AndroidAgentLogger.warn("Gatta speech recognition failed: code=${failure.code} type=${error.javaClass.simpleName}")
                    cancel()
                    mutableState.value = SpeechInputState(
                        error = failure.userMessage,
                        configureAvailable = failure.code == SpeechErrorCode.CONFIGURATION ||
                            failure.code == SpeechErrorCode.CREDENTIALS,
                    )
                }
            } finally {
                if (generation == session) cancel()
            }
        }
    }

    private suspend fun recognizeLocalSenseVoice(
        session: Long,
        endpointSilenceMs: Int,
        updateState: (((SpeechInputState) -> SpeechInputState) -> Unit),
    ): String = coroutineScope {
        val audio = SpeechRecorder()
        recorder = audio
        val client = LocalAsrWorkerClient(context)
        try {
            updateState { it.copy(phase = GattaSpeechPhase.STARTING, progress = "准备本机离线识别模型") }
            client.warmup { event ->
                if (generation != session) return@warmup
                updateState {
                    it.copy(
                        phase = GattaSpeechPhase.STARTING,
                        progress = when (event.text) {
                            "sensevoice" -> "正在下载 SenseVoice 模型"
                            "vad" -> "正在下载 Silero VAD"
                            "extracting" -> "正在校验并解压模型文件"
                            "loading_model" -> "正在加载离线模型"
                            else -> it.progress
                        },
                        progressFraction = event.fraction,
                        progressReceived = event.received,
                        progressTotal = event.total,
                    )
                }
            }
            if (generation != session) throw CancellationException("ASR_SESSION_CANCELLED")
            beforeCapture()
            capturing = true
            var sawVoice = false
            var lastVoiceAt = 0L
            val recording = launch(Dispatchers.IO) {
                try {
                    audio.record(
                        onReady = { updateState { it.copy(phase = GattaSpeechPhase.LISTENING, progress = "本机离线识别中", progressFraction = null) } },
                        onLevel = { level ->
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (level >= VOICE_LEVEL_THRESHOLD) {
                                sawVoice = true
                                lastVoiceAt = now
                            }
                            updateState { it.copy(level = level) }
                            if (sawVoice && endpointSilenceMs > 0 && now - lastVoiceAt >= endpointSilenceMs) {
                                updateState { it.copy(phase = GattaSpeechPhase.RECOGNIZING, progress = "停顿完成，正在离线识别", level = 0f) }
                                audio.finish()
                            }
                        },
                    )
                } finally {
                    if (generation == session) releaseCapture()
                }
            }
            for (frame in audio.frames) {
                if (generation != session) throw CancellationException("ASR_SESSION_CANCELLED")
                client.feed(frame)
            }
            recording.join()
            updateState { it.copy(phase = GattaSpeechPhase.RECOGNIZING, progress = "正在离线识别", level = 0f) }
            client.finish()
        } finally {
            audio.cancel()
            client.close()
            if (recorder === audio) recorder = null
        }
    }

    private companion object {
        const val VOICE_LEVEL_THRESHOLD = 0.035f
    }

    /** 系统识别结果从回调到达，纠错需要挂起，因此在会话自身的协程外单独交付。 */
    private fun deliver(session: Long, text: String) {
        if (!refineTranscript) { cancel(); onResult(text); return }
        pendingSystemResult = null
        finishRequested = true
        lease?.close(); lease = null
        delivery = scope.launch(Dispatchers.Main.immediate) {
            val final = refined(session, text)
            if (generation == session) { cancel(); onResult(final) }
        }
    }

    /** 纠错失败不影响交付；只有纠错仍属于当前会话时才展示进度。 */
    private suspend fun refined(session: Long, text: String): String {
        if (!refineTranscript || generation != session) return text
        mutableState.value = mutableState.value.copy(
            phase = GattaSpeechPhase.RECOGNIZING, preview = text, progress = "正在校对", level = 0f,
        )
        return try {
            refiner.refine(text)
        } catch (error: Exception) {
            if (error is CancellationException && error !is kotlinx.coroutines.TimeoutCancellationException) throw error
            val failure = error.speechFailure()
            AndroidAgentLogger.warn("Gatta speech refine skipped: code=${failure.code} type=${error.javaClass.simpleName}")
            text
        }
    }

    private fun startSystem(session: Long, endpointSilenceMs: Int, onDeviceOnly: Boolean) {
        fun update(transform: (SpeechInputState) -> SpeechInputState) {
            if (generation == session) mutableState.value = transform(mutableState.value)
        }
        system = GattaSpeechInput(context,
            onListening = { update { it.copy(phase = GattaSpeechPhase.LISTENING, progress = "正在聆听") } },
            onRecognizing = { update { it.copy(phase = GattaSpeechPhase.RECOGNIZING, progress = "正在识别") } },
            onLevel = { level -> update { it.copy(level = level) } },
            onPartial = { text -> update { it.copy(preview = text) } },
            onResult = { text ->
                if (generation == session) {
                    if (autoSubmit || finishRequested) deliver(session, text)
                    else {
                        pendingSystemResult = text
                        lease?.close(); lease = null
                        update { it.copy(phase = GattaSpeechPhase.LISTENING, preview = text, progress = "识别完成，点击完成插入", level = 0f) }
                    }
                }
            },
            onError = { issue ->
                if (generation == session) { lease?.close(); lease = null }
                update { SpeechInputState(error = context.getString(speechIssueMessage(issue)), systemIssue = issue,
                    downloadAvailable = issue.kind == GattaSpeechIssueKind.DOWNLOAD_AVAILABLE) }
            },
            onDownloadStatus = { status -> update {
                SpeechInputState(progress = context.getString(when (status) {
                    GattaSpeechDownloadStatus.DOWNLOADING -> R.string.voice_model_downloading
                    GattaSpeechDownloadStatus.SCHEDULED -> R.string.voice_model_scheduled
                    GattaSpeechDownloadStatus.READY -> R.string.voice_model_ready
                    GattaSpeechDownloadStatus.FAILED -> R.string.voice_model_download_failed
                }), downloadAvailable = status == GattaSpeechDownloadStatus.FAILED)
            } },
            completeSilenceMs = endpointSilenceMs.takeIf { it > 0 },
            onDeviceOnly = onDeviceOnly,
        ).also { it.start() }
    }

    fun finish() {
        if (!mutableState.value.active) return
        pendingSystemResult?.let { text -> deliver(generation, text); return }
        if (finishRequested) return
        finishRequested = true
        if (mutableState.value.phase == GattaSpeechPhase.STARTING) { cancel(); return }
        recorder?.finish()
        system?.finish()
        mutableState.value = mutableState.value.copy(phase = GattaSpeechPhase.RECOGNIZING, progress = "正在识别", level = 0f)
    }

    fun downloadModel() { system?.downloadModel() }

    fun cancel() {
        generation++
        finishRequested = false
        autoSubmit = false
        refineTranscript = false
        pendingSystemResult = null
        recorder?.cancel(); recorder = null
        releaseCapture()
        system?.cancel(); system = null
        job?.cancel(); job = null
        delivery?.cancel(); delivery = null
        lease?.close(); lease = null
        mutableState.value = SpeechInputState()
    }

    private fun releaseCapture() {
        if (capturing) afterCapture()
        capturing = false
    }
}
