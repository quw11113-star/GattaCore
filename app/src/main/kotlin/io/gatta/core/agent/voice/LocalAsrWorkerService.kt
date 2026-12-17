package io.gatta.core.agent.voice

import android.app.Service
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import android.os.Build
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/** Model inference is isolated from the Agent process. The IPC payload only carries bounded file paths. */
class LocalAsrWorkerService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var worker: Handler
    private lateinit var messenger: Messenger
    private var recognizer: OfflineRecognizer? = null
    private var vad: Vad? = null
    private var assetId: String? = null
    private var carry = FloatArray(0)
    private val utterances = mutableListOf<String>()
    private var reply: Messenger? = null
    private var idleStop: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("Gatta-ASR-Worker", Process.THREAD_PRIORITY_BACKGROUND).also { it.start() }
        worker = Handler(thread.looper) { message -> handle(message); true }
        messenger = Messenger(worker)
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    private fun handle(message: Message) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        reply = message.replyTo ?: reply
        touchIdleTimer()
        try {
            when (message.what) {
                LocalAsrProtocol.WARMUP -> {
                    startDownloadForeground()
                    warmup()
                    stopDownloadForeground()
                }
                LocalAsrProtocol.FEED -> feed(message.data.getString(LocalAsrProtocol.KEY_PATH).orEmpty())
                LocalAsrProtocol.FINISH -> finishUtterance()
                LocalAsrProtocol.CANCEL -> resetSession()
                LocalAsrProtocol.IDLE_RELEASE -> releaseAndStop()
                else -> respond(LocalAsrProtocol.ERROR, "UNKNOWN_COMMAND")
            }
        } catch (error: Throwable) {
            val detail = error.message?.takeIf { it.matches(Regex("[A-Z0-9_:-]{1,100}")) }
                ?: "${error.javaClass.simpleName.ifBlank { "UNKNOWN" }}"
            android.util.Log.e("GattaLocalASR", "operation failed: $detail", error)
            respond(LocalAsrProtocol.ERROR, detail)
            if (message.what == LocalAsrProtocol.WARMUP) {
                releaseModels()
                stopDownloadForeground()
            }
        }
    }

    private fun warmup() {
        if (recognizer != null && vad != null) { respond(LocalAsrProtocol.READY); return }
        val assets = LocalAsrAssetStore.ensure(applicationContext) { progress ->
            respond(LocalAsrProtocol.PROGRESS, progress.phase, fraction = progress.fraction, received = progress.received, total = progress.total)
            updateDownloadNotification(progress.phase, progress.fraction, progress.received, progress.total)
        }
        respond(LocalAsrProtocol.STATUS, "loading_model")
        val senseVoiceConfig = OfflineSenseVoiceModelConfig().apply {
            model = assets.model.absolutePath
            language = "auto"
            useInverseTextNormalization = true
        }
        val offlineModel = OfflineModelConfig().apply {
            senseVoice = senseVoiceConfig
            tokens = assets.tokens.absolutePath
            numThreads = 2
            provider = "cpu"
            debug = false
        }
        val recognizerConfig = OfflineRecognizerConfig().apply {
            modelConfig = offlineModel
            decodingMethod = "greedy_search"
        }
        val silero = SileroVadModelConfig().apply {
            model = assets.vad.absolutePath
            threshold = 0.5f
            minSilenceDuration = 0.35f
            minSpeechDuration = 0.25f
            windowSize = WINDOW_SAMPLES
            maxSpeechDuration = MAX_SEGMENT_SECONDS.toFloat()
        }
        val vadConfig = VadModelConfig().apply {
            sileroVadModelConfig = silero
            sampleRate = SAMPLE_RATE
            numThreads = 1
            provider = "cpu"
            debug = false
        }
        val newRecognizer = OfflineRecognizer(null, recognizerConfig)
        try {
            val newVad = Vad(null, vadConfig)
            recognizer = newRecognizer
            vad = newVad
            assetId = SenseVoiceSmallInt8Provider.spec.id
            carry = FloatArray(0)
            respond(LocalAsrProtocol.READY, assetId.orEmpty())
        } catch (error: Throwable) {
            newRecognizer.release()
            throw error
        }
    }

    private fun feed(rawPath: String) {
        check(recognizer != null && vad != null) { "WORKER_NOT_READY" }
        val root = File(cacheDir, "local-asr/audio").canonicalFile
        val file = File(rawPath).canonicalFile
        require(file.path.startsWith(root.path + File.separator) && file.isFile && file.length() in 2..128_000) { "FEED_FILE_REJECTED" }
        val bytes = file.readBytes()
        file.delete()
        require(bytes.size % 2 == 0) { "PCM_SIZE_INVALID" }
        val input = FloatArray(bytes.size / 2) { index ->
            val sample = ((bytes[index * 2].toInt() and 0xff) or (bytes[index * 2 + 1].toInt() shl 8)).toShort()
            sample / 32768.0f
        }
        val all = FloatArray(carry.size + input.size)
        carry.copyInto(all)
        input.copyInto(all, carry.size)
        val complete = all.size / WINDOW_SAMPLES * WINDOW_SAMPLES
        val engine = checkNotNull(vad)
        var offset = 0
        while (offset < complete) {
            engine.acceptWaveform(all.copyOfRange(offset, offset + WINDOW_SAMPLES))
            offset += WINDOW_SAMPLES
            drainSegments()
        }
        carry = all.copyOfRange(complete, all.size)
    }

    private fun finishUtterance() {
        val engine = checkNotNull(vad) { "WORKER_NOT_READY" }
        if (carry.isNotEmpty()) {
            val padded = FloatArray(WINDOW_SAMPLES)
            carry.copyInto(padded)
            engine.acceptWaveform(padded)
            carry = FloatArray(0)
        }
        engine.flush()
        drainSegments()
        val finalText = utterances.joinToString("").trim()
        if (finalText.isBlank()) respond(LocalAsrProtocol.LOW_CONFIDENCE, "EMPTY_RESULT")
        else respond(LocalAsrProtocol.RESULT, finalText, final = true)
        utterances.clear()
        engine.reset()
    }

    private fun drainSegments() {
        val engine = checkNotNull(vad)
        val decoder = checkNotNull(recognizer)
        while (!engine.empty()) {
            val segment = engine.front()
            val stream = decoder.createStream()
            try {
                stream.acceptWaveform(segment.samples, SAMPLE_RATE)
                decoder.decode(stream)
                val result = decoder.getResult(stream)
                val text = result.text.trim()
                if (text.isNotEmpty()) {
                    utterances += text
                    respond(LocalAsrProtocol.RESULT, text, final = false)
                }
            } finally {
                stream.release()
                engine.pop()
            }
        }
    }

    private fun resetSession() {
        utterances.clear()
        carry = FloatArray(0)
        vad?.reset()
        respond(LocalAsrProtocol.CANCELLED)
    }

    private fun touchIdleTimer() {
        idleStop?.let(worker::removeCallbacks)
        val task = Runnable { releaseAndStop() }
        idleStop = task
        worker.postDelayed(task, TimeUnit.SECONDS.toMillis(IDLE_TIMEOUT_SECONDS))
    }

    private fun startDownloadForeground() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(DOWNLOAD_CHANNEL, "离线语音模型下载", NotificationManager.IMPORTANCE_LOW))
        }
        foregroundDownload = true
        val notification = Notification.Builder(this, DOWNLOAD_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("准备离线语音识别模型")
            .setContentText("下载将在后台继续")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(DOWNLOAD_NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(DOWNLOAD_NOTIFICATION_ID, notification)
        }
    }

    private fun updateDownloadNotification(phase: String, fraction: Float?, received: Long, total: Long) {
        if (!foregroundDownload) return
        val percent = fraction?.let { (it * 100).toInt().coerceIn(0, 100) } ?: 0
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder = Notification.Builder(this, DOWNLOAD_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (phase == "vad") "下载语音断句模型" else if (phase == "extracting") "解压离线语音模型" else "下载离线语音识别模型")
            .setContentText(if (total > 0) "$percent% · ${received / (1024 * 1024)} / ${total / (1024 * 1024)} MiB" else "正在准备模型")
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        if (fraction != null) builder.setProgress(100, percent, false) else builder.setProgress(0, 0, true)
        manager.notify(DOWNLOAD_NOTIFICATION_ID, builder.build())
    }

    private var foregroundDownload = false

    private fun stopDownloadForeground() {
        if (!foregroundDownload) return
        foregroundDownload = false
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun releaseModels() {
        try { vad?.release() } catch (_: Throwable) { }
        try { recognizer?.release() } catch (_: Throwable) { }
        vad = null
        recognizer = null
        assetId = null
        carry = FloatArray(0)
        utterances.clear()
    }

    private fun releaseAndStop() {
        releaseModels()
        stopSelf()
    }

    private fun respond(
        what: Int,
        text: String = "",
        final: Boolean = false,
        fraction: Float? = null,
        received: Long = 0L,
        total: Long = 0L,
    ) {
        val target = reply ?: return
        try {
            val response = Message.obtain(null, what).apply {
                data = android.os.Bundle().apply {
                    putString(LocalAsrProtocol.KEY_TEXT, text)
                    putBoolean(LocalAsrProtocol.KEY_FINAL, final)
                    // sherpa-onnx SenseVoice offline result has no calibrated confidence score.
                    putFloat(LocalAsrProtocol.KEY_CONFIDENCE, Float.NaN)
                    putFloat(LocalAsrProtocol.KEY_PROGRESS, fraction ?: -1f)
                    putLong(LocalAsrProtocol.KEY_RECEIVED, received)
                    putLong(LocalAsrProtocol.KEY_TOTAL, total)
                }
            }
            target.send(response)
        } catch (_: RemoteException) { }
    }

    override fun onDestroy() {
        idleStop?.let(worker::removeCallbacks)
        releaseModels()
        thread.quitSafely()
        super.onDestroy()
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val WINDOW_SAMPLES = 512
        const val MAX_SEGMENT_SECONDS = 12
        const val IDLE_TIMEOUT_SECONDS = 90L
        const val DOWNLOAD_NOTIFICATION_ID = 7314
        const val DOWNLOAD_CHANNEL = "local_asr_download"
    }
}

internal object LocalAsrProtocol {
    const val WARMUP = 1
    const val FEED = 2
    const val CANCEL = 3
    const val IDLE_RELEASE = 4
    const val FINISH = 5
    const val READY = 101
    const val RESULT = 102
    const val LOW_CONFIDENCE = 103
    const val PROGRESS = 106
    const val STATUS = 107
    const val ERROR = 104
    const val CANCELLED = 105
    const val KEY_PATH = "path"
    const val KEY_TEXT = "text"
    const val KEY_FINAL = "final"
    const val KEY_CONFIDENCE = "confidence"
    const val KEY_PROGRESS = "progress"
    const val KEY_RECEIVED = "received"
    const val KEY_TOTAL = "total"
}
