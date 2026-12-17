package io.gatta.core.agent.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal data class LocalAsrEvent(
    val kind: Int,
    val text: String = "",
    val final: Boolean = false,
    val confidence: Float? = null,
    val fraction: Float? = null,
    val received: Long = 0L,
    val total: Long = 0L,
)

/** Main/voice process adapter. Audio crosses process boundaries only as short-lived private cache files. */
internal class LocalAsrWorkerClient(private val context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val events = Channel<LocalAsrEvent>(Channel.UNLIMITED)
    private val connected = CompletableDeferred<Unit>()
    private val closed = AtomicBoolean(false)
    private var remote: Messenger? = null
    private var bound = false
    private var finished = false
    private val callback = Messenger(Handler(Looper.getMainLooper()) { message ->
        val data = message.data ?: Bundle.EMPTY
        val text = data.getString(LocalAsrProtocol.KEY_TEXT).orEmpty()
        val confidenceValue = data.getFloat(LocalAsrProtocol.KEY_CONFIDENCE, Float.NaN)
        val progressValue = data.getFloat(LocalAsrProtocol.KEY_PROGRESS, -1f)
        val event = LocalAsrEvent(
            message.what,
            text,
            data.getBoolean(LocalAsrProtocol.KEY_FINAL),
            confidenceValue.takeIf(Float::isFinite),
            progressValue.takeIf { it >= 0f },
            data.getLong(LocalAsrProtocol.KEY_RECEIVED),
            data.getLong(LocalAsrProtocol.KEY_TOTAL),
        )
events.trySend(event)
        true
    })
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: android.os.IBinder?) {
            remote = service?.let(::Messenger)
            if (remote != null && !connected.isCompleted) connected.complete(Unit)
            if (remote == null) connected.completeExceptionally(IllegalStateException("ASR_WORKER_BIND_FAILED"))
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            remote = null
            if (!connected.isCompleted) connected.completeExceptionally(IllegalStateException("ASR_WORKER_DIED"))
            events.trySend(LocalAsrEvent(LocalAsrProtocol.ERROR, "ASR_WORKER_DIED"))
        }
        override fun onBindingDied(name: ComponentName?) {
            remote = null
            if (!connected.isCompleted) connected.completeExceptionally(IllegalStateException("ASR_WORKER_BINDING_DIED"))
            events.trySend(LocalAsrEvent(LocalAsrProtocol.ERROR, "ASR_WORKER_BINDING_DIED"))
        }
        override fun onNullBinding(name: ComponentName?) {
            if (!connected.isCompleted) connected.completeExceptionally(IllegalStateException("ASR_WORKER_NULL_BINDING"))
        }
    }

    suspend fun warmup(onProgress: (LocalAsrEvent) -> Unit = {}) {
        val intent = Intent(app, LocalAsrWorkerService::class.java)
        app.startService(intent)
        bound = app.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        check(bound) { "ASR_WORKER_BIND_FAILED" }
        withTimeout(10_000) { connected.await() }
        send(LocalAsrProtocol.WARMUP)
        withTimeout(5 * 60_000L) {
            while (true) {
                val event = events.receive()
                if (event.kind == LocalAsrProtocol.READY) return@withTimeout
                if (event.kind == LocalAsrProtocol.PROGRESS || event.kind == LocalAsrProtocol.STATUS) onProgress(event)
                if (event.kind == LocalAsrProtocol.ERROR) throw SpeechFailure(SpeechErrorCode.SERVER, "本机离线语音模型准备失败（${event.text.ifBlank { "ASR_WORKER_WARMUP_FAILED" }}）")
            }
        }
    }

    suspend fun feed(pcm16: ByteArray) {
        check(pcm16.isNotEmpty() && pcm16.size <= 64_000 && pcm16.size % 2 == 0) { "ASR_FEED_INVALID" }
        val directory = File(app.cacheDir, "local-asr/audio").apply { mkdirs() }
        val id = UUID.randomUUID().toString()
        val part = File(directory, "$id.part")
        val file = File(directory, "$id.pcm")
        FileOutputStream(part).use { output -> output.write(pcm16); output.fd.sync() }
        check(part.renameTo(file)) { "ASR_FEED_COMMIT_FAILED" }
        try {
            val message = Message.obtain(null, LocalAsrProtocol.FEED).apply {
                data = Bundle().apply { putString(LocalAsrProtocol.KEY_PATH, file.absolutePath) }
            }
            remote?.send(message) ?: error("ASR_WORKER_DISCONNECTED")
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    suspend fun finish(): String {
        send(LocalAsrProtocol.FINISH)
        val parts = StringBuilder()
        withTimeout(90_000L) {
            while (true) {
                val event = events.receive()
                when (event.kind) {
                    LocalAsrProtocol.RESULT -> if (event.final) { finished = true; return@withTimeout event.text } else parts.append(event.text)
                    LocalAsrProtocol.LOW_CONFIDENCE -> throw SpeechFailure(SpeechErrorCode.NO_SPEECH, "本机离线识别未能可靠识别这段语音，请再说一次")
                    LocalAsrProtocol.ERROR -> throw SpeechFailure(SpeechErrorCode.SERVER, "本机离线识别进程异常（${event.text.ifBlank { "ASR_WORKER_FAILED" }}）")
                }
            }
        }
        return parts.toString()
    }

    private fun send(command: Int) {
        val message = Message.obtain(null, command).apply { replyTo = this@LocalAsrWorkerClient.callback }
        remote?.send(message) ?: error("ASR_WORKER_DISCONNECTED")
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        if (!finished) runCatching { send(LocalAsrProtocol.CANCEL) }
        if (bound) runCatching { app.unbindService(connection) }
        bound = false
        events.close()
    }
}
