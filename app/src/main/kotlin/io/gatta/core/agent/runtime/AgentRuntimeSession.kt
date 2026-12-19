package io.gatta.core.agent.runtime

import io.gatta.core.agent.model.AgentContextSnapshot
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentToolBatchRecovery
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 一次 Runtime run 的控制权和唯一终态。
 *
 * Service 替换、用户取消和正常完成都必须经过此对象，避免旧 run 向新 reply channel 发消息，
 * 也避免同一 run 发送两个最终结果。
 */
internal class AgentRuntimeSession(
    val runId: String,
    val controller: AgentRunController = AgentRunController(),
    eventSink: ((AgentEvent) -> Unit)? = null,
    resultSink: ((AgentRuntimeWire.RunResult) -> Unit)? = null,
    private val operation: String = AgentRuntimeWire.OP_CHAT,
    private val beforeTerminalPublish: (AgentRuntimeWire.RunResult) -> Unit = {},
) {
    private enum class State {
        RUNNING,
        COMMITTING,
        TERMINAL,
    }

    private val lock = ReentrantLock()
    private var latestTranscript: List<AgentModelClient.ConversationMessage> = emptyList()
    val transcript: List<AgentModelClient.ConversationMessage>
        get() = lock.withLock { latestTranscript }

    fun updateTranscript(messages: List<AgentModelClient.ConversationMessage>) = lock.withLock {
        if (state == State.RUNNING) latestTranscript = messages
    }

    private var latestContext: AgentContextSnapshot? = null
    val contextSnapshot: AgentContextSnapshot?
        get() = lock.withLock { latestContext }

    fun updateContext(snapshot: AgentContextSnapshot) = lock.withLock {
        if (state == State.RUNNING) latestContext = snapshot
    }
    private var state = State.RUNNING
    private val replayEvents = mutableListOf<AgentEvent>()
    private var pendingReplayDelta: PendingReplayDelta? = null
    private val searchSuggestionsBudget = SearchSuggestionsBudget()
    private val subscribers = mutableListOf<Subscriber>()

    private class PendingReplayDelta(
        val round: Int,
        val kind: AgentEvent.AssistantBlockKind,
        val index: Int,
        var deltaChars: Int,
        val delta: StringBuilder,
    ) {
        fun matches(event: AgentEvent.AssistantBlockDelta): Boolean =
            round == event.round && kind == event.kind && index == event.index

        fun toEvent(): AgentEvent.AssistantBlockDelta = AgentEvent.AssistantBlockDelta(
            round = round,
            kind = kind,
            index = index,
            deltaChars = deltaChars,
            delta = delta.toString(),
        )
    }

    private fun flushPendingReplayDelta() {
        val pending = pendingReplayDelta ?: return
        replayEvents += pending.toEvent()
        pendingReplayDelta = null
    }

    private data class Subscriber(
        val eventSink: (AgentEvent) -> Unit,
        val resultSink: (AgentRuntimeWire.RunResult) -> Unit,
    )

    init {
        if (eventSink != null || resultSink != null) {
            subscribers += Subscriber(
                eventSink = eventSink ?: {},
                resultSink = resultSink ?: {},
            )
        }
    }

    val isTerminal: Boolean
        get() = lock.withLock { state == State.TERMINAL }

    val isCommitting: Boolean
        get() = lock.withLock { state == State.COMMITTING }

    fun emit(event: AgentEvent): Boolean =
        lock.withLock {
            if (state != State.RUNNING) return false
            if (event is AgentEvent.SearchSuggestions &&
                !searchSuggestionsBudget.accept(event.round, event.index, event.html)) return false
            recordForReplay(event)
            subscribers.forEach { it.eventSink(event) }
            true
        }

    /**
     * Activity 被移出任务栈后 Runtime 仍可能继续执行。安全历史回放、完成确认和实时订阅
     * 共用同一把锁，保证客户端收到确认前的事件都是历史，新增事件与终态不会越过边界。
     */
    fun attach(
        eventSink: (AgentEvent) -> Unit,
        resultSink: (AgentRuntimeWire.RunResult) -> Unit,
        onReplayComplete: () -> Unit = {},
    ): Boolean = lock.withLock {
        if (state == State.TERMINAL) return false
        flushPendingReplayDelta()
        replayEvents.forEach(eventSink)
        onReplayComplete()
        subscribers += Subscriber(eventSink, resultSink)
        true
    }

    fun steer(text: String): Boolean =
        lock.withLock {
            if (state != State.RUNNING || operation != AgentRuntimeWire.OP_CHAT) return false
            controller.steer(text)
        }

    /** 仅向底层循环注入系统异步汇报，不触发 UserSupplementReceived，不写入用户补充列表。 */
    fun steerSystem(text: String): Boolean =
        lock.withLock {
            if (state != State.RUNNING || operation != AgentRuntimeWire.OP_CHAT) return false
            controller.steerSystem(text)
        }

    fun <T : AgentEvent> steer(
        text: String,
        eventFactory: () -> T,
    ): T? =
        lock.withLock {
            if (state != State.RUNNING || operation != AgentRuntimeWire.OP_CHAT || !controller.steer(text)) return null
            eventFactory().also { event ->
                recordForReplay(event)
                subscribers.forEach { it.eventSink(event) }
            }
        }

    private fun recordForReplay(event: AgentEvent) {
        val projected = event.replayProjection() ?: return
        if (projected is AgentEvent.SubagentProgress) {
            flushPendingReplayDelta()
            val existingIndex = replayEvents.indexOfLast {
                it is AgentEvent.SubagentProgress &&
                    it.round == projected.round &&
                    it.toolCallId == projected.toolCallId
            }
            if (existingIndex >= 0) {
                replayEvents[existingIndex] = projected
            } else {
                replayEvents += projected
            }
            return
        }
        if (projected !is AgentEvent.AssistantBlockDelta) {
            flushPendingReplayDelta()
            replayEvents += projected
            return
        }
        val pending = pendingReplayDelta
        if (pending != null && pending.matches(projected)) {
            pending.deltaChars += projected.deltaChars
            pending.delta.append(projected.delta)
        } else {
            flushPendingReplayDelta()
            pendingReplayDelta = PendingReplayDelta(
                round = projected.round,
                kind = projected.kind,
                index = projected.index,
                deltaChars = projected.deltaChars,
                delta = StringBuilder(projected.delta),
            )
        }
    }

    /**
     * 先原子竞争 COMMITTING，再完成提交前副作用和结果发布。取消与替换不能越过提交胜者，
     * 因而不会出现“客户端收到取消、outbox 却留下成功结果”的分裂状态；耗时 I/O 也不持有锁。
     * [beforePublish] 必须自行吸收非致命持久化异常。
     */
    fun complete(
        result: AgentRuntimeWire.RunResult,
        beforePublish: () -> Unit = {},
    ): Boolean {
        lock.withLock {
            if (state != State.RUNNING) return false
            require(result.runId == runId) { "Result runId does not match the active session" }
            state = State.COMMITTING
        }
        val commitFailure = runCatching(beforePublish).exceptionOrNull()
        lock.withLock {
            state = State.TERMINAL
        }
        // 客户端收到结果即可续发；释放会话占用不能晚于结果，也不能持锁回调宿主。
        beforeTerminalPublish(result)
        lock.withLock {
            subscribers.forEach { it.resultSink(result) }
            subscribers.clear()
            replayEvents.clear()
            pendingReplayDelta = null
            searchSuggestionsBudget.clear()
        }
        commitFailure?.let { throw it }
        return true
    }

    fun cancel(reason: String): Boolean {
        val result = lock.withLock {
            if (state != State.RUNNING) return false
            state = State.TERMINAL
            AgentRuntimeWire.RunResult(
                runId = runId,
                ok = false,
                content = "",
                error = reason,
                contextSnapshot = latestContext,
                transcript = AgentToolBatchRecovery.completeInterrupted(latestTranscript),
                operation = operation,
            )
        }
        controller.cancel()
        beforeTerminalPublish(result)
        lock.withLock {
            subscribers.forEach { it.resultSink(result) }
            subscribers.clear()
            replayEvents.clear()
            pendingReplayDelta = null
            searchSuggestionsBudget.clear()
        }
        return true
    }
}
