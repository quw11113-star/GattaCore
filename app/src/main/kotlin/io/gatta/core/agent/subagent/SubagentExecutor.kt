package io.gatta.core.agent.subagent

import android.os.SystemClock
import io.gatta.core.agent.memory.AgentMemoryContext
import io.gatta.core.agent.prompt.PromptPreprocessChain
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentModelExecutionException
import io.gatta.core.agent.runtime.AgentEvent
import io.gatta.core.agent.runtime.AgentRunCancelledException
import io.gatta.core.agent.runtime.AgentRunController
import io.gatta.core.agent.runtime.hasCancellationInCauseChain
import io.gatta.core.agent.skill.SkillContext
import io.gatta.core.agent.terminal.TerminalExecutionContext
import io.gatta.core.agent.tool.AgentToolCapabilities
import org.json.JSONArray
import org.json.JSONObject

/**
 * 执行单次 `subagent` 工具调用：管理独立子上下文、过滤工具目录、实时镜像内部步骤，并向父 Agent 返回结构化摘要。
 */
internal fun shouldEnqueueSubagent(scope: SubagentRunScope, isResume: Boolean): Boolean =
    !scope.detached && !isResume

internal class SubagentExecutor(
    private val runScope: SubagentRunScope,
    private val environmentFactory: SubagentExecutionEnvironmentFactory,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    fun execute(
        parentRound: Int,
        toolCall: AgentModelClient.ToolCall,
        artifactRecorder: SubagentArtifactRecorder = SubagentArtifactRecorder(),
        questionRecorder: SubagentQuestionRecorder = SubagentQuestionRecorder(),
    ): AgentModelClient.ToolResult {
        runScope.throwIfCancelled()
        val request = when (val parsed = SubagentExecutionRequest.parse(toolCall.argumentsJson)) {
            is SubagentExecutionRequest.ParseResult.Invalid ->
                return errorResult(parsed.code, parsed.message)
            is SubagentExecutionRequest.ParseResult.Valid -> parsed.request
        }
        val prompt = request.prompt
        val description = request.description
        val resumeId = request.resumeId
        val requestedType = request.requestedType
        val isResume = request.isResume
        if (shouldEnqueueSubagent(runScope, isResume)) {
            val context = io.gatta.core.agent.runtime.AgentAppContext.resolve()
                ?: return errorResult("SUBAGENT_RUNTIME_UNAVAILABLE", "后台任务运行环境不可用")
            return try {
                val task = kotlinx.coroutines.runBlocking {
                    SubagentTaskRuntime.submit(
                        context = context,
                        conversationKey = runScope.conversationKey,
                        parentRunId = runScope.parentRunId,
                        toolCallId = toolCall.id,
                        request = request.copy(
                            requestedType = request.requestedType.ifBlank { SubagentProfile.DEFAULT_TYPE },
                        ),
                    )
                }
                AgentModelClient.ToolResult(
                    content = JSONObject()
                        .put("ok", true)
                        .put("status", "queued")
                        .put("task_id", task.id)
                        .put("subagent_type", task.subagentType)
                        .put("description", task.title)
                        .put("message", "后台子任务已提交；可在任务中心查看进度与结果。")
                        .toString(),
                )
            } catch (failure: Throwable) {
                errorResult("SUBAGENT_TASK_SUBMIT_FAILED", failure.message ?: "无法提交后台子任务")
            }
        }
        val environment = environmentFactory.create { event -> runScope.publishProgress(event) }

        val entry: SubagentSessionStore.Entry
        val priorHistory: List<AgentModelClient.ConversationMessage>
        if (isResume) {
            val existing = SubagentSessionStore.get(runScope.conversationKey, resumeId)
                ?: return errorResult(
                    "SUBAGENT_NOT_FOUND",
                    "未找到可续接的 Subagent：$resumeId（可能已过期或不属于当前会话）",
                )
            if (!existing.running.compareAndSet(false, true)) {
                return errorResult(
                    "SUBAGENT_ALREADY_RUNNING",
                    "Subagent $resumeId 当前正在运行中，无法并发续接",
                )
            }
            entry = existing
            priorHistory = existing.history
        } else {
            val catalog = SubagentProfileCatalog.listAll()
            val customRole = request.customRole
            val customTools = request.customTools
            val profile = SubagentProfile.resolve(
                name = requestedType,
                catalog = catalog,
                customRole = customRole,
                customTools = customTools,
            )
            entry = SubagentSessionStore.create(runScope.conversationKey, profile)
            priorHistory = emptyList()
        }

        val profile = entry.profile
        val subagentId = entry.subagentId
        val childRun = runScope.openChildRun()
        val childController = childRun.controller

        val resolvedConfig = runCatching { environment.configProvider(profile.name) }.getOrElse { throwable ->
            SubagentSessionStore.releaseRunning(runScope.conversationKey, subagentId)
            childRun.close()
            runCatching { environment.close() }
            return errorResult("SUBAGENT_CONFIG_ERROR", throwable.message ?: "无法加载 Subagent 模型配置")
        }
        val modelLabel = resolvedConfig.modelDisplayName.ifBlank { resolvedConfig.model }
        val tracker = StepTracker(
            subagentId = subagentId,
            subagentType = profile.name,
            description = description,
            prompt = prompt,
            model = modelLabel,
            resumed = isResume,
        )

        var lastEmitNanos = 0L
        var latestSnapshotJson: String? = null
        fun publishSnapshot(force: Boolean) {
            val now = nanoTime()
            if (!force && now - lastEmitNanos < PROGRESS_THROTTLE_NANOS) return
            lastEmitNanos = now
            val encoded = tracker.snapshot().encode()
            latestSnapshotJson = encoded
            environment.onProgress(
                AgentEvent.SubagentProgress(
                    round = parentRound,
                    toolCallId = toolCall.id,
                    subagentId = subagentId,
                    subagentType = profile.name,
                    snapshotJson = encoded,
                ),
            )
        }

        publishSnapshot(force = true)

        val toolLease = runCatching { environment.toolExecutorFactory.create() }.getOrElse { error ->
            childRun.close()
            runCatching { environment.close() }
            SubagentSessionStore.releaseRunning(runScope.conversationKey, subagentId)
            return errorResult("SUBAGENT_TOOL_ENVIRONMENT_ERROR", error.message ?: "无法创建子智能体工具环境")
        }
        val childDelegateExecutor = AgentModelClient.ToolExecutor { call ->
            if (call.name == SubagentAskParentTool.TOOL_NAME) {
                SubagentAskParentTool.execute(call.argumentsJson, questionRecorder)
            } else {
                val blocked = io.gatta.core.agent.tool.ToolAuthorizationGuard.interceptIfDangerous(
                    conversationId = runScope.conversationKey,
                    toolName = call.name,
                    argumentsJson = call.argumentsJson,
                    runController = childController,
                    criticalOnly = runScope.detached ||
                        io.gatta.core.agent.tool.ToolAuthorizationHub.isGoalLoopActive(runScope.conversationKey),
                    interactiveUiAvailable = !runScope.detached,
                )
                blocked ?: toolLease.executor.execute(call)
            }
        }
        val childToolExecutor = ProfileRestrictedSubagentToolExecutor(
            profileName = profile.name,
            isToolAllowed = profile::isToolAllowed,
            detached = runScope.detached,
            delegate = childDelegateExecutor,
            checkCancellation = childController::throwIfCancelled,
            onResult = artifactRecorder::record,
        )
        val childAdditionalTools = JSONArray(environment.mcpTools.toString()).apply {
            put(SubagentAskParentTool.schema())
        }

        val subagentConfig = resolvedConfig.copy(
            systemPrompt = profile.buildSystemPrompt(),
            subagentTools = false,
            supportsSearchSuggestions = false,
        )

        return try {
            val response = AgentModelClient.complete(
                config = subagentConfig,
                prompt = prompt,
                toolExecutor = childToolExecutor,
                history = priorHistory,
                runController = childController,
                skillContext = environment.skillContext,
                memoryContext = environment.memoryContext,
                additionalTools = filteredTools(profile, childAdditionalTools, runScope.detached),
                executionContext = environment.executionContext,
                // 子智能体执行的是真实任务，与主对话同等对待：时间注入不应缺席。
                inputPreprocess = PromptPreprocessChain.fromPrefs(),
                capabilitiesProvider = environment.capabilitiesProvider,
                sessionId = "${runScope.conversationKey}-$subagentId",
                operationId = "${toolCall.id}-$subagentId",
                toolFilter = { tools -> filteredTools(profile, tools, runScope.detached) },
                onEvent = { childEvent ->
                    val force = tracker.onChildEvent(childEvent)
                    publishSnapshot(force = force)
                },
            )
            var updatedHistory = priorHistory +
                AgentModelClient.buildUserHistoryMessage(prompt, emptyList()) +
                response.transcript
            var finalReport = response.content.trim()
            val parentQuestionBeforeHandoff = questionRecorder.latest()
            // 子智能体常在工具调用后直接静默收尾（返回空白正文）；若尚未发起 ask_parent 请示，
            // 补发一次禁工具的交接追问（保留原工具目录以兼容历史 tool_use 校验，但在执行层直接拦截）。
            if (finalReport.isEmpty() && parentQuestionBeforeHandoff == null &&
                !runScope.isCancelled && !childController.isCancelled
            ) {
                val finalizeOnlyExecutor = AgentModelClient.ToolExecutor {
                    childController.throwIfCancelled()
                    AgentModelClient.ToolResult(
                        content = JSONObject()
                            .put("ok", false)
                            .put("code", "HANDOFF_FINALIZE")
                            .put("message", "当前是最终交接阶段，禁止继续调用工具，请直接用文字总结任务结论与产出文件路径。")
                            .toString(),
                    )
                }
                val handoffResponse = runCatching {
                    AgentModelClient.complete(
                        config = subagentConfig,
                        prompt = SubagentDelivery.HANDOFF_PROMPT,
                        toolExecutor = finalizeOnlyExecutor,
                        history = updatedHistory,
                        runController = childController,
                        skillContext = environment.skillContext,
                        memoryContext = environment.memoryContext,
                        additionalTools = filteredTools(profile, childAdditionalTools, runScope.detached),
                        executionContext = environment.executionContext,
                        inputPreprocess = PromptPreprocessChain.EMPTY,
                        capabilitiesProvider = environment.capabilitiesProvider,
                        sessionId = "${runScope.conversationKey}-$subagentId",
                        operationId = "${toolCall.id}-$subagentId-handoff",
                        toolFilter = { tools -> filteredTools(profile, tools, runScope.detached) },
                        onEvent = { childEvent ->
                            val force = tracker.onChildEvent(childEvent)
                            publishSnapshot(force = force)
                        },
                    )
                }.getOrNull()
                if (handoffResponse != null) {
                    updatedHistory = updatedHistory +
                        AgentModelClient.buildUserHistoryMessage(SubagentDelivery.HANDOFF_PROMPT, emptyList()) +
                        handoffResponse.transcript
                    finalReport = handoffResponse.content.trim()
                }
            }
            val artifacts = artifactRecorder.snapshot()
            val parentQuestion = questionRecorder.latest()
            if (finalReport.isEmpty()) {
                finalReport = SubagentDelivery.fallbackReport(tracker.partialOutput(), artifacts, parentQuestion)
            }
            val deliverySummary = SubagentDelivery.compose(finalReport, artifacts, parentQuestion)
            SubagentSessionStore.complete(runScope.conversationKey, subagentId, updatedHistory)
            tracker.markCompleted(deliverySummary)
            publishSnapshot(force = true)

            AgentModelClient.ToolResult(
                content = JSONObject()
                    .put("ok", true)
                    .put("subagent_id", subagentId)
                    .put("subagent_type", profile.name)
                    .put("description", description)
                    .put("model", modelLabel)
                    .put("status", SubagentActivitySnapshot.STATUS_COMPLETED)
                    .put("tool_calls", tracker.toolCount())
                    .put("summary", deliverySummary)
                    .put("files", SubagentDelivery.filesJson(artifacts))
                    .put("file_count", artifacts.size)
                    .put("needs_parent_reply", parentQuestion != null)
                    .apply {
                        if (parentQuestion != null) put("parent_question", parentQuestion.toJson())
                    }
                    .put(
                        "resume_hint",
                        if (parentQuestion != null) {
                            "此 Subagent 正在等待你答复请示：请调用 subagent(resume=\"$subagentId\", prompt=\"对请示的答复...\", description=\"$description\") 让它继续执行。"
                        } else {
                            "如需在此 Subagent 已有上下文基础上继续追问或深挖，可调用 subagent(resume=\"$subagentId\", prompt=\"...\", description=\"...\")。"
                        },
                    )
                    .toString(),
                command = latestSnapshotJson,
            )
        } catch (throwable: Throwable) {
            val partial = (throwable as? AgentModelExecutionException)?.let { ex ->
                val partialHistory = priorHistory +
                    AgentModelClient.buildUserHistoryMessage(prompt, emptyList()) +
                    ex.transcript
                SubagentSessionStore.complete(runScope.conversationKey, subagentId, partialHistory)
                tracker.partialOutput()
            } ?: run {
                SubagentSessionStore.releaseRunning(runScope.conversationKey, subagentId)
                tracker.partialOutput()
            }
            val artifacts = artifactRecorder.snapshot()
            val parentQuestion = questionRecorder.latest()
            val partialDelivery = SubagentDelivery.compose(partial, artifacts, parentQuestion)

            val cancelled = runScope.isCancelled ||
                childController.isCancelled ||
                throwable.hasCancellationInCauseChain()
            val errorMessage = if (cancelled) {
                "已停止"
            } else {
                throwable.message ?: throwable.javaClass.simpleName
            }
            if (cancelled) {
                tracker.markCancelled(partialDelivery)
            } else {
                tracker.markFailed(errorMessage, partialDelivery)
            }
            publishSnapshot(force = true)

            if (runScope.isCancelled) {
                throw AgentRunCancelledException()
            }

            AgentModelClient.ToolResult(
                content = JSONObject()
                    .put("ok", false)
                    .put("code", if (cancelled) "SUBAGENT_CANCELLED" else "SUBAGENT_FAILED")
                    .put("subagent_id", subagentId)
                    .put("subagent_type", profile.name)
                    .put("description", description)
                    .put("model", modelLabel)
                    .put(
                        "status",
                        if (cancelled) {
                            SubagentActivitySnapshot.STATUS_CANCELLED
                        } else {
                            SubagentActivitySnapshot.STATUS_FAILED
                        },
                    )
                    .put("message", errorMessage)
                    .put("files", SubagentDelivery.filesJson(artifacts))
                    .put("file_count", artifacts.size)
                    .put("needs_parent_reply", parentQuestion != null)
                    .apply {
                        if (parentQuestion != null) put("parent_question", parentQuestion.toJson())
                        if (partialDelivery.isNotBlank()) put("partial_output", partialDelivery)
                        if (!cancelled) {
                            put(
                                "resume_hint",
                                "可调用 subagent(resume=\"$subagentId\", prompt=\"继续完成未完部分\", description=\"$description\") 恢复执行，或由主 Agent 直接接手。",
                            )
                        }
                    }
                    .toString(),
                command = latestSnapshotJson,
            )
        } finally {
            childRun.close()
            runCatching { toolLease.close() }
            runCatching { environment.close() }
        }
    }

    private fun filteredTools(profile: SubagentProfile, tools: JSONArray, detached: Boolean): JSONArray {
        val profileFiltered = profile.filterTools(tools)
        return if (detached) DetachedSubagentToolPolicy.filterTools(profileFiltered) else profileFiltered
    }

    fun executeProfileManagement(toolCall: AgentModelClient.ToolCall): AgentModelClient.ToolResult {
        runScope.throwIfCancelled()
        val args = runCatching { JSONObject(toolCall.argumentsJson) }.getOrNull()
            ?: return errorResult("INVALID_ARGUMENTS", "subagent_profile 参数必须是合法的 JSON 对象")
        return when (val action = args.optString("action").trim().lowercase()) {
            "list" -> {
                val profiles = SubagentProfileCatalog.listAll()
                val items = JSONArray().also { array ->
                    profiles.forEach { profile ->
                        array.put(
                            JSONObject()
                                .put("name", profile.name)
                                .put("builtin", profile.builtin)
                                .put("description", profile.summary)
                                .put("when_to_use", profile.whenToUse)
                                .put("tool_highlights", JSONArray(profile.toolHighlights)),
                        )
                    }
                }
                AgentModelClient.ToolResult(
                    content = JSONObject()
                        .put("ok", true)
                        .put("action", "list")
                        .put("agents_dir", SubagentProfileCatalog.defaultAgentsDir().absolutePath)
                        .put("profiles", items)
                        .toString(),
                )
            }

            "get" -> {
                val name = args.optString("name").trim().lowercase()
                if (name.isEmpty()) return errorResult("INVALID_ARGUMENTS", "get 需要提供 name")
                val profile = SubagentProfileCatalog.get(name)
                    ?: return errorResult("SUBAGENT_NOT_FOUND", "未找到 Subagent Profile：$name")
                AgentModelClient.ToolResult(
                    content = JSONObject()
                        .put("ok", true)
                        .put("action", "get")
                        .put("name", profile.name)
                        .put("builtin", profile.builtin)
                        .put("description", profile.summary)
                        .put("when_to_use", profile.whenToUse)
                        .put("tool_highlights", JSONArray(profile.toolHighlights))
                        .put("tool_permission_policy", "inherits parent runtime; GUI and recursive subagent tools are denied")
                        .put("prompt", profile.roleInstruction)
                        .apply { profile.filePath?.let { put("file_path", it) } }
                        .toString(),
                )
            }

            "save" -> {
                val name = args.optString("name").trim().lowercase()
                val description = args.optString("description").trim()
                val whenToUse = args.optString("when_to_use").trim()
                val prompt = args.optString("prompt").trim()
                runCatching {
                    SubagentProfileCatalog.saveCustomProfile(
                        name = name,
                        description = description,
                        whenToUse = whenToUse,
                        prompt = prompt,
                    )
                }.fold(
                    onSuccess = { saved ->
                        AgentModelClient.ToolResult(
                            content = JSONObject()
                                .put("ok", true)
                                .put("action", "save")
                                .put("name", saved.name)
                                .put("description", saved.summary)
                                .put("tool_highlights", JSONArray(saved.toolHighlights))
                                .put("file_path", saved.filePath.orEmpty())
                                .put("message", "已保存自定义 Subagent \"${saved.name}\"，现在可直接通过 subagent(subagent_type=\"${saved.name}\", ...) 调用。")
                                .toString(),
                        )
                    },
                    onFailure = { error ->
                        errorResult("SUBAGENT_SAVE_FAILED", error.message ?: "保存自定义 Subagent 失败")
                    },
                )
            }

            "delete" -> {
                val name = args.optString("name").trim().lowercase()
                if (name.isEmpty()) return errorResult("INVALID_ARGUMENTS", "delete 需要提供 name")
                if (name in SubagentProfile.BUILTIN_NAMES) {
                    return errorResult("BUILTIN_SUBAGENT_IMMUTABLE", "内置 Subagent ($name) 不可删除")
                }
                val deleted = SubagentProfileCatalog.deleteCustomProfile(name)
                if (!deleted) {
                    return errorResult("SUBAGENT_NOT_FOUND", "未找到可删除的自定义 Subagent：$name")
                }
                AgentModelClient.ToolResult(
                    content = JSONObject()
                        .put("ok", true)
                        .put("action", "delete")
                        .put("name", name)
                        .toString(),
                )
            }

            else -> errorResult("INVALID_ARGUMENTS", "未知的 action：$action（可选：list, get, save, delete）")
        }
    }

    private fun errorResult(code: String, message: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(
            content = JSONObject()
                .put("ok", false)
                .put("code", code)
                .put("message", message)
                .toString(),
        )

    private class StepTracker(
        private val subagentId: String,
        private val subagentType: String,
        private val description: String,
        private val prompt: String,
        private val model: String,
        private val resumed: Boolean,
    ) {
        private val lock = Any()
        private val steps = mutableListOf<SubagentStepSnapshot>()
        private var status = SubagentActivitySnapshot.STATUS_RUNNING
        private var currentAction = "正在思考…"
        private val roundTexts = linkedMapOf<Int, StringBuilder>()
        private var finalOutput = ""
        private var errorText: String? = null

        fun onChildEvent(event: AgentEvent): Boolean = synchronized(lock) {
            when (event) {
                is AgentEvent.RoundStarted -> {
                    currentAction = if (event.round <= 1) "正在思考…" else "第 ${event.round} 轮思考…"
                    true
                }

                is AgentEvent.AssistantBlockDelta -> when (event.kind) {
                    AgentEvent.AssistantBlockKind.THINKING -> {
                        val stepId = "thinking-${event.round}-${event.index}"
                        val existingIndex = steps.indexOfFirst { it.id == stepId }
                        if (existingIndex >= 0) {
                            val current = steps[existingIndex]
                            steps[existingIndex] = current.copy(
                                detail = (current.detail + event.delta).takeLast(MAX_STEP_DETAIL_CHARS),
                                status = SubagentStepSnapshot.STATUS_RUNNING,
                            )
                        } else {
                            steps += SubagentStepSnapshot(
                                id = stepId,
                                kind = SubagentStepSnapshot.KIND_THINKING,
                                title = "思考",
                                detail = event.delta.takeLast(MAX_STEP_DETAIL_CHARS),
                                status = SubagentStepSnapshot.STATUS_RUNNING,
                            )
                        }
                        currentAction = "正在思考…"
                        false
                    }

                    AgentEvent.AssistantBlockKind.TEXT -> {
                        roundTexts.getOrPut(event.round) { StringBuilder() }.append(event.delta)
                        currentAction = "正在整理汇报…"
                        false
                    }

                    AgentEvent.AssistantBlockKind.TOOL_CALL -> false
                }

                is AgentEvent.AssistantBlockEnd -> when (event.kind) {
                    AgentEvent.AssistantBlockKind.THINKING -> {
                        val stepId = "thinking-${event.round}-${event.index}"
                        val existingIndex = steps.indexOfFirst { it.id == stepId }
                        if (existingIndex >= 0) {
                            val current = steps[existingIndex]
                            steps[existingIndex] = current.copy(
                                detail = (event.replacementContent ?: current.detail)
                                    .trim()
                                    .takeLast(MAX_STEP_DETAIL_CHARS),
                                status = SubagentStepSnapshot.STATUS_SUCCESS,
                            )
                        }
                        true
                    }

                    AgentEvent.AssistantBlockKind.TEXT -> {
                        if (event.replacementContent != null) {
                            roundTexts[event.round] = StringBuilder(event.replacementContent)
                        }
                        true
                    }

                    AgentEvent.AssistantBlockKind.TOOL_CALL -> false
                }

                is AgentEvent.ToolStarted -> {
                    finishRunningThinkingSteps()
                    val stepId = "tool-${event.round}-${event.toolCallId}"
                    val title = event.argsPreview.ifBlank { event.name }
                    val detail = event.command?.trim().orEmpty().take(MAX_STEP_DETAIL_CHARS)
                    if (steps.none { it.id == stepId }) {
                        steps += SubagentStepSnapshot(
                            id = stepId,
                            kind = SubagentStepSnapshot.KIND_TOOL,
                            title = title,
                            detail = detail,
                            status = SubagentStepSnapshot.STATUS_RUNNING,
                            toolName = event.name,
                        )
                    }
                    currentAction = title
                    true
                }

                is AgentEvent.ToolFinished -> {
                    val stepId = "tool-${event.round}-${event.toolCallId}"
                    val existingIndex = steps.indexOfLast { it.id == stepId }
                    val stepStatus = if (event.success == false) {
                        SubagentStepSnapshot.STATUS_FAILED
                    } else {
                        SubagentStepSnapshot.STATUS_SUCCESS
                    }
                    if (existingIndex >= 0) {
                        val current = steps[existingIndex]
                        val combinedDetail = listOfNotNull(
                            current.detail.takeIf { it.isNotBlank() },
                            event.resultSummary.trim().takeIf { it.isNotBlank() },
                        ).joinToString("\n").take(MAX_STEP_DETAIL_CHARS)
                        steps[existingIndex] = current.copy(
                            status = stepStatus,
                            detail = combinedDetail,
                        )
                    }
                    currentAction = "正在分析结果…"
                    true
                }

                else -> false
            }
        }

        fun markCompleted(content: String) = synchronized(lock) {
            finishRunningThinkingSteps()
            status = SubagentActivitySnapshot.STATUS_COMPLETED
            finalOutput = content.trim().take(MAX_OUTPUT_CHARS)
            val tools = toolCount()
            currentAction = if (tools > 0) "完成 · $tools 次工具调用" else "完成"
        }

        fun markFailed(error: String, partial: String) = synchronized(lock) {
            finishAllRunningSteps(SubagentStepSnapshot.STATUS_FAILED)
            status = SubagentActivitySnapshot.STATUS_FAILED
            errorText = error.take(1_000)
            if (partial.isNotBlank()) finalOutput = partial.take(MAX_OUTPUT_CHARS)
            currentAction = error.lineSequence().firstOrNull()?.take(80) ?: "执行失败"
        }

        fun markCancelled(partial: String) = synchronized(lock) {
            finishAllRunningSteps(SubagentStepSnapshot.STATUS_FAILED)
            status = SubagentActivitySnapshot.STATUS_CANCELLED
            errorText = "已停止"
            if (partial.isNotBlank()) finalOutput = partial.take(MAX_OUTPUT_CHARS)
            currentAction = "已停止"
        }

        fun partialOutput(): String = synchronized(lock) {
            if (finalOutput.isNotBlank()) return finalOutput
            roundTexts.values
                .map { it.toString().trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n\n")
                .takeLast(MAX_OUTPUT_CHARS)
        }

        fun toolCount(): Int = synchronized(lock) {
            steps.count { it.kind == SubagentStepSnapshot.KIND_TOOL }
        }

        fun snapshot(): SubagentActivitySnapshot = synchronized(lock) {
            val liveOutput = if (finalOutput.isNotBlank()) {
                finalOutput
            } else {
                roundTexts.values.lastOrNull()?.toString()?.trim().orEmpty().takeLast(MAX_OUTPUT_CHARS)
            }
            SubagentActivitySnapshot(
                subagentId = subagentId,
                subagentType = subagentType,
                description = description,
                prompt = prompt,
                model = model,
                resumed = resumed,
                status = status,
                currentAction = currentAction,
                steps = steps.takeLast(MAX_STEPS),
                output = liveOutput,
                error = errorText,
            )
        }

        private fun finishRunningThinkingSteps() {
            for (index in steps.indices) {
                val step = steps[index]
                if (step.kind == SubagentStepSnapshot.KIND_THINKING &&
                    step.status == SubagentStepSnapshot.STATUS_RUNNING
                ) {
                    steps[index] = step.copy(status = SubagentStepSnapshot.STATUS_SUCCESS)
                }
            }
        }

        private fun finishAllRunningSteps(terminalStatus: String) {
            for (index in steps.indices) {
                val step = steps[index]
                if (step.status == SubagentStepSnapshot.STATUS_RUNNING) {
                    steps[index] = step.copy(status = terminalStatus)
                }
            }
        }
    }

    companion object {
        private const val PROGRESS_THROTTLE_NANOS = 80_000_000L
        private const val MAX_STEP_DETAIL_CHARS = 2_000
        private const val MAX_OUTPUT_CHARS = 12_000
        private const val MAX_STEPS = 48
    }
}
