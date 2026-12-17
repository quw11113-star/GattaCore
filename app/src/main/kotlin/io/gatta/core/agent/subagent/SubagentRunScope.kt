package io.gatta.core.agent.subagent

import io.gatta.core.agent.runtime.AgentRunController

/** Runtime boundary for one subagent invocation; cancellation ownership is explicit. */
internal interface SubagentRunScope {
    val conversationKey: String
    val parentRunId: String
    val isCancelled: Boolean
    val detached: Boolean
    fun throwIfCancelled()
    fun publishProgress(event: io.gatta.core.agent.runtime.AgentEvent.SubagentProgress)
    fun openChildRun(): ChildRunLease
}

internal data class ChildRunLease(
    val controller: AgentRunController,
    private val release: () -> Unit = {},
) : AutoCloseable {
    override fun close() = release()
}

/** Compatibility adapter: current synchronous runs remain linked to the parent. */
internal class ParentBoundSubagentRunScope(
    override val conversationKey: String,
    override val parentRunId: String = "",
    private val parent: AgentRunController,
    private val progress: (io.gatta.core.agent.runtime.AgentEvent.SubagentProgress) -> Unit,
) : SubagentRunScope {
    override val isCancelled: Boolean get() = parent.isCancelled
    override val detached: Boolean get() = false
    override fun throwIfCancelled() = parent.throwIfCancelled()
    override fun publishProgress(event: io.gatta.core.agent.runtime.AgentEvent.SubagentProgress) = progress(event)
    override fun openChildRun(): ChildRunLease {
        val child = AgentRunController()
        val binding = parent.register(child::cancel)
        return ChildRunLease(child, binding::close)
    }
}


/** Independent scope for scheduled work; it is deliberately not registered with a parent run. */
internal class DetachedSubagentRunScope(
    override val conversationKey: String,
    override val parentRunId: String = "",
    private val controller: AgentRunController = AgentRunController(),
    private val progress: (io.gatta.core.agent.runtime.AgentEvent.SubagentProgress) -> Unit,
) : SubagentRunScope {
    init {
        require(conversationKey.isNotBlank()) { "conversationKey must not be blank" }
    }

    override val isCancelled: Boolean get() = controller.isCancelled
    override val detached: Boolean get() = true
    override fun throwIfCancelled() = controller.throwIfCancelled()
    override fun publishProgress(event: io.gatta.core.agent.runtime.AgentEvent.SubagentProgress) = progress(event)

    override fun openChildRun(): ChildRunLease {
        throwIfCancelled()
        val child = AgentRunController()
        val binding = controller.register(child::cancel)
        return ChildRunLease(child, binding::close)
    }

    fun cancel() = controller.cancel()
}
