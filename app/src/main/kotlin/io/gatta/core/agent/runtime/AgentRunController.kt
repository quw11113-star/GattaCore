package io.gatta.core.agent.runtime

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.ArrayDeque
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal enum class SteeringSource {
    USER,
    SYSTEM,
}

internal data class SteeringEntry(
    val text: String,
    val source: SteeringSource,
)

internal class AgentRunController {
    private val resources = CopyOnWriteArraySet<CancellableResource>()

    @Volatile
    private var cancelled = false

    val isCancelled: Boolean
        get() = cancelled

    private val lock = ReentrantLock()
    private val pauseCondition = lock.newCondition()
    private val steeringMessages = ArrayDeque<SteeringEntry>()
    private val interactiveWaitNanos = AtomicLong(0L)
    private var acceptingSteering = true
    @Volatile
    private var paused = false

    val isPaused: Boolean
        get() = paused

    fun cancel() {
        lock.withLock {
            cancelled = true
            acceptingSteering = false
            steeringMessages.clear()
            paused = false
            pauseCondition.signalAll()
        }
        resources.forEach { resource ->
            runCatching { resource.cancel() }
        }
    }

    /**
     * 将用户补充指令排入下一个 turn。steering 不取消当前模型请求或工具批次。
     */
    fun steer(text: String): Boolean = enqueueSteering(text, SteeringSource.USER)

    /**
     * 将系统异步事件（如后台子智能体汇报或请示）排入下一个 turn，不与用户补充混为一谈。
     */
    fun steerSystem(text: String): Boolean = enqueueSteering(text, SteeringSource.SYSTEM)

    private fun enqueueSteering(text: String, source: SteeringSource): Boolean {
        val prompt = text.trim()
        if (prompt.isBlank()) return false
        lock.withLock {
            if (cancelled || !acceptingSteering) return false
            steeringMessages.addLast(SteeringEntry(prompt, source))
        }
        return true
    }

    /** 默认逐条消费，避免后来的补充指令越过前一条的模型回合。 */
    fun pollSteeringMessage(): String? = pollSteeringEntry()?.text

    fun pollSteeringEntry(): SteeringEntry? =
        lock.withLock { steeringMessages.pollFirst() }

    /**
     * 自然结束前原子地消费最后一条 steering；若队列为空则永久关闭本 run 的接收入口。
     * 这样 Service 不会在 loop 已返回后仍把补充指令误报为已接收。
     */
    fun pollSteeringOrSeal(): String? = pollSteeringEntryOrSeal()?.text

    fun pollSteeringEntryOrSeal(): SteeringEntry? =
        lock.withLock {
            steeringMessages.pollFirst()?.let { return it }
            acceptingSteering = false
            null
        }

    /**
     * 记录阻塞等待用户交互（如追问卡片、危险操作审批）的耗时，
     * 供 AgentLoop 从单轮 300s 预算中扣除，避免用户看卡片思考过久触发误判超时。
     */
    inline fun <T> measureInteractiveWait(
        nowNanos: () -> Long = System::nanoTime,
        block: () -> T,
    ): T {
        val startedAt = nowNanos()
        return try {
            block()
        } finally {
            val elapsed = (nowNanos() - startedAt).coerceAtLeast(0L)
            addInteractiveWaitNanos(elapsed)
        }
    }

    fun addInteractiveWaitNanos(nanos: Long) {
        if (nanos > 0L) interactiveWaitNanos.addAndGet(nanos)
    }

    fun drainInteractiveWaitNanos(): Long = interactiveWaitNanos.getAndSet(0L)

    val hasPendingSteering: Boolean
        get() = lock.withLock { steeringMessages.isNotEmpty() }

    /**
     * 暂停执行：后续 [throwIfCancelled] 调用会阻塞挂起，直到 [resume] 或 [cancel]。
     * 在工作线程的检查点调用，不会阻塞调用方线程。
     */
    fun pause() {
        lock.withLock { paused = true }
    }

    /**
     * 恢复执行：唤醒被 [throwIfCancelled] 阻塞的工作线程，从挂起点继续。
     */
    fun resume() {
        lock.withLock {
            paused = false
            pauseCondition.signalAll()
        }
    }

    /**
     * 检查点：若已取消则抛异常；若已暂停则阻塞挂起直到恢复或取消。
     * 在 agent 循环的每轮/每步调用，实现暂停可恢复、取消即终止。
     */
    fun throwIfCancelled() {
        lock.withLock {
            while (paused && !cancelled) {
                try {
                    pauseCondition.await()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    cancelled = true
                }
            }
        }
        if (cancelled) throw AgentRunCancelledException()
    }

    fun awaitRetryDelay(delayMs: Long) {
        throwIfCancelled()
        val cancelledLatch = CountDownLatch(1)
        val binding = register { cancelledLatch.countDown() }
        try {
            cancelledLatch.await(delayMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw AgentRunCancelledException()
        } finally {
            binding.close()
        }
        throwIfCancelled()
    }

    fun register(cancel: () -> Unit): ResourceBinding {
        val resource = CancellableResource(cancel)
        resources.add(resource)
        if (cancelled) resource.cancel()
        return ResourceBinding { resources.remove(resource) }
    }

    inner class ResourceBinding internal constructor(private val closeBlock: () -> Unit) {
        fun close() {
            closeBlock()
        }
    }

    private class CancellableResource(private val cancelBlock: () -> Unit) {
        private val cancelled = AtomicBoolean(false)

        fun cancel() {
            if (cancelled.compareAndSet(false, true)) cancelBlock()
        }
    }
}

internal fun Throwable.hasCancellationInCauseChain(): Boolean {
    var cur: Throwable? = this
    repeat(16) {
        val current = cur ?: return false
        if (current is AgentRunCancelledException ||
            current is kotlinx.coroutines.CancellationException
        ) {
            return true
        }
        cur = current.cause?.takeIf { it !== current }
    }
    return false
}

internal class AgentRunCancelledException : RuntimeException("Agent run cancelled")
