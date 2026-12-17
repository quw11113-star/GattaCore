package io.gatta.core.core

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

data class CoreEvent(
    val name: String,
    val timestampMs: Long,
    val source: String,
    val jsonPayload: String,
)

class EventBus {
    private val closed = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val flow = MutableSharedFlow<CoreEvent>(extraBufferCapacity = EVENT_BUFFER)
    private val subscribers = CopyOnWriteArrayList<(CoreEvent) -> Unit>()

    fun events(): Flow<CoreEvent> = flow.asSharedFlow()

    fun subscribe(handler: (CoreEvent) -> Unit): AutoCloseable {
        if (closed.get()) return AutoCloseable { }
        subscribers += handler
        if (closed.get()) subscribers.remove(handler)
        return AutoCloseable { subscribers.remove(handler) }
    }

    /** Returns false after close or when the bounded shared-flow buffer is full. */
    fun publish(name: String, source: String, jsonPayload: String = "{}"): Boolean {
        if (closed.get()) return false
        val event = CoreEvent(name, System.currentTimeMillis(), source, jsonPayload)
        val emitted = flow.tryEmit(event)
        subscribers.forEach { handler ->
            scope.launch {
                // SupervisorJob plus per-handler runCatching prevents one subscriber from cancelling others.
                runCatching { handler(event) }
            }
        }
        return emitted
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        subscribers.clear()
        scope.cancel()
    }

    private companion object { const val EVENT_BUFFER = 64 }
}
