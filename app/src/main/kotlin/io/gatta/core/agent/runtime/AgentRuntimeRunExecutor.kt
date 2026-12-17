package io.gatta.core.agent.runtime

import android.content.Context
import io.gatta.core.agent.accessibility.AgentAccessibilityKeeper
import io.gatta.core.agent.browser.BrowserSessionRegistry
import io.gatta.core.agent.model.AgentConversationCodec
import io.gatta.core.agent.prompt.PromptPreprocessChain
import io.gatta.core.agent.tool.AgentConversationToolCatalog
import io.gatta.core.agent.tool.ConversationHistoryTool
import io.gatta.core.data.db.GattaDatabase
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentModelExecutionException
import io.gatta.core.agent.model.AgentModelFailure
import io.gatta.core.agent.model.AgentHttpClient
import io.gatta.core.agent.memory.AgentMemoryContext
import io.gatta.core.agent.memory.AgentMemoryContextBuilder
import io.gatta.core.agent.memory.ConversationMemoryPins
import io.gatta.core.agent.roleplay.CharacterMemoryTools
import io.gatta.core.agent.roleplay.RoleplayRunContext
import io.gatta.core.agent.subagent.AgentSubagentToolCatalog
import io.gatta.core.agent.subagent.SubagentExecutor
import io.gatta.core.agent.subagent.SubagentExecutionEnvironment
import io.gatta.core.agent.subagent.BoundSubagentExecutionEnvironmentFactory
import io.gatta.core.agent.subagent.BorrowedSubagentToolExecutorFactory
import io.gatta.core.agent.subagent.ParentBoundSubagentRunScope
import io.gatta.core.agent.subagent.SubagentTaskResultTools
import io.gatta.core.agent.mcp.McpRunSnapshot
import io.gatta.core.agent.mcp.McpToolExecutor
import io.gatta.core.agent.mcp.RoutingToolExecutor
import io.gatta.core.agent.overlay.AgentOverlayVisibilityPolicy
import io.gatta.core.agent.skill.SkillCompatibilityChecker
import io.gatta.core.agent.skill.SkillContext
import io.gatta.core.agent.skill.SkillRuntime
import io.gatta.core.agent.skill.SkillScopeStore
import io.gatta.core.agent.skill.PublicGitHubSkillSource
import io.gatta.core.agent.tool.AgentLocalTools
import io.gatta.core.agent.tool.AgentToolRequirements
import io.gatta.core.agent.tool.AgentToolCapabilities
import io.gatta.core.agent.tool.PendingSkillConflictCapabilityParser
import io.gatta.core.agent.tool.ToolExecutionDecision
import io.gatta.core.agent.voice.GattaAssistantOverlayService
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.core.safeLogType
import io.gatta.core.data.repository.AgentMemoryRepository
import io.gatta.core.data.repository.RuntimeConfigRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * 单次 Runtime run 的阻塞执行器。
 *
 * 它只拥有模型、工具和终态提交，不持有 Service、Messenger、Compose 或 WindowManager 状态。
 * 所有外部副作用都通过窄回调交回宿主。
 */
internal class AgentRuntimeRunExecutor(
    context: Context,
    private val currentPermissions: () -> AgentRuntimePolicy.Permissions,
    private val snapshotRequest: (AgentRuntimeWire.RunRequest) -> AgentRuntimeWire.RunRequest,
    private val guiControl: GuiControlCoordinator,
    private val onAcceptedEvent: (AgentEvent, EntrySurfaceGuard?) -> Unit,
    private val persistArtifacts: (
        AgentRuntimeWire.RunRequest,
        AgentRuntimeWire.RunResult,
        List<AgentEvent>,
    ) -> Unit,
) {
    data class Outcome(
        val result: AgentRuntimeWire.RunResult,
        val entrySurfaceGuard: EntrySurfaceGuard?,
        val completedRequest: AgentRuntimeWire.RunRequest? = null,
        val response: AgentModelClient.ModelResponse.Text? = null,
        val shouldUpdateHost: Boolean,
    )

    private val appContext = context.applicationContext

    fun execute(
        session: AgentRuntimeSession,
        request: AgentRuntimeWire.RunRequest,
    ): Outcome {
        val runController = session.controller
        val archivedEvents = AgentRunArchiveStore.createEventBuffer(request.handoff)
        var entrySurfaceGuard: EntrySurfaceGuard? = null
        var toolExecutor: AutoCloseable? = null
        var toolsBinding: AgentRunController.ResourceBinding? = null
        var guiRun: GuiControlCoordinator.RunControl? = null
        var browserBinding: AutoCloseable? = null
        var response: AgentModelClient.ModelResponse.Text? = null
        var cancelled = false
        var checkpointRecorder: AgentRunCheckpointRecorder? = null
        val timing = AgentRunTiming(AndroidAgentLogger)

        // 失败清理需要在 try 外拿到会话 id。
        var memoryConversationId: String? = null
        val result = try {
            val contextWindow = request.config.knownContextWindow
            checkpointRecorder = AgentRunCheckpointRecorder.create(appContext, request)
            entrySurfaceGuard = EntrySurfaceGuard.from(
                handoff = request.handoff,
                logger = AndroidAgentLogger,
                gattaVoiceSurfaceDismissal = {
                    GattaAssistantOverlayService.dismissForForegroundOperation(appContext)
                },
            )
            val skillIndexService = SkillRuntime.createIndexService(appContext)
            val skillLoader = SkillRuntime.createLoader(appContext)
            val skillResourceReader = SkillRuntime.createResourceReader(appContext)
            val skillPackageInstaller = SkillRuntime.createPackageInstaller(appContext)
            val githubSkillSource = PublicGitHubSkillSource(
                cacheRoot = appContext.cacheDir,
                baseClient = AgentHttpClient.client,
            )
            // 会话 id 先解析出来：技能的按会话开关要拿它去查。
            val uiPayload = request.handoff
                ?.takeIf { it.source == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE }
                ?.let { AgentUiHandoffPayload.from(it.payload) }
            val conversationId = uiPayload?.conversationId
                ?.takeIf { it.isNotBlank() }
            memoryConversationId = conversationId

            val skillContext = SkillContext(
                installedSkills = skillIndexService.listInstalledSkills()
                    .filter { SkillCompatibilityChecker.evaluate(it).available }
                    // 本会话划掉的技能从这里就不进上下文，模型也就不会去 load 它。
                    .filter { SkillScopeStore.isEnabled(appContext, conversationId, it.id) },
            )
            val memoryEnabled = runBlocking { AgentMemoryRepository.isEnabled() }
            val roleplayContext = conversationId?.let { id ->
                runBlocking { RoleplayRunContext.resolve(appContext, id, contextWindow, memoryEnabled) }
            }
            if (request.operation == AgentRuntimeWire.OP_REWRITE_REPLY) {
                require(roleplayContext != null) { "只有角色会话可以改写角色回复" }
                val target = request.rewriteTargetMessageId?.takeIf { it.isNotBlank() && it.length <= 256 }
                    ?: throw IllegalArgumentException("缺少有效的角色回复目标")
                require(runBlocking {
                    GattaDatabase.get(appContext).conversationDao().hasAssistantMessage(conversationId, target)
                }) { "角色回复目标不存在或不属于当前会话" }
            }
            val characterMemoryTools = roleplayContext?.let { roleplay ->
                CharacterMemoryTools(appContext, roleplay.characterId) {
                    runBlocking { AgentMemoryRepository.isEnabled() }
                }
            }
            val memoryContext = if (memoryEnabled) {
                runCatching {
                    ConversationMemoryPins.contextFor(
                        conversationId = conversationId,
                        snapshot = AgentMemoryRepository.snapshot(),
                        contextWindow = request.config.contextWindow,
                    )
                }.getOrElse { throwable ->
                    AndroidAgentLogger.warnThrottled("agent_memory_context_failed") {
                        "Agent memory context unavailable: type=${throwable.safeLogType()}"
                    }
                    AgentMemoryContextBuilder.empty(request.config.contextWindow)
                }
            } else {
                AgentMemoryContext.DISABLED
            }
            if (request.config.terminalTools) {
                // 启动探测由 App 拥有；模型首轮等待其结果，避免把检测中的授权当成普通设备。
                // 上限 6 秒：授权弹窗被压住或用户忽略时不再无限卡住首轮请求，改为按当前已探明能力继续。
                val rootProbeSettled = runBlocking {
                    kotlinx.coroutines.withTimeoutOrNull(6_000L) {
                        while (io.gatta.core.agent.device.RootAccess.state.value.isChecking) {
                            runController.throwIfCancelled()
                            kotlinx.coroutines.delay(100)
                        }
                        true
                    }
                }
                if (rootProbeSettled == null) {
                    AndroidAgentLogger.warn("root_probe_wait_timeout_6s")
                }
            }
            val pendingSkillConflict = PendingSkillConflictCapabilityParser.parse(request.history)
            val mcpSnapshot = runBlocking {
                runCatching { McpRunSnapshot.load() }.getOrElse { throwable ->
                    AndroidAgentLogger.warnThrottled("agent_mcp_snapshot_failed") {
                        "MCP tool snapshot unavailable: type=${throwable.safeLogType()}"
                    }
                    McpRunSnapshot.EMPTY
                }
            }
            val mcpTools = JSONArray().also(mcpSnapshot::appendModelTools)
            val browserKey = AgentConversationIdentity.fromHandoff(request.handoff, request.runId)
            browserBinding = BrowserSessionRegistry.acquireRun(browserKey, request.runId)
            guiRun = guiControl.openRun(request.runId, runController) { status ->
                acceptEvent(
                    session, AgentEvent.GuiControlChanged(status), archivedEvents,
                    entrySurfaceGuard, checkpointRecorder,
                )
            }
            val executor = AgentLocalTools(
                context = appContext,
                logger = AndroidAgentLogger,
                browserRunId = request.runId,
                browserSession = BrowserSessionRegistry.get(browserKey),
                guiControl = guiRun,
                browserToolsEnabled = {
                    request.config.browserTools && currentPermissions().browserTools
                },
                terminalToolsEnabled = {
                    request.config.terminalTools && currentPermissions().terminalTools
                },
                deviceDirectToolsEnabled = {
                    request.config.deviceDirectTools && currentPermissions().deviceDirectTools
                },
                deviceSensitiveReadToolsEnabled = {
                    request.config.deviceSensitiveReadTools &&
                        currentPermissions().deviceSensitiveReadTools
                },
                deviceSensitiveActionToolsEnabled = {
                    request.config.deviceSensitiveActionTools &&
                        currentPermissions().deviceSensitiveActionTools
                },
                memoryToolsEnabled = {
                    runBlocking { AgentMemoryRepository.isEnabled() }
                },
                memoryWritable = roleplayContext == null,
                screenshotExcludedPackages = {
                    entrySurfaceGuard?.consumeScreenshotExcludedPackages().orEmpty()
                },
                beforeToolExecution = { toolName ->
                    val requiresAccessibility =
                        AgentToolRequirements.requiresAccessibility(toolName)
                    if (
                        !requiresAccessibility &&
                        !AgentOverlayVisibilityPolicy.requiresEntrySurfaceDismissal(toolName)
                    ) {
                        ToolExecutionDecision.Allow
                    } else {
                        val accessibility = if (requiresAccessibility) {
                            AgentAccessibilityKeeper.ensureEnabledForGuiOperation(appContext)
                        } else {
                            null
                        }
                        when {
                            accessibility != null && !accessibility.available ->
                                ToolExecutionDecision.Reject(
                                    code = accessibility.code,
                                    message = accessibility.message,
                                )
                            entrySurfaceGuard?.dismissOnce() == false ->
                                ToolExecutionDecision.Reject(
                                    code = "ENTRY_SURFACE_NOT_READY",
                                    message = "入口窗口关闭未完成；本次工具未执行，请勿在当前任务中重复调用",
                                )
                            else -> ToolExecutionDecision.Allow
                        }
                    }
                },
                skillIndexService = skillIndexService,
                skillLoader = skillLoader,
                skillResourceReader = skillResourceReader,
                githubSkillSource = githubSkillSource,
                skillPackageInstaller = skillPackageInstaller,
                runAvailableSkillIds = skillContext.installedSkills.mapTo(mutableSetOf()) { it.id },
                pendingSkillConflict = pendingSkillConflict,
            )
            val routingExecutor = RoutingToolExecutor(
                local = executor,
                mcp = McpToolExecutor(mcpSnapshot),
            )
            toolExecutor = routingExecutor
            toolsBinding = runController.register(routingExecutor::close)
            timing.preparationFinished(skillContext.installedSkills.size)
            val historyTool = conversationId?.let { id ->
                ConversationHistoryTool {
                    val checkpoint = runBlocking { GattaDatabase.get(appContext).conversationDao().contextCheckpoint(id) }
                    val journal = AgentConversationCodec.decodeTranscript(checkpoint?.journalJson)
                        .ifEmpty { AgentConversationCodec.decodeTranscript(checkpoint?.historyJson) }
                    journal + session.transcript
                }
            }
            val subagentAllowed = {
                request.config.subagentTools && currentPermissions().subagentTools
            }
            val subagentEnvironment = SubagentExecutionEnvironment(
                configProvider = { profileName ->
                    val rawSubagentConfig = runBlocking {
                        RuntimeConfigRepository.subagentRuntimeConfig(
                            primaryConfig = request.config,
                            profileName = profileName,
                        )
                    }
                    AgentRuntimePolicy.constrain(rawSubagentConfig, currentPermissions())
                },
                capabilitiesProvider = { AgentToolCapabilities.capture(appContext) },
                toolExecutorFactory = BorrowedSubagentToolExecutorFactory(routingExecutor),
                skillContext = skillContext,
                memoryContext = memoryContext,
                mcpTools = mcpTools,
                executionContext = executor.terminalExecutionContext,
                onProgress = {},
            )
            val subagentRunScope = ParentBoundSubagentRunScope(
                conversationKey = browserKey,
                parentRunId = request.runId,
                parent = runController,
            ) { progressEvent ->
                acceptEvent(
                    session,
                    progressEvent,
                    archivedEvents,
                    entrySurfaceGuard,
                    checkpointRecorder,
                )
            }
            val subagentExecutor = SubagentExecutor(
                runScope = subagentRunScope,
                environmentFactory = BoundSubagentExecutionEnvironmentFactory(subagentEnvironment),
            )
            // 双框架隔离：只有登记为「群聊会话」的对话才解析出群聊模式，普通对话恒为 null。
            val activeGroupMode = io.gatta.core.agent.subagent.AgentCollabStore
                .resolveGroupModeForRun(appContext, conversationId)
            val runTools = JSONArray(mcpTools.toString()).also { tools ->
                // 小模型模式：一个工具都不下发，包括 read_history 等运行时追加的 schema。
                if (!request.config.limitedTools) {
                    if (subagentAllowed()) {
                        AgentSubagentToolCatalog.appendSchemas(tools)
                        SubagentTaskResultTools.appendSchemas(tools)
                    }
                    if (historyTool != null) tools.put(AgentConversationToolCatalog.schema())
                    if (activeGroupMode == io.gatta.core.agent.subagent.GroupChatMode.LEAD) {
                        io.gatta.core.agent.subagent.AgentRoomToolCatalog.appendLeadSchemas(tools)
                    }
                    if (characterMemoryTools != null && memoryEnabled) CharacterMemoryTools.appendSchemas(tools)
                }
            }
            val leadRoomEngine = if (
                activeGroupMode == io.gatta.core.agent.subagent.GroupChatMode.LEAD
            ) {
                io.gatta.core.agent.subagent.AgentRoomEngine(
                    config = request.config,
                    routingExecutor = routingExecutor,
                    runController = runController,
                    skillContext = skillContext,
                    memoryContext = memoryContext,
                    mcpTools = mcpTools,
                    executionContext = executor.terminalExecutionContext,
                    capabilitiesProvider = {
                        AgentToolCapabilities.capture(appContext).copy(penetrationMode = request.penetrationMode)
                    },
                    onEvent = { ev ->
                        timing.accept(ev)
                        acceptEvent(session, ev, archivedEvents, entrySurfaceGuard, checkpointRecorder)
                    },
                )
            } else {
                null
            }
            val runToolExecutor = AgentModelClient.ToolExecutor { call ->
                if (
                    leadRoomEngine != null &&
                    call.name in io.gatta.core.agent.subagent.AgentRoomToolCatalog.LEAD_NAMES
                ) {
                    return@ToolExecutor leadRoomEngine.executeLeadTool(call)
                }
                val isInteractiveAppUi =
                    request.handoff?.source == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE &&
                        !request.runId.startsWith(AgentProactiveReplyPolicy.RUN_PREFIX)
                val relaxedSafetyRun =
                    request.runId.startsWith(AgentProactiveReplyPolicy.RUN_PREFIX) ||
                        request.prompt.trimStart().startsWith("【目标】") ||
                        io.gatta.core.agent.tool.ToolAuthorizationHub.isGoalLoopActive(conversationId)
                val blockedBySafetyGate = io.gatta.core.agent.tool.ToolAuthorizationGuard.interceptIfDangerous(
                    conversationId = conversationId,
                    toolName = call.name,
                    argumentsJson = call.argumentsJson,
                    runController = runController,
                    criticalOnly = relaxedSafetyRun,
                )
                if (blockedBySafetyGate != null) {
                    blockedBySafetyGate
                } else if (
                    call.name == io.gatta.core.agent.tool.AgentAskToolCatalog.ASK_USER_QUESTION && !isInteractiveAppUi
                ) {
                    // 后台/外部入口没有卡片可点，直接拒绝，避免工作线程无限期挂起。
                    AgentModelClient.ToolResult(
                        JSONObject()
                            .put("ok", false)
                            .put("code", "ASK_UNAVAILABLE_IN_BACKGROUND")
                            .put("message", "当前入口不支持交互追问卡片，请直接按合理假设继续或文字回复用户。")
                            .toString(),
                    )
                } else if (call.name in SubagentTaskResultTools.names) {
                    if (!subagentAllowed()) {
                        AgentModelClient.ToolResult(
                            JSONObject()
                                .put("ok", false)
                                .put("code", "SUBAGENT_DISABLED")
                                .put("message", "Subagent 权限已关闭")
                                .toString(),
                        )
                    } else {
                        SubagentTaskResultTools.execute(appContext, browserKey, call)
                    }
                } else if (call.name in AgentSubagentToolCatalog.names) {
                    if (!subagentAllowed()) {
                        AgentModelClient.ToolResult(
                            JSONObject()
                                .put("ok", false)
                                .put("code", "SUBAGENT_DISABLED")
                                .put("message", "Subagent 权限已关闭")
                                .toString(),
                        )
                    } else if (call.name == AgentSubagentToolCatalog.PROFILE_TOOL_NAME) {
                        subagentExecutor.executeProfileManagement(call)
                    } else {
                        subagentExecutor.execute(call.round, call)
                    }
                } else if (call.name == AgentConversationToolCatalog.READ_HISTORY && historyTool != null) {
                    historyTool.execute(call)
                } else if (call.name in CharacterMemoryTools.NAMES && characterMemoryTools != null) {
                    characterMemoryTools.execute(call)
                } else routingExecutor.execute(call).also { result ->
                    if (call.name == "memory_write") {
                        runCatching { JSONObject(result.content) }.getOrNull()
                            ?.takeIf { it.optBoolean("ok") }
                            ?.let { ConversationMemoryPins.recordOwnWrite(conversationId, it.optString("revision")) }
                    }
                }
            }
            val effectivePrompt = if (
                activeGroupMode == null &&
                request.operation == AgentRuntimeWire.OP_CHAT &&
                io.gatta.core.agent.subagent.AgentCollabStore.isBackgroundRadarEnabled(appContext) &&
                !request.prompt.trimStart().startsWith("[后台任务雷达]")
            ) {
                val radar = io.gatta.core.agent.subagent.AgentBackgroundRadar.buildHint(appContext, browserKey)
                if (radar.isNotBlank()) "$radar\n\n${request.prompt}" else request.prompt
            } else {
                request.prompt
            }
            val peerSwarmResponse = if (
                activeGroupMode == io.gatta.core.agent.subagent.GroupChatMode.PEER &&
                request.operation == AgentRuntimeWire.OP_CHAT &&
                roleplayContext == null
            ) {
                io.gatta.core.agent.subagent.AgentRoomEngine(
                    config = request.config,
                    routingExecutor = routingExecutor,
                    runController = runController,
                    skillContext = skillContext,
                    memoryContext = memoryContext,
                    mcpTools = mcpTools,
                    executionContext = executor.terminalExecutionContext,
                    capabilitiesProvider = {
                        AgentToolCapabilities.capture(appContext).copy(penetrationMode = request.penetrationMode)
                    },
                    onEvent = { ev ->
                        timing.accept(ev)
                        acceptEvent(session, ev, archivedEvents, entrySurfaceGuard, checkpointRecorder)
                    },
                ).runPeerSwarm(
                    userPrompt = request.prompt,
                    peerCount = io.gatta.core.agent.subagent.AgentCollabStore.defaultPeerCount(appContext),
                    runId = request.runId,
                )
            } else {
                null
            }
            val completedResponse = peerSwarmResponse ?: AgentModelClient.complete(
                config = request.config,
                sessionId = request.effectiveModelSessionId,
                operationId = request.runId,
                initialUserMessageId = uiPayload?.promptMessageId(request.runId) ?: "user-${request.runId}",
                initialSupplementIndex = uiPayload?.lastSupplementIndex ?: 0,
                roleplayContext = roleplayContext,
                rewriteReply = request.operation == AgentRuntimeWire.OP_REWRITE_REPLY,
                compactOnly = request.operation == AgentRuntimeWire.OP_COMPACT,
                onContextSnapshot = { snapshot ->
                    // 压缩会把历史里的记忆写入摘要掉，下一轮需要重新注入最新记忆。
                    ConversationMemoryPins.forget(conversationId)
                    val committed = snapshot.copy(operationId = request.runId)
                    AgentRunCheckpointStore.saveContext(appContext, request.runId, committed)
                    session.updateContext(committed)
                },
                onTaskStage = { stage ->
                    if (checkpointRecorder != null) runCatching {
                        AgentRunCheckpointStore.saveTaskStage(appContext, request.runId, stage)
                    }.onFailure {
                        AndroidAgentLogger.warnThrottled("task_stage_save_failed") { "Task stage checkpoint unavailable" }
                    }
                },
                onTranscript = { transcript ->
                    AgentRunCheckpointStore.saveTranscript(appContext, request.runId, transcript)
                    session.updateTranscript(transcript)
                },
                capabilitiesProvider = {
                    AgentToolCapabilities.capture(appContext)
                        .copy(penetrationMode = request.penetrationMode)
                },
                prompt = effectivePrompt,
                assistantScreenContext = request.assistantScreenContext,
                toolExecutor = runToolExecutor,
                images = request.images,
                history = request.history,
                runController = runController,
                skillContext = skillContext,
                memoryContext = memoryContext,
                additionalTools = runTools,
                executionContext = executor.terminalExecutionContext,
                // 每轮按设置页开关重建；关掉时是空链，不动请求字节。
                inputPreprocess = PromptPreprocessChain.fromPrefs(),
            ) { event ->
                timing.accept(event)
                acceptEvent(
                    session,
                    event,
                    archivedEvents,
                    entrySurfaceGuard,
                    checkpointRecorder,
                )
            }
            response = completedResponse
            AgentRuntimeWire.RunResult(
                runId = request.runId,
                ok = true,
                content = completedResponse.content,
                reasoningContent = completedResponse.reasoningContent,
                transcript = completedResponse.transcript,
                contextSnapshot = completedResponse.contextSnapshot?.copy(operationId = request.runId),
                operation = request.operation,
                rewriteTargetMessageId = request.rewriteTargetMessageId,
            )
        } catch (throwable: Throwable) {
            // 失败时历史是否完整落盘不确定，放弃固定的记忆快照；记忆未变时重新注入的内容逐字节相同。
            ConversationMemoryPins.forget(memoryConversationId)
            cancelled = runController.isCancelled || throwable is AgentRunCancelledException
            val modelFailure = throwable as? AgentModelExecutionException
            val message = if (cancelled) {
                "已停止"
            } else {
                throwable.message ?: throwable.javaClass.simpleName
            }
            if (cancelled) {
                AndroidAgentLogger.info("Agent runtime stopped")
            } else {
                val requestFailure = modelFailure?.cause as? AgentModelFailure
                AndroidAgentLogger.error(
                    "Agent runtime failed: type=${throwable.safeLogType()}, " +
                        "model_code=${requestFailure?.code.orEmpty()}, " +
                        "cause_type=${requestFailure?.cause?.safeLogType().orEmpty()}"
                )
                val event = AgentEvent.RunFailed(message)
                runCatching {
                    acceptEvent(
                        session,
                        event,
                        archivedEvents,
                        entrySurfaceGuard,
                        checkpointRecorder,
                    )
                }.onFailure { checkpointFailure ->
                    AndroidAgentLogger.error(
                        "Agent runtime failure checkpoint failed: " +
                            "type=${checkpointFailure.safeLogType()}"
                    )
                    session.emit(event)
                }
            }
            AgentRuntimeWire.RunResult(
                runId = request.runId,
                ok = false,
                content = "",
                error = message,
                reasoningContent = modelFailure?.reasoningContent.orEmpty(),
                transcript = modelFailure?.transcript.orEmpty(),
                contextSnapshot = modelFailure?.contextSnapshot?.copy(operationId = request.runId) ?: session.contextSnapshot,
                operation = request.operation,
                rewriteTargetMessageId = request.rewriteTargetMessageId,
            )
        } finally {
            runCatching { toolsBinding?.close() }
            runCatching { toolExecutor?.close() }
            runCatching { guiRun?.close() }
            runCatching { browserBinding?.close() }
        }

        val terminalResult = AgentProactiveReplyPolicy.transform(result)

        if (cancelled && session.isTerminal) {
            runCatching {
                persistArtifacts(snapshotRequest(request), terminalResult, archivedEvents.orEmpty())
            }.onFailure { throwable ->
                AndroidAgentLogger.error(
                    "Agent runtime cancelled result persistence failed: " +
                        "type=${throwable.safeLogType()}"
                )
            }
            return Outcome(
                result = terminalResult,
                entrySurfaceGuard = entrySurfaceGuard,
                shouldUpdateHost = true,
            )
        }

        val completedRequest = runCatching { snapshotRequest(request) }
            .getOrElse { throwable ->
                AndroidAgentLogger.error(
                    "Agent runtime request snapshot failed: type=${throwable.safeLogType()}"
                )
                request
            }
        val committed = session.complete(terminalResult) {
            runCatching { checkpointRecorder?.seal() }
                .onFailure { throwable ->
                    AndroidAgentLogger.error(
                        "Agent runtime checkpoint seal failed: type=${throwable.safeLogType()}"
                    )
                }
            runCatching { persistArtifacts(completedRequest, terminalResult, archivedEvents.orEmpty()) }
                .onFailure { throwable ->
                    AndroidAgentLogger.error(
                        "Agent runtime artifact persistence failed: type=${throwable.safeLogType()}"
                    )
                }
        }
        return Outcome(
            result = terminalResult,
            entrySurfaceGuard = entrySurfaceGuard,
            completedRequest = completedRequest.takeIf { committed },
            response = response.takeIf { committed },
            shouldUpdateHost = committed,
        )
    }

    private fun acceptEvent(
        session: AgentRuntimeSession,
        event: AgentEvent,
        archivedEvents: MutableList<AgentEvent>?,
        entrySurfaceGuard: EntrySurfaceGuard?,
        checkpointRecorder: AgentRunCheckpointRecorder?,
    ) {
        checkpointRecorder?.accept(event)
        if (!session.emit(event)) return
        if (event !is AgentEvent.GuiControlChanged) archivedEvents?.add(event)
        if (event is AgentEvent.ModelRetryScheduled) {
            AndroidAgentLogger.warn("Agent runtime event: ${event.toLogLine()}")
        } else if (event !is AgentEvent.AssistantBlockDelta) {
            AndroidAgentLogger.debug { "Agent runtime event: ${event.toLogLine()}" }
        }
        runCatching { onAcceptedEvent(event, entrySurfaceGuard) }
            .onFailure { throwable ->
                AndroidAgentLogger.warnThrottled("runtime_event_projection_failed") {
                    "Agent runtime event projection failed: type=${throwable.safeLogType()}"
                }
            }
    }
}
