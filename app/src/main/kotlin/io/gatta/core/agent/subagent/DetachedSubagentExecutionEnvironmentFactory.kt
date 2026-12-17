package io.gatta.core.agent.subagent

import android.content.Context
import io.gatta.core.agent.browser.AgentBrowserSession
import io.gatta.core.agent.memory.AgentMemoryContext
import io.gatta.core.agent.mcp.McpRunSnapshot
import io.gatta.core.agent.mcp.McpToolExecutor
import io.gatta.core.agent.mcp.RoutingToolExecutor
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.runtime.AgentEvent
import io.gatta.core.agent.skill.PublicGitHubSkillSource
import io.gatta.core.agent.skill.SkillContext
import io.gatta.core.agent.skill.SkillIndexService
import io.gatta.core.agent.skill.SkillLoader
import io.gatta.core.agent.skill.SkillResourceReader
import io.gatta.core.agent.skill.SkillPackageInstaller
import io.gatta.core.agent.tool.AgentLocalTools
import io.gatta.core.agent.tool.AgentToolCapabilities
import io.gatta.core.agent.tool.ToolExecutionDecision
import io.gatta.core.core.AndroidAgentLogger
import org.json.JSONArray

/** Independent per-task runtime equivalent to the main agent's non-GUI tool path. */
internal class DetachedSubagentExecutionEnvironmentFactory(
    context: Context,
    private val configProvider: (String?) -> AgentModelClient.ModelConfig,
    private val capabilitiesProvider: () -> AgentToolCapabilities,
    private val skillContext: SkillContext,
    private val memoryContext: AgentMemoryContext,
    private val skillIndexService: SkillIndexService,
    private val skillLoader: SkillLoader,
    private val skillResourceReader: SkillResourceReader,
    private val githubSkillSource: PublicGitHubSkillSource,
    private val skillPackageInstaller: SkillPackageInstaller,
    private val mcpSnapshot: McpRunSnapshot,
    private val browserRunId: String,
    private val memoryWritable: Boolean,
    private val onBeforeToolExecution: (String) -> ToolExecutionDecision = { ToolExecutionDecision.Allow },
) : SubagentExecutionEnvironmentFactory {
    private val appContext = context.applicationContext

    override fun create(onProgress: (AgentEvent.SubagentProgress) -> Unit): SubagentExecutionEnvironment {
        val local = AgentLocalTools(
            context = appContext,
            logger = AndroidAgentLogger,
            browserRunId = browserRunId,
            browserToolsEnabled = { io.gatta.core.config.Prefs.isEnabled(io.gatta.core.config.Prefs.Keys.AGENT_BROWSER_TOOLS) },
            terminalToolsEnabled = { io.gatta.core.config.Prefs.isEnabled(io.gatta.core.config.Prefs.Keys.AGENT_TERMINAL_TOOLS) },
            deviceDirectToolsEnabled = { io.gatta.core.config.Prefs.isEnabled(io.gatta.core.config.Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS) },
            deviceSensitiveReadToolsEnabled = { io.gatta.core.config.Prefs.isEnabled(io.gatta.core.config.Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS) },
            deviceSensitiveActionToolsEnabled = { io.gatta.core.config.Prefs.isEnabled(io.gatta.core.config.Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS) },
            memoryToolsEnabled = { kotlinx.coroutines.runBlocking { io.gatta.core.data.repository.AgentMemoryRepository.isEnabled() } },
            memoryWritable = memoryWritable,
            screenshotExcludedPackages = { emptySet() },
            beforeToolExecution = onBeforeToolExecution,
            skillIndexService = skillIndexService,
            skillLoader = skillLoader,
            skillResourceReader = skillResourceReader,
            githubSkillSource = githubSkillSource,
            skillPackageInstaller = skillPackageInstaller,
            runAvailableSkillIds = skillContext.installedSkills.mapTo(mutableSetOf()) { it.id },
            pendingSkillConflict = null,
            rootAvailable = { io.gatta.core.agent.device.rootChannelAvailable() },
            guiControl = null,
            browserSession = AgentBrowserSession(),
        )
        val routing = RoutingToolExecutor(local, McpToolExecutor(mcpSnapshot))
        val modelTools = JSONArray().also(mcpSnapshot::appendModelTools)
        return SubagentExecutionEnvironment(
            configProvider = configProvider,
            capabilitiesProvider = capabilitiesProvider,
            toolExecutorFactory = SubagentToolExecutorFactory {
                SubagentToolExecutorLease(executor = routing, closeBlock = routing::close)
            },
            skillContext = skillContext,
            memoryContext = memoryContext,
            mcpTools = modelTools,
            executionContext = local.terminalExecutionContext,
            onProgress = onProgress,
        )
    }
}
