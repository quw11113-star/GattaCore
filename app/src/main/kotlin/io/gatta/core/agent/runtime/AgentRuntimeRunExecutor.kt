package io.gatta.core.agent.runtime

import android.content.Context
import io.gatta.core.agent.accessibility.AgentAccessibilityKeeper
import io.gatta.core.agent.browser.BrowserSessionRegistry
import io.gatta.core.agent.memory.ConversationMemoryPins
import io.gatta.core.agent.model.AgentConversationCodec
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentModelExecutionException
import io.gatta.core.agent.model.AgentModelFailure
import io.gatta.core.agent.overlay.AgentOverlayVisibilityPolicy
import io.gatta.core.agent.prompt.PromptPreprocessChain
import io.gatta.core.agent.roleplay.CharacterMemoryTools
import io.gatta.core.agent.roleplay.RoleplayRunContext
import io.gatta.core.agent.subagent.BoundSubagentExecutionEnvironmentFactory
import io.gatta.core.agent.subagent.BorrowedSubagentToolExecutorFactory
import io.gatta.core.agent.subagent.ParentBoundSubagentRunScope
import io.gatta.core.agent.subagent.SubagentExecutionEnvironment
import io.gatta.core.agent.subagent.SubagentExecutor
import io.gatta.core.agent.tool.AgentToolCapabilities
import io.gatta.core.agent.tool.AgentToolRequirements
import io.gatta.core.agent.tool.ConversationHistoryTool
import io.gatta.core.agent.tool.PendingSkillConflictCapabilityParser
import io.gatta.core.agent.tool.ToolExecutionDecision
import io.gatta.core.agent.voice.GattaAssistantOverlayService
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.core.safeLogType
import io.gatta.core.data.db.GattaDatabase
import io.gatta.core.data.repository.AgentMemoryRepository
import io.gatta.core.data.repository.RuntimeConfigRepository
import kotlinx.coroutines.runBlocking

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
            // 会话 id 先解析出来：技能与记忆的按会话开关要拿它去查。
            val uiPayload = request.handoff
                ?.takeIf { it.source == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE }
                ?.let { AgentUiHandoffPayload.from(it.payload) }
            val conversationId = uiPayload?.conversationId
                ?.takeIf { it.isNotBlank() }
            memoryConversationId = conversationId

            val assembledContext = AgentToolEnvironmentFactory.assembleContext(
                context = appContext,
                conversationId = conversationId,
                contextWindow = contextWindow,
                logPrefix = "agent",
            )
            val skillContext = assembledContext.skillContext
            val memoryEnabled = assembledContext.memoryEnabled
            val memoryContext = assembledContext.memoryContext
            val mcpTools = assembledContext.mcpTools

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
            val browserKey = AgentConversationIdentity.fromHandoff(request.handoff, request.runId)
            browserBinding = BrowserSessionRegistry.acquireRun(browserKey, request.runId)
            guiRun = guiControl.openRun(request.runId, runController) { status ->
                acceptEvent(
                    session, AgentEvent.GuiControlChanged(status), archivedEvents,
                    entrySurfaceGuard, checkpointRecorder,
                )
            }
            val assembledTools = AgentToolEnvironmentFactory.createToolExecutor(
                context = appContext,
                assembled = assembledContext,
                permissionsProvider = currentPermissions,
                browserRunId = request.runId,
                browserSession = BrowserSessionRegistry.get(browserKey),
                memoryWritable = roleplayContext == null,
                browserToolsAllowed = { request.config.browserTools && currentPermissions().browserTools },
                terminalToolsAllowed = { request.config.terminalTools && currentPermissions().terminalTools },
                deviceDirectToolsAllowed = { request.config.deviceDirectTools && currentPermissions().deviceDirectTools },
                deviceSensitiveReadToolsAllowed = {
                    request.config.deviceSensitiveReadTools && currentPermissions().deviceSensitiveReadTools
                },
                deviceSensitiveActionToolsAllowed = {
                    request.config.deviceSensitiveActionTools && currentPermissions().deviceSensitiveActionTools
                },
                guiControl = guiRun,
                runController = runController,
                screenshotExcludedPackages = { entrySurfaceGuard?.consumeScreenshotExcludedPackages().orEmpty() },
                beforeToolExecution = { toolName ->
                    val requiresAccessibility = AgentToolRequirements.requiresAccessibility(toolName)
                    if (!requiresAccessibility && !AgentOverlayVisibilityPolicy.requiresEntrySurfaceDismissal(toolName)) {
                        ToolExecutionDecision.Allow
                    } else {
                        val accessibility = if (requiresAccessibility) {
                            AgentAccessibilityKeeper.ensureEnabledForGuiOperation(appContext)
                        } else null
                        when {
                            accessibility != null && !accessibility.available ->
                                ToolExecutionDecision.Reject(accessibility.code, accessibility.message)
                            entrySurfaceGuard?.dismissOnce() == false ->
                                ToolExecutionDecision.Reject(
                                    code = "ENTRY_SURFACE_NOT_READY",
                                    message = "入口窗口关闭未完成；本次工具未执行，请勿在当前任务中重复调用",
                                )
                            else -> ToolExecutionDecision.Allow
                        }
                    }
                },
                pendingSkillConflict = pendingSkillConflict,
            )
            val executor = assembledTools.localTools
            val routingExecutor = assembledTools.routingExecutor
            toolExecutor = routingExecutor
            toolsBinding = runController.register(routingExecutor::close)
            timing.preparationFinished(skillContext.installedSkills.size)
            val parentConversationId = conversationId?.let { id ->
                runCatching { runBlocking { GattaDatabase.get(appContext).conversationDao().parentConversationId(id) } }.getOrNull()
            }
            val currentHandoffDepth = conversationId?.let { id ->
                runCatching { runBlocking { GattaDatabase.get(appContext).conversationDao().handoffDepth(id) } }.getOrNull()
            } ?: 0
            val historyTool = conversationId?.let { id ->
                val parentLoader: (() -> List<AgentModelClient.ConversationMessage>)? = parentConversationId?.let { pid ->
                    {
                        val checkpoint = runBlocking { GattaDatabase.get(appContext).conversationDao().contextCheckpoint(pid) }
                        AgentConversationCodec.decodeTranscript(checkpoint?.journalJson)
                            .ifEmpty { AgentConversationCodec.decodeTranscript(checkpoint?.historyJson) }
                    }
                }
                ConversationHistoryTool(
                    loader = {
                        val checkpoint = runBlocking { GattaDatabase.get(appContext).conversationDao().contextCheckpoint(id) }
                        val journal = AgentConversationCodec.decodeTranscript(checkpoint?.journalJson)
                            .ifEmpty { AgentConversationCodec.decodeTranscript(checkpoint?.historyJson) }
                        journal + session.transcript
                    },
                    parentLoader = parentLoader,
                )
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
            val handoffMode = io.gatta.core.config.Prefs.handoffMode()
            val handoffMaxDepth = io.gatta.core.config.Prefs.handoffMaxDepth()
            val handoffEnabled = conversationId != null &&
                request.operation == AgentRuntimeWire.OP_CHAT &&
                roleplayContext == null &&
                activeGroupMode == null &&
                !request.config.limitedTools &&
                handoffMode != io.gatta.core.agent.handoff.HandoffMode.OFF
            val handoffCapture = if (handoffEnabled) io.gatta.core.agent.handoff.SessionHandoffCapture() else null
            val handoffTool = if (handoffEnabled && conversationId != null && handoffCapture != null) {
                io.gatta.core.agent.handoff.SessionHandoffTool(
                    conversationId = conversationId,
                    currentDepth = currentHandoffDepth,
                    modeProvider = { io.gatta.core.config.Prefs.handoffMode() },
                    maxAutoDepthProvider = { io.gatta.core.config.Prefs.handoffMaxDepth() },
                    hasSubstantialProgress = { request.history.size >= 4 || session.transcript.size >= 2 },
                    pcSnapshotProvider = { capturePcSnapshotForHandoff() },
                    capture = handoffCapture,
                )
            } else null
            val healthMonitor = if (handoffEnabled) {
                io.gatta.core.agent.model.ContextHealthMonitor(
                    enabled = true,
                    effectiveContextWindow = request.config.knownContextWindow ?: 200_000,
                    clearTokensOverride = io.gatta.core.config.Prefs.handoffClearTokens(),
                    currentDepth = currentHandoffDepth,
                    maxAutoDepth = handoffMaxDepth,
                )
            } else null
            val runTools = buildMainRunTools(
                mcpTools = mcpTools,
                limitedTools = request.config.limitedTools,
                subagentAllowed = subagentAllowed(),
                hasHistoryTool = historyTool != null,
                activeGroupMode = activeGroupMode,
                hasCharacterMemoryTools = characterMemoryTools != null,
                memoryEnabled = memoryEnabled,
                isRoleplay = roleplayContext != null,
                hasHandoffTool = handoffTool != null,
            )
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
                    capabilitiesProvider = { AgentToolCapabilities.capture(appContext) },
                    onEvent = { ev ->
                        timing.accept(ev)
                        acceptEvent(session, ev, archivedEvents, entrySurfaceGuard, checkpointRecorder)
                    },
                )
            } else null
            val runToolExecutor = MainRunToolDispatcher(
                appContext = appContext,
                request = request,
                conversationId = conversationId,
                browserKey = browserKey,
                runController = runController,
                routingExecutor = routingExecutor,
                subagentAllowed = subagentAllowed,
                subagentExecutor = subagentExecutor,
                historyTool = historyTool,
                characterMemoryTools = characterMemoryTools,
                leadRoomEngine = leadRoomEngine,
                handoffTool = handoffTool,
            )
            val effectivePrompt = composeMainRunPrompt(
                context = appContext,
                request = request,
                browserKey = browserKey,
                activeGroupMode = activeGroupMode,
                isRoleplay = roleplayContext != null,
            )
            val laneDecision = io.gatta.core.agent.model.AgentExecutionLaneRouter.classify(
                userPrompt = request.prompt,
                hasActiveLongTask = io.gatta.core.agent.tool.ToolAuthorizationHub.isGoalLoopActive(conversationId),
                hasImages = request.images.isNotEmpty(),
                isSubagent = false,
            )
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
                        AgentToolCapabilities.capture(appContext)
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
            val (adaptedConfig, adaptedRoleplayContext) = if (request.operation == AgentRuntimeWire.OP_CHAT) {
                io.gatta.core.agent.preset.PromptPresetRuntimeStore.applyForRun(
                    config = request.config,
                    roleplayContext = roleplayContext,
                )
            } else {
                request.config to roleplayContext
            }
            val completedResponse = peerSwarmResponse ?: AgentModelClient.complete(
                config = adaptedConfig,
                sessionId = request.effectiveModelSessionId,
                operationId = request.runId,
                initialUserMessageId = uiPayload?.promptMessageId(request.runId) ?: "user-${request.runId}",
                initialSupplementIndex = uiPayload?.lastSupplementIndex ?: 0,
                roleplayContext = adaptedRoleplayContext,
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
                handoffCapture = handoffCapture,
                healthMonitor = healthMonitor,
                initialLane = laneDecision.lane,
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
                handoffDirectiveJson = completedResponse.handoffDirectiveJson,
            )
        } catch (throwable: Throwable) {
            // 失败时历史是否完整落盘不确定，放弃固定的记忆快照；记忆未变时重新注入的内容逐字节相同。
            ConversationMemoryPins.forget(memoryConversationId)
            cancelled = runController.isCancelled || throwable.hasCancellationInCauseChain()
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
                handoffDirectiveJson = "",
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

    private fun capturePcSnapshotForHandoff(): String {
        if (!io.gatta.core.config.Prefs.isEnabled(io.gatta.core.config.Prefs.Keys.AGENT_PC_CONTROL_TOOLS)) {
            return ""
        }
        return runCatching {
            runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(5_000L) {
                    val settings = io.gatta.core.data.repository.PcControlRepository.settings()
                    if (settings.normalizedBaseUrl().isBlank()) return@withTimeoutOrNull ""
                    val parts = ArrayList<String>()
                    val statusRes = io.gatta.core.agent.pc.PcControlClient.act(
                        settings, "git", """{"git_action":"status"}""",
                    )
                    if (statusRes is io.gatta.core.agent.pc.PcControlClient.Result.Ok) {
                        parts.add("git status: ${statusRes.body.take(800)}")
                    }
                    val diffRes = io.gatta.core.agent.pc.PcControlClient.act(
                        settings, "git", """{"git_action":"diff","stat":true}""",
                    )
                    if (diffRes is io.gatta.core.agent.pc.PcControlClient.Result.Ok) {
                        parts.add("git diff --stat: ${diffRes.body.take(800)}")
                    }
                    val bgRes = io.gatta.core.agent.pc.PcControlClient.bgStatus(settings, tail = 10)
                    if (bgRes is io.gatta.core.agent.pc.PcControlClient.Result.Ok) {
                        parts.add("bg_status: ${bgRes.body.take(600)}")
                    }
                    parts.joinToString("\n").take(2_500)
                }.orEmpty()
            }
        }.getOrDefault("")
    }
}
