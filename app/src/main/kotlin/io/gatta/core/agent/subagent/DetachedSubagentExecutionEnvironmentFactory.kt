package io.gatta.core.agent.subagent

import android.content.Context
import io.gatta.core.agent.browser.AgentBrowserSession
import io.gatta.core.agent.device.rootChannelAvailable
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.runtime.AgentEvent
import io.gatta.core.agent.runtime.AgentRuntimePolicy
import io.gatta.core.agent.runtime.AgentToolEnvironmentFactory
import io.gatta.core.agent.runtime.AssembledAgentContext
import io.gatta.core.agent.tool.AgentToolCapabilities
import io.gatta.core.agent.tool.ToolExecutionDecision
import org.json.JSONArray

/** Independent per-task runtime backed by the shared [AgentToolEnvironmentFactory]. */
internal class DetachedSubagentExecutionEnvironmentFactory(
    context: Context,
    private val configProvider: (String?) -> AgentModelClient.ModelConfig,
    private val capabilitiesProvider: () -> AgentToolCapabilities,
    private val assembledContext: AssembledAgentContext,
    private val permissionsProvider: () -> AgentRuntimePolicy.Permissions,
    private val browserRunId: String,
    private val memoryWritable: Boolean,
    private val onBeforeToolExecution: (String) -> ToolExecutionDecision = { ToolExecutionDecision.Allow },
) : SubagentExecutionEnvironmentFactory {
    private val appContext = context.applicationContext

    override fun create(onProgress: (AgentEvent.SubagentProgress) -> Unit): SubagentExecutionEnvironment {
        val assembledTools = AgentToolEnvironmentFactory.createToolExecutor(
            context = appContext,
            assembled = assembledContext,
            permissionsProvider = permissionsProvider,
            browserRunId = browserRunId,
            browserSession = AgentBrowserSession(),
            memoryWritable = memoryWritable,
            beforeToolExecution = onBeforeToolExecution,
            rootAvailable = { rootChannelAvailable() },
        )
        val routing = assembledTools.routingExecutor
        val modelTools = JSONArray().also(assembledContext.mcpSnapshot::appendModelTools)
        return SubagentExecutionEnvironment(
            configProvider = configProvider,
            capabilitiesProvider = capabilitiesProvider,
            toolExecutorFactory = SubagentToolExecutorFactory {
                SubagentToolExecutorLease(executor = routing, closeBlock = routing::close)
            },
            skillContext = assembledContext.skillContext,
            memoryContext = assembledContext.memoryContext,
            mcpTools = modelTools,
            executionContext = assembledTools.localTools.terminalExecutionContext,
            onProgress = onProgress,
        )
    }
}
