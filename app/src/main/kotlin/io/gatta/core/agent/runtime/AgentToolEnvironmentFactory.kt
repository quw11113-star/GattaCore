package io.gatta.core.agent.runtime

import android.content.Context
import io.gatta.core.agent.browser.AgentBrowserSession
import io.gatta.core.agent.device.rootChannelAvailable
import io.gatta.core.agent.mcp.McpRunSnapshot
import io.gatta.core.agent.mcp.McpToolExecutor
import io.gatta.core.agent.mcp.RoutingToolExecutor
import io.gatta.core.agent.memory.AgentMemoryContext
import io.gatta.core.agent.memory.AgentMemoryContextBuilder
import io.gatta.core.agent.memory.ConversationMemoryPins
import io.gatta.core.agent.model.AgentHttpClient
import io.gatta.core.agent.skill.PublicGitHubSkillSource
import io.gatta.core.agent.skill.SkillCompatibilityChecker
import io.gatta.core.agent.skill.SkillContext
import io.gatta.core.agent.skill.SkillIndexService
import io.gatta.core.agent.skill.SkillLoader
import io.gatta.core.agent.skill.SkillPackageInstaller
import io.gatta.core.agent.skill.SkillResourceReader
import io.gatta.core.agent.skill.SkillRuntime
import io.gatta.core.agent.skill.SkillScopeStore
import io.gatta.core.agent.tool.AgentLocalTools
import io.gatta.core.agent.tool.PendingSkillConflictCapability
import io.gatta.core.agent.tool.ToolExecutionDecision
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.core.safeLogType
import io.gatta.core.data.repository.AgentMemoryRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONArray

/**
 * 统一工具与上下文装配产物，供主智能体与分离态子智能体共用，消除多处重复装配及权限策略漂移。
 */
internal data class AssembledAgentContext(
    val skillIndexService: SkillIndexService,
    val skillLoader: SkillLoader,
    val skillResourceReader: SkillResourceReader,
    val skillPackageInstaller: SkillPackageInstaller,
    val githubSkillSource: PublicGitHubSkillSource,
    val skillContext: SkillContext,
    val memoryEnabled: Boolean,
    val memoryContext: AgentMemoryContext,
    val mcpSnapshot: McpRunSnapshot,
    val mcpTools: JSONArray,
)

internal data class AssembledToolExecutor(
    val localTools: AgentLocalTools,
    val routingExecutor: RoutingToolExecutor,
)

internal object AgentToolEnvironmentFactory {

    /** 装配会话级 Skill、Memory 与 MCP 快照（主/子智能体统一规则）。 */
    fun assembleContext(
        context: Context,
        conversationId: String?,
        contextWindow: Int?,
        logPrefix: String = "agent",
    ): AssembledAgentContext {
        val appContext = context.applicationContext
        val skillIndexService = SkillRuntime.createIndexService(appContext)
        val skillLoader = SkillRuntime.createLoader(appContext)
        val skillResourceReader = SkillRuntime.createResourceReader(appContext)
        val skillPackageInstaller = SkillRuntime.createPackageInstaller(appContext)
        val githubSkillSource = PublicGitHubSkillSource(
            cacheRoot = appContext.cacheDir,
            baseClient = AgentHttpClient.client,
        )
        val skillContext = SkillContext(
            installedSkills = skillIndexService.listInstalledSkills()
                .filter { SkillCompatibilityChecker.evaluate(it).available }
                .filter { SkillScopeStore.isEnabled(appContext, conversationId, it.id) },
        )
        val memoryEnabled = runBlocking { AgentMemoryRepository.isEnabled() }
        val memoryContext = if (memoryEnabled) {
            runCatching {
                ConversationMemoryPins.contextFor(
                    conversationId = conversationId,
                    snapshot = AgentMemoryRepository.snapshot(),
                    contextWindow = contextWindow,
                )
            }.getOrElse { throwable ->
                AndroidAgentLogger.warnThrottled("${logPrefix}_memory_context_failed") {
                    "Agent memory context unavailable: type=${throwable.safeLogType()}"
                }
                AgentMemoryContextBuilder.empty(contextWindow)
            }
        } else {
            AgentMemoryContext.DISABLED
        }
        val mcpSnapshot = runBlocking {
            runCatching { McpRunSnapshot.load() }.getOrElse { throwable ->
                AndroidAgentLogger.warnThrottled("${logPrefix}_mcp_snapshot_failed") {
                    "MCP tool snapshot unavailable: type=${throwable.safeLogType()}"
                }
                McpRunSnapshot.EMPTY
            }
        }
        val mcpTools = JSONArray().also(mcpSnapshot::appendModelTools)
        return AssembledAgentContext(
            skillIndexService = skillIndexService,
            skillLoader = skillLoader,
            skillResourceReader = skillResourceReader,
            skillPackageInstaller = skillPackageInstaller,
            githubSkillSource = githubSkillSource,
            skillContext = skillContext,
            memoryEnabled = memoryEnabled,
            memoryContext = memoryContext,
            mcpSnapshot = mcpSnapshot,
            mcpTools = mcpTools,
        )
    }

    /**
     * 构建统一的 `AgentLocalTools` 与 `RoutingToolExecutor`。
     * 所有工具能力开关统一受 `permissions`（可选再叠加 `config` 约束）控制，
     * 避免子智能体路径绕过运行时权限快照直读 `Prefs`。
     */
    fun createToolExecutor(
        context: Context,
        assembled: AssembledAgentContext,
        permissionsProvider: () -> AgentRuntimePolicy.Permissions,
        browserRunId: String,
        browserSession: AgentBrowserSession,
        memoryWritable: Boolean,
        browserToolsAllowed: () -> Boolean = { permissionsProvider().browserTools },
        terminalToolsAllowed: () -> Boolean = { permissionsProvider().terminalTools },
        deviceDirectToolsAllowed: () -> Boolean = { permissionsProvider().deviceDirectTools },
        deviceSensitiveReadToolsAllowed: () -> Boolean = { permissionsProvider().deviceSensitiveReadTools },
        deviceSensitiveActionToolsAllowed: () -> Boolean = { permissionsProvider().deviceSensitiveActionTools },
        guiControl: GuiControlCoordinator.RunControl? = null,
        runController: AgentRunController? = null,
        screenshotExcludedPackages: () -> Set<String> = { emptySet() },
        beforeToolExecution: (String) -> ToolExecutionDecision = { ToolExecutionDecision.Allow },
        pendingSkillConflict: PendingSkillConflictCapability? = null,
        rootAvailable: () -> Boolean = { rootChannelAvailable() },
    ): AssembledToolExecutor {
        val appContext = context.applicationContext
        val local = AgentLocalTools(
            context = appContext,
            logger = AndroidAgentLogger,
            browserRunId = browserRunId,
            browserSession = browserSession,
            guiControl = guiControl,
            browserToolsEnabled = browserToolsAllowed,
            terminalToolsEnabled = terminalToolsAllowed,
            deviceDirectToolsEnabled = deviceDirectToolsAllowed,
            deviceSensitiveReadToolsEnabled = deviceSensitiveReadToolsAllowed,
            deviceSensitiveActionToolsEnabled = deviceSensitiveActionToolsAllowed,
            memoryToolsEnabled = { runBlocking { AgentMemoryRepository.isEnabled() } },
            memoryWritable = memoryWritable,
            screenshotExcludedPackages = screenshotExcludedPackages,
            beforeToolExecution = beforeToolExecution,
            skillIndexService = assembled.skillIndexService,
            skillLoader = assembled.skillLoader,
            skillResourceReader = assembled.skillResourceReader,
            githubSkillSource = assembled.githubSkillSource,
            skillPackageInstaller = assembled.skillPackageInstaller,
            runAvailableSkillIds = assembled.skillContext.installedSkills.mapTo(mutableSetOf()) { it.id },
            pendingSkillConflict = pendingSkillConflict,
            rootAvailable = rootAvailable,
            runController = runController,
        )
        val routing = RoutingToolExecutor(
            local = local,
            mcp = McpToolExecutor(assembled.mcpSnapshot),
        )
        return AssembledToolExecutor(localTools = local, routingExecutor = routing)
    }
}
