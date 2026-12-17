package io.gatta.core.agent.subagent

import io.gatta.core.agent.memory.AgentMemoryContext
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.runtime.AgentEvent
import io.gatta.core.agent.skill.SkillContext
import io.gatta.core.agent.terminal.TerminalExecutionContext
import io.gatta.core.agent.tool.AgentToolCapabilities
import org.json.JSONArray

/** Dependencies required by one subagent run, grouped separately from input and cancellation scope. */
internal data class SubagentExecutionEnvironment(
    val configProvider: (String?) -> AgentModelClient.ModelConfig,
    val capabilitiesProvider: () -> AgentToolCapabilities,
    val toolExecutorFactory: SubagentToolExecutorFactory,
    val skillContext: SkillContext,
    val memoryContext: AgentMemoryContext,
    val mcpTools: JSONArray,
    val executionContext: TerminalExecutionContext?,
    val onProgress: (AgentEvent.SubagentProgress) -> Unit,
    /** Releases resources created specifically for this invocation; parent-bound dependencies use a no-op. */
    private val closeResources: () -> Unit = {},
) : AutoCloseable {
    override fun close() = closeResources()
}

/** Creates an invocation-scoped environment; the callback is supplied by the owning run. */
internal fun interface SubagentToolExecutorFactory {
    fun create(): SubagentToolExecutorLease
}

internal class SubagentToolExecutorLease(
    val executor: AgentModelClient.ToolExecutor,
    private val closeBlock: () -> Unit = {},
) : AutoCloseable {
    override fun close() = closeBlock()
}

/** Adapter for current runs: the owner keeps the shared routing executor alive. */
internal class BorrowedSubagentToolExecutorFactory(
    private val executor: AgentModelClient.ToolExecutor,
) : SubagentToolExecutorFactory {
    override fun create() = SubagentToolExecutorLease(executor)
}

internal fun interface SubagentExecutionEnvironmentFactory {
    fun create(onProgress: (AgentEvent.SubagentProgress) -> Unit): SubagentExecutionEnvironment
}

/** Current synchronous adapter. A future detached factory can build independent tools and cancellation here. */
internal class BoundSubagentExecutionEnvironmentFactory(
    private val dependencies: SubagentExecutionEnvironment,
) : SubagentExecutionEnvironmentFactory {
    override fun create(
        onProgress: (AgentEvent.SubagentProgress) -> Unit,
    ): SubagentExecutionEnvironment = dependencies.copy(
        onProgress = onProgress,
        closeResources = {},
    )
}
