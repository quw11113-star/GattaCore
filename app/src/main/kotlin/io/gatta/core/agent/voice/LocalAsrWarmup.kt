package io.gatta.core.agent.voice

import android.content.Context
import io.gatta.core.data.model.AsrProvider
import io.gatta.core.data.repository.SpeechSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** Preloads only when the owner selected the bundled local engine; no microphone capture occurs here. */
internal object LocalAsrWarmup {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)

    fun onAssistantWake(context: Context) {
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            try {
                if (SpeechSettingsRepository.settings().asr != AsrProvider.LOCAL_SENSEVOICE) return@launch
                val client = LocalAsrWorkerClient(context.applicationContext)
                try { client.warmup() } finally { client.close() }
            } catch (_: Exception) {
                // The normal microphone path will show a user-facing error and can retry preparation.
            } finally {
                running.set(false)
            }
        }
    }
}
