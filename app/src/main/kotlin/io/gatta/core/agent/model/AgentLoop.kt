package io.gatta.core.agent.model

import io.gatta.core.agent.runtime.AgentEvent
import io.gatta.core.agent.runtime.AgentRunController
import io.gatta.core.agent.roleplay.RoleplayRunContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 单次 Agent run 的纯编排循环。
 *
 * 一次 assistant 响应及其完整工具批次构成一个 turn；
 * steering 只在 turn 结束后注入，不能用取消网络或关闭工具资源来模拟。
 * 可选的批次上限只在完整工具回执写入后生效，不中断批内动作。
 */
internal class AgentLoop(
    private val config: AgentModelClient.ModelConfig,
    private val messages: JSONArray,
    private val tools: JSONArray,
    private val provider: AgentProviderClient,
    private val toolExecutor: AgentModelClient.ToolExecutor,
    private val runController: AgentRunController,
    private val traceFormatter: AgentTraceFormatter,
    private val onEvent: (AgentEvent) -> Unit,
    private val prepareToolCall: (AgentModelClient.ToolCall) -> io.gatta.core.hook.HookToolBridge.Decision = {
        io.gatta.core.hook.HookToolBridge.Decision(it.argumentsJson)
    },
    private val toolsForRound: (() -> JSONArray)? = null,
    /** 目录层兜底：模型直接调了未解锁组的工具时就地解锁，避免整轮空转。 */
    private val toolGroupUnlocker: ((String) -> Boolean)? = null,
    /** 目录里没有这个工具时，先问这里是不是「档位不够」被投影掉的。 */
    private val toolDenial: ((String, JSONObject) -> String?)? = null,
    private val modelRetry: AgentModelRetry = AgentModelRetry(),
    private val sessionId: String = java.util.UUID.randomUUID().toString(),
    private val transcript: JSONArray = JSONArray(),
    private val systemCount: Int = 0,
    private val operationId: String = sessionId,
    private val onContextSnapshot: (AgentContextSnapshot) -> Unit = {},
    private val onTranscript: (List<AgentModelClient.ConversationMessage>) -> Unit = {},
    private val onTaskStage: (AgentTaskStage) -> Unit = {},
    private val nowNanos: () -> Long = System::nanoTime,
    private val purpose: ProviderRequestPurpose = ProviderRequestPurpose.CHAT,
    private val roleplayContext: RoleplayRunContext? = null,
    initialSupplementIndex: Int = 0,
    private val waitBeforeToolRetry: (AgentRunController, Long) -> Unit = { controller, delay ->
        controller.awaitRetryDelay(delay)
    },
    private val handoffCapture: io.gatta.core.agent.handoff.SessionHandoffCapture? = null,
    private val healthMonitor: ContextHealthMonitor? = null,
    private val initialLane: ExecutionLane = ExecutionLane.STANDARD,
    private val pinnedState: PinnedWorkingState = PinnedWorkingState(),
) {
    data class Result(
        val content: String,
        val reasoningContent: String,
        val sensitiveToolCallIds: Set<String>,
        val handoffDirectiveJson: String = "",
    )

    private var availableToolNames = emptySet<String>()
    private val accumulatedReasoning = StringBuilder()
    private val sensitiveToolCallIds = linkedSetOf<String>()
    private val resultPages = AgentToolResultPages()
    private val rootCauseGuard = AgentRootCauseGuard()
    private val batchExecutor = AgentToolBatchExecutor(
        toolExecutor = toolExecutor,
        runController = runController,
        traceFormatter = traceFormatter,
        onEvent = onEvent,
        prepareToolCall = prepareToolCall,
        toolGroupUnlocker = toolGroupUnlocker,
        toolDenial = toolDenial,
        resultPages = resultPages,
        rootCauseGuard = rootCauseGuard,
        sensitiveToolCallIds = sensitiveToolCallIds,
        availableToolNamesProvider = { availableToolNames },
        nowNanos = nowNanos,
        waitBeforeToolRetry = waitBeforeToolRetry,
    )
    private var pendingToolImageMessage: JSONObject? = null
    private val context = AgentContextSession(
        config, messages, systemCount, operationId, provider, runController,
        { sensitiveToolCallIds }, onEvent, onContextSnapshot, { transcript.length() },
        roleplay = roleplayContext != null,
        pinnedState = pinnedState,
    )
    private var supplementIndex = initialSupplementIndex

    fun contextSnapshot(): AgentContextSnapshot? = context.snapshot()

    private fun appendMessage(message: JSONObject) {
        messages.put(message)
        transcript.put(message)
    }

    // 增量 transcript：仅编码新增消息区间，避免长任务后期 O(N^2) 重复全量脱敏与转换。
    private var publishedTranscriptSize = 0
    private var publishedSensitiveCount = 0
    private val cachedTranscriptItems = ArrayList<AgentModelClient.ConversationMessage>()

    private fun publishTranscript() {
        val size = transcript.length()
        // 会话被清空或发生回滚：重置增量游标，回退到全量重建。
        if (size < publishedTranscriptSize) {
            cachedTranscriptItems.clear()
            publishedTranscriptSize = 0
            publishedSensitiveCount = 0
        }
        // 敏感工具集合变化会让已发布旧条目的脱敏状态失效，必须全量重算以保护 Prompt Cache 契约。
        if (sensitiveToolCallIds.size != publishedSensitiveCount) {
            cachedTranscriptItems.clear()
            publishedTranscriptSize = 0
        }
        if (size == publishedTranscriptSize) {
            publishedSensitiveCount = sensitiveToolCallIds.size
            return
        }
        // 仅对新增区间 [publishedTranscriptSize, size) 执行脱敏与编码，再追加到缓存。
        cachedTranscriptItems.addAll(
            AgentConversationCodec.transcript(transcript, publishedTranscriptSize, sensitiveToolCallIds)
        )
        publishedTranscriptSize = size
        publishedSensitiveCount = sensitiveToolCallIds.size
        onTranscript(cachedTranscriptItems.toList())
    }

    fun compactOnly(): Result {
        context.compact(force = true)
        return Result("", "", emptySet())
    }

    fun reasoningSnapshot(): String = accumulatedReasoning.toString().trim()

    fun sensitiveToolCallIdsSnapshot(): Set<String> = sensitiveToolCallIds.toSet()

    fun run(): Result {
        // 整轮耗时：界面上要显示「用了多久 / 每秒多少 token」。
        val runStartedAt = nowNanos()
        val progress = AgentLoopProgress(config.maxCompletedToolBatches)
        var progressHint: String? = null
        var requests = 0
        var localCalls = 0L
        var confirmed = 0L
        var stage: AgentTaskStage? = null
        fun limit(code: String, reason: String): Nothing = throw AgentModelFailure(
            code, false, "已停止本次运行：$reason。已发起 $requests 次模型请求，已接收 $localCalls 条本地工具调用。" +
                (stage?.let { " ${it.display()}" } ?: "任务未确认完成；请先核对实际状态，不要直接重放动作。"),
        )
        var round = 1
        var precedingTools: JSONArray? = null
        var previousBaseTools: JSONArray? = null
        var previousProjectedTools: JSONArray? = null
        var activeLane = initialLane
        var previousLane: ExecutionLane? = null
        val editedFilesInRun = linkedSetOf<String>()
        var schemaTokens = 0
        // 格式自愈：整个 run 内累计计数，不按轮次重置，避免每轮都重试导致请求量失控。
        var formatRetry = 0
        var formatRetryHint: String? = null

        // 一次 run 对应一次用户输入：在这里观察称呼，只观察一次。
        // 放在循环外，工具调用的后续轮次不会重复计入。

        while (true) {
            runController.throwIfCancelled()
            if (purpose.allowsTools && appendPendingSteeringMessage()) {
                progress.resetSignal()
                progressHint = null
            }

            // 清掉上一轮残留的交互等待计数，从本轮起独立统计。
            runController.drainInteractiveWaitNanos()
            val roundStartedAt = nowNanos()
            var roundInteractiveWaitNanos = 0L
            fun timedOut(): Boolean {
                roundInteractiveWaitNanos += runController.drainInteractiveWaitNanos()
                val effectiveMs = ((nowNanos() - roundStartedAt) - roundInteractiveWaitNanos)
                    .coerceAtLeast(0L) / 1_000_000L
                return effectiveMs >= AgentLoopSafety.ROUND_BUDGET_MS
            }

            // 带签名的工具链沿用发出调用时的请求前缀，工具链完成后再刷新目录。
            val signedResponsePending = SignedToolContext.hasPendingResponse(messages)
            val baseTools = if (signedResponsePending) {
                precedingTools ?: tools
            } else if (purpose.allowsTools) {
                toolsForRound?.invoke() ?: tools
            } else {
                JSONArray()
            }
            precedingTools = baseTools
            val roundTools = if (baseTools === previousBaseTools && activeLane == previousLane) {
                checkNotNull(previousProjectedTools)
            } else {
                val laneScopedTools = if (purpose.allowsTools && activeLane == ExecutionLane.FAST) {
                    AgentExecutionLaneRouter.filterToolsForFastLane(baseTools)
                } else baseTools
                val projected = if (purpose.allowsTools && config.toolResultPagingCap != 0) resultPages.withSchema(laneScopedTools) else laneScopedTools
                previousBaseTools = baseTools
                previousLane = activeLane
                previousProjectedTools = projected
                schemaTokens = AgentContextBudget.estimateText(projected.toString())
                availableToolNames = (0 until projected.length()).mapNotNullTo(mutableSetOf()) { index ->
                    projected.optJSONObject(index)?.optJSONObject("function")?.optString("name")
                }
                projected
            }
            publishTranscript()
            // 纠正提示只挂在本次请求上：必须复制数组，不能往 messages 本身追加，否则会污染持久历史。
            // 溢出补救会改写 messages，所以请求体要能按当时的 messages 重新生成。
            fun buildRequestMessages(includeHealthHint: Boolean = true): JSONArray {
                val projectedMessages = AssistantScreenContextProjection.project(
                    roleplayContext?.projectMessages(messages) ?: messages,
                )
                // Prompt Cache 保护：stageHint、progressHint 与 rootCauseGuard 提示全部附着到尾部工具回执，
                // 避免每 4 批改写顶层 system prompt 击穿四大 Provider 的前缀缓存；
                // 仅在没有可附着的尾部 JSON 工具回执时回退到 system 提示。
                val stageHint = stage?.takeIf {
                    it.batches >= 4 && (round - it.round > 1 || it.batches % 4 == 0)
                }?.display()
                val healthHint = if (!includeHealthHint || config.limitedTools || signedResponsePending || !purpose.allowsTools) null else {
                    healthMonitor?.evaluateHint(round, AgentContextBudget.estimate(projectedMessages, systemCount))
                }
                val tailHint = if (config.limitedTools || signedResponsePending) null else listOfNotNull(
                    stageHint,
                    progressHint,
                    rootCauseGuard.pendingHint(),
                    healthHint,
                ).joinToString("\n").ifBlank { null }
                val tailInjected = if (tailHint != null && formatRetryHint == null) {
                    AgentLoopPromptProjection.injectRuntimeHintOnTrailingToolResult(
                        projectedMessages, systemCount, sensitiveToolCallIds, tailHint,
                    )
                } else null
                val systemHint = if (config.limitedTools || signedResponsePending) null
                else formatRetryHint ?: (if (tailInjected == null) tailHint else null)
                val baseProjected = tailInjected ?: projectedMessages
                return systemHint?.let {
                    AgentLoopPromptProjection.prependSystemHint(baseProjected, it)
                } ?: baseProjected.let { raw ->
                    if (!config.limitedTools) return@let raw
                    AgentLoopPromptProjection.stripSystemMessagesForLimitedTools(raw)
                }
            }
            var requestMessages = buildRequestMessages(includeHealthHint = false)
            val compactedThisRound = purpose.allowsTools &&
                context.compact(schemaTokens = schemaTokens, requestMessages = requestMessages)
            if (compactedThisRound || healthMonitor != null) {
                requestMessages = buildRequestMessages(includeHealthHint = true)
            }
            var hostedToolStarted = false
            var overflowRecovered = false
            var roundInputTokens: Int? = null
            val reasoningLengthBeforeRound = accumulatedReasoning.length
            val runAttempt: () -> AgentModelRetry.Result = {
                modelRetry.complete(
                    initialRound = round,
                    request = ProviderRequest(config, requestMessages, roundTools, sessionId, purpose),
                    provider = provider,
                    controller = runController,
                    onEvent = { event ->
                        if (event is AgentEvent.RoundStarted) {
                            if (timedOut()) limit("AGENT_ROUND_TIME_LIMIT", "达到单轮时间预算")
                            if (requests >= AgentLoopSafety.MAX_MODEL_REQUESTS) limit("AGENT_MODEL_REQUEST_LIMIT", "达到模型请求上限")
                            requests++
                            roundInputTokens = null
                        }
                        onEvent(event)
                    },
                    onProviderEvent = { attemptRound, providerEvent ->
                        if (!purpose.allowsTools && (providerEvent is ProviderEvent.HostedToolStarted ||
                                providerEvent is ProviderEvent.SearchSuggestions ||
                                providerEvent is ProviderEvent.BlockStart && providerEvent.kind == AssistantBlockKind.TOOL_CALL)) {
                            throw AgentModelFailure("REPLY_REWRITE_TOOL_CALL", false, "改写回复时模型请求了工具，已停止；原回复未改变。")
                        }
                        if (providerEvent is ProviderEvent.HostedToolStarted) hostedToolStarted = true
                        if (providerEvent is ProviderEvent.Usage) {
                            roundInputTokens = providerEvent.contextInputTokens ?: roundInputTokens
                        }
                        if (providerEvent is ProviderEvent.BlockDelta &&
                            providerEvent.kind == AssistantBlockKind.THINKING
                        ) {
                            accumulatedReasoning.append(providerEvent.delta)
                        }
                        providerEvent.toAgentEvent(attemptRound)?.let(onEvent)
                    },
                    discardAttemptReasoning = { accumulatedReasoning.setLength(reasoningLengthBeforeRound) },
                ).also { response ->
                    rejectContentFilter(response.response)
                    if (purpose == ProviderRequestPurpose.CHAT) validateChatResponse(response.response)
                }
            }
            var overflowRecorded = false
            val completedRound = try {
                try {
                    runAttempt()
                } catch (failure: AgentModelFailure) {
                    // 服务端明确拒收体积：本地压缩后重发一次。已触发托管工具的请求不能重放。
                    val recoverable = failure.code == AgentModelFailure.CONTEXT_OVERFLOW &&
                        purpose.allowsTools && !hostedToolStarted && !overflowRecovered
                    if (!recoverable) throw failure
                    overflowRecovered = true
                    overflowRecorded = true
                    context.recordOverflow(schemaTokens)
                    if (!context.compactAfterOverflow()) throw failure
                    overflowRecorded = false
                    accumulatedReasoning.setLength(reasoningLengthBeforeRound)
                    requestMessages = buildRequestMessages(includeHealthHint = false)
                    roundInputTokens = null
                    runAttempt()
                }
            } catch (failure: AgentModelFailure) {
                // 服务端拒绝的是一次真实超窗请求：把实测体积记下来，同模型下次提前压缩。
                if (failure.code == AgentModelFailure.CONTEXT_OVERFLOW && !overflowRecorded) {
                    context.recordOverflow(schemaTokens)
                }
                throw failure
            } finally {
                // 同一回合的重试仍需原始观察；整个回合结束后才移除截图。
                discardPendingToolImageMessage()
            }
            context.observeInputTokens(roundInputTokens)
            round = completedRound.round
            val providerResponse = completedRound.response
            formatRetryHint = null

            runController.throwIfCancelled()
            val assistantMessage = providerResponse.assistantMessage
            val rawContent = assistantMessage.optString("content")
            val parsedToolCalls = AgentConversationCodec.parseToolCalls(assistantMessage)
            // 只认强信号：特殊 token 分隔符、错位闭合标签、转义残留、带本轮真实工具名的 invoke。
            val brokenToolCallFormat = parsedToolCalls.isEmpty() &&
                purpose.allowsTools &&
                ToolCallTextNormalizer.isBroken(rawContent, availableToolNames)
            if (brokenToolCallFormat && !signedResponsePending && formatRetry < MAX_FORMAT_RETRY) {
                // 工具调用落到正文：不写历史、不执行、不结束，递增轮次并带纠正提示重来一次，避免事件 ID 碰撞。
                formatRetry += 1
                formatRetryHint = FORMAT_RETRY_HINT
                round += 1
                continue
            }
            progressHint = null
            if (brokenToolCallFormat) {
                // 重试用尽：只剥离残标签，避免坏格式再次进入历史，污染后续每一轮请求。
                assistantMessage.put("content", ToolCallTextNormalizer.strip(rawContent))
            }
            val toolCalls = parsedToolCalls
            if (!purpose.allowsTools && toolCalls.isNotEmpty()) {
                throw AgentModelFailure("REPLY_REWRITE_TOOL_CALL", false, "改写回复时模型请求了工具，已停止；原回复未改变。")
            }
            if (purpose == ProviderRequestPurpose.REPLY_REWRITE && providerResponse.stopReason != AssistantStopReason.END_TURN) {
                throw AgentModelFailure("REPLY_REWRITE_INCOMPLETE", false, "模型未返回完整的改写回复；原回复未改变。")
            }
            val assistantReasoning = assistantMessage.optString("reasoning_content")
            if (
                assistantReasoning.isNotBlank() &&
                accumulatedReasoning.length == reasoningLengthBeforeRound
            ) {
                accumulatedReasoning.append(assistantReasoning)
            }

            appendMessage(
                AgentConversationCodec.assistantHistoryMessage(
                    source = assistantMessage,
                    toolCalls = toolCalls,
                ).put("_gatta_message_id", "assistant-$operationId-$round")
            )
            onEvent(
                AgentEvent.AssistantReceived(
                    round = round,
                    contentChars = assistantMessage.optString("content").length,
                    reasoningContent = assistantReasoning,
                    toolNames = toolCalls.map { it.name },
                )
            )

            if (toolCalls.isNotEmpty()) {
                val overCalls = localCalls + toolCalls.size > AgentLoopSafety.MAX_LOCAL_CALLS
                val outcomes = if (overCalls) toolCalls.map { call ->
                    batchExecutor.rejectedToolOutcome(round, call, "AGENT_TOOL_CALL_LIMIT", "本批超过本地工具调用预算，未执行。")
                } else {
                    localCalls += toolCalls.size
                    batchExecutor.executeToolBatch(round, toolCalls, providerResponse.stopReason, ::timedOut)
                }
                outcomes.forEach { outcome ->
                    val guided = batchExecutor.withFailureGuidance(outcome)
                    val result = rootCauseGuard.inspectAndAnnotate(outcome.call, outcome.executedArgs, guided)
                    if (outcome.call.name == "edit_file" || outcome.call.name == "write_file") {
                        val parsedResult = AgentToolRetryPolicy.parse(result.content)
                        if (parsedResult?.opt("ok") == true) {
                            val editedPath = runCatching {
                                JSONObject(outcome.executedArgs.ifBlank { "{}" }).optString("path")
                            }.getOrDefault("").trim()
                            if (editedPath.isNotEmpty()) {
                                editedFilesInRun += editedPath
                                pinnedState.recordModifiedFile(editedPath, outcome.call.name)
                            }
                        }
                    }
                    val original = AgentConversationCodec.toolResultMessage(outcome.call, result)
                    val preview = if (!result.sensitive && outcome.call.id !in sensitiveToolCallIds &&
                        result.images.isEmpty() && AgentToolResultPages.NAME in availableToolNames
                    ) {
                        resultPages.preview(outcome.call.name, result.content, context.effectiveContextWindow, config.toolResultPagingCap, arguments = runCatching { JSONObject(outcome.executedArgs.ifBlank { "{}" }) }.getOrNull())
                    } else null
                    if (preview == null) appendMessage(original) else {
                        messages.put(AgentConversationCodec.toolResultMessage(outcome.call, result.copy(content = preview)))
                        transcript.put(original)
                    }
                }
                publishTranscript()
                val fingerprint = if (providerResponse.stopReason == AssistantStopReason.TOOL_USE &&
                    outcomes.size <= 32 && outcomes.none {
                        it.result.sensitive || it.call.id in sensitiveToolCallIds || it.result.images.isNotEmpty()
                    }
                ) {
                    AgentLoopProgress.fingerprint(outcomes.map {
                        Triple(it.call.name, it.call.argumentsJson, it.result.content)
                    })
                } else null
                // 只对可判定的全失败批次计数；混合成功、不可判定或敏感回执不触发停机。
                val entirelyFailed = providerResponse.stopReason == AssistantStopReason.TOOL_USE &&
                    outcomes.isNotEmpty() && outcomes.all(batchExecutor::countsTowardsFailureLimit)
                val observation = progress.recordBatch(outcomes.size, fingerprint, entirelyFailed)
                val failedInBatch = outcomes.count(batchExecutor::countsTowardsFailureLimit)
                healthMonitor?.recordBatchOutcome(failedInBatch, outcomes.size)
                val handoffDirective = handoffCapture?.consume()
                if (handoffDirective != null) {
                    publishTranscript()
                    val summary = handoffDirective.brief.toUserFacingSummary(handoffDirective.autoStart)
                    onEvent(
                        AgentEvent.RunFinished(
                            round = round,
                            contentChars = summary.length,
                            elapsedMs = (nowNanos() - runStartedAt) / 1_000_000L,
                        ),
                    )
                    return Result(
                        content = summary,
                        reasoningContent = reasoningSnapshot(),
                        sensitiveToolCallIds = sensitiveToolCallIds.toSet(),
                        handoffDirectiveJson = handoffDirective.encode(),
                    )
                }
                if (providerResponse.stopReason == AssistantStopReason.TOOL_USE && !overCalls) {
                    confirmed += outcomes.count { outcome ->
                        !outcome.result.sensitive && outcome.call.id !in sensitiveToolCallIds &&
                            AgentToolRetryPolicy.parse(outcome.result.content)?.let {
                                it.opt("ok") == true && !AgentToolRetryPolicy.isFailure(outcome.call.name, it)
                            } == true
                    }
                    stage = AgentTaskStage(round, observation.completedBatches, observation.recordedResults, confirmed)
                        .also(onTaskStage)
                }
                if (overCalls) limit("AGENT_TOOL_CALL_LIMIT", "达到本地工具调用上限，本批未执行")
                // 只有确实有调用因超时未执行时才中断；耗时工具刚跑完不应被误判。
                val hadTimedOutSkip = outcomes.any { it.result.content.contains("AGENT_ROUND_TIME_LIMIT") }
                if (hadTimedOutSkip) limit("AGENT_ROUND_TIME_LIMIT", "达到单轮时间预算，未开始的调用不再执行")
                if (observation.limitReached) {
                    runController.throwIfCancelled()
                    throw AgentModelFailure(
                        "AGENT_TOOL_BATCH_LIMIT", false,
                        "已停止本次运行：达到工具批次上限。已记录 ${observation.completedBatches} 批、" +
                            "${observation.recordedResults} 条工具回执；最后一批 ${outcomes.size} 条回执。" +
                            "任务未确认完成；继续前请先核对已有回执，不要重放动作。",
                    )
                }
                if (observation.failureLimitReached) {
                    runController.throwIfCancelled()
                    if (appendPendingSteeringMessage()) {
                        progress.resetSignal()
                    } else {
                        throw AgentModelFailure(
                            "AGENT_CONSECUTIVE_TOOL_FAILURE_LIMIT", false,
                            "已停止本次运行：连续 ${observation.consecutiveFailedBatches} 批工具调用均失败或结果未确认。" +
                                "共记录 ${observation.completedBatches} 批、${observation.recordedResults} 条工具回执，" +
                                "最后一批 ${outcomes.size} 条。任务未确认完成；请先核对已有回执及实际状态，不要直接重放动作。",
                        )
                    }
                } else if (observation.escalated) {
                    progressHint = if (observation.alternating) {
                        "检测到连续交替震荡（A-B-A-B-A-B 循环），当前策略未产生新进展。" +
                            "请立即停止重复当前两步，改用其他诊断手段获取新证据，或直接向用户说明阻塞原因。"
                    } else {
                        "工具调用已连续多次返回完全相同的结果且无新进展。" +
                            "请立即停止重复当前动作，换用其他工具路径或直接总结已确认事实与缺失条件。"
                    }
                } else if (observation.repeated) {
                    progressHint = "最近连续三个工具批次的调用参数和回执一致。" +
                        "请先总结已确认事实和阻塞点，改用能取得新证据的下一步；若已无法推进，说明缺什么。"
                }
                appendToolImages(round, outcomes)
                publishTranscript()
                activeLane = AgentExecutionLaneRouter.shouldEscalate(
                    current = activeLane,
                    completedRounds = round,
                    editedFilesCount = editedFilesInRun.size,
                    toolCallsCount = localCalls.toInt(),
                )
                round += 1
                continue
            }

            progress.resetSignal()
            publishTranscript()

            // assistant 已自然结束时再检查 steering。这样补充消息不会丢掉刚完成的回答。
            if (purpose.allowsTools && appendPendingSteeringOrSeal()) {
                round += 1
                continue
            }

            val content = assistantMessage.optString("content").trim()
            if (content.isBlank() || content == "null") {
                val finishReason = assistantMessage.optString("finish_reason")
                if (brokenToolCallFormat) {
                    error("模型输出格式损坏：工具调用落在正文，已剥离但未恢复成有效调用（第 $round 轮，finish_reason=${finishReason.ifBlank { "unknown" }}）")
                }
                error("模型接口第 $round 轮返回为空${finishReason.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()}")
            }

            publishTranscript()
            if (purpose.allowsTools) context.compact(final = true, schemaTokens = schemaTokens)
            onEvent(
                AgentEvent.RunFinished(
                    round = round,
                    contentChars = content.length,
                    elapsedMs = (nowNanos() - runStartedAt) / 1_000_000L,
                ),
            )
            return Result(
                content = content,
                reasoningContent = reasoningSnapshot(),
                sensitiveToolCallIds = sensitiveToolCallIds.toSet(),
            )
        }
    }

    /**
     * 拒答或过滤会在流中途截断回复，半截正文、思考块和工具调用都不能进入上下文：
     * 带着被截断的签名块继续请求会被上游判定为改动了 thinking 块，同一会话随后每轮都会 400。
     * 因此不写入 history、不执行工具，直接结束本次运行，由用户改写请求或换模型。
     */
    private fun rejectContentFilter(response: ProviderResponse) {
        if (response.stopReason != AssistantStopReason.CONTENT_FILTER) return
        val explanation = response.assistantMessage.optJSONObject("stop_details")
            ?.let { details -> details.optString("explanation").takeUnless { details.isNull("explanation") } }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        throw AgentModelFailure(
            "MODEL_CONTENT_FILTER",
            false,
            buildString {
                append("模型服务商拦截了本次回复，未完成的内容已丢弃。")
                explanation?.let { append("服务商说明：").append(it) }
                append("请修改或删除触发拦截的请求后重试，或换用其他模型。")
            },
        )
    }

    private fun validateChatResponse(response: ProviderResponse) {
        val message = response.assistantMessage
        if (AgentConversationCodec.parseToolCalls(message).isNotEmpty()) return
        val content = message.optString("content").trim()
        if (content.isNotBlank() && content != "null") return
        throw when (response.stopReason) {
            AssistantStopReason.OUTPUT_LIMIT ->
                AgentModelFailure("MODEL_OUTPUT_LIMIT", false, "模型输出额度已耗尽但未生成正文，请检查输出上限或降低思考强度。")
            else -> AgentModelFailure("MODEL_EMPTY_RESPONSE", false, "模型未返回正文或工具调用，请检查服务商状态。")
        }
    }

    private fun appendPendingSteeringMessage(): Boolean {
        val entry = runController.pollSteeringEntry() ?: return false
        return applySteeringEntry(entry)
    }

    private fun appendPendingSteeringOrSeal(): Boolean {
        val entry = runController.pollSteeringEntryOrSeal() ?: return false
        return applySteeringEntry(entry)
    }

    private fun applySteeringEntry(entry: io.gatta.core.agent.runtime.SteeringEntry): Boolean {
        val msg = when (entry.source) {
            io.gatta.core.agent.runtime.SteeringSource.USER -> steeringMessage(entry.text)
            io.gatta.core.agent.runtime.SteeringSource.SYSTEM -> systemSteeringMessage(entry.text)
        }
        appendMessage(msg)
        context.userAppended()
        return true
    }

    private fun steeringPrompt(supplement: String): String =
        "用户补充指令：$supplement\n\n请基于当前任务上下文继续执行，不要从头重复已经完成或已经验证过的操作。"

    private fun systemSteeringPrompt(report: String): String =
        "系统异步通知（来自后台子智能体汇报或请示，非用户输入）：\n$report\n\n" +
            "请结合当前任务及时处理：若子智能体汇报已完成，核验其结论与产出文件后推进下一步；" +
            "若包含子智能体向你的请示，你能自行决定就直接用 `subagent(resume_task_id=...)` 回复并续跑，" +
            "确实需要用户拍板则调用 `ask_user_question` 弹出卡片向用户确认。"

    private fun steeringMessage(supplement: String): JSONObject =
        AgentConversationCodec.userTextMessage(steeringPrompt(supplement))
            .put("_gatta_message_id", "user-$operationId-supplement-${++supplementIndex}")

    private fun systemSteeringMessage(report: String): JSONObject =
        AgentConversationCodec.userTextMessage(systemSteeringPrompt(report))
            .put("_gatta_message_id", "sys-steering-$operationId-${++supplementIndex}")

    private fun appendToolImages(
        round: Int,
        outcomes: List<AgentToolBatchExecutor.ToolOutcome>,
    ) {
        // 每个已完成结果立即落盘；图片观察仍统一放在完整工具批次之后。
        val imageOutcomes = outcomes.filter { outcome -> outcome.result.images.isNotEmpty() }
        if (imageOutcomes.isEmpty()) {
            return
        }

        // 工具截图是瞬时观察，不是会话资产。下一次思考消费后立即删除。
        discardPendingToolImageMessage()
        val images = imageOutcomes.flatMap { outcome -> outcome.result.images }
        val toolNames = imageOutcomes
            .map { outcome -> outcome.call.name }
            .distinct()
            .joinToString(", ")
        pendingToolImageMessage = AgentConversationCodec.userMessage(
            text = "Latest observation image(s) returned by tool(s): $toolNames.",
            images = images,
        ).put("_gatta_observation", true).also(messages::put)

        imageOutcomes.forEach { outcome ->
            onEvent(
                AgentEvent.ToolImagesAttached(
                    round = round,
                    toolName = outcome.call.name,
                    imageCount = outcome.result.images.size,
                    imageBytes = outcome.result.images.sumOf { it.bytes },
                )
            )
        }
    }

    private fun discardPendingToolImageMessage() {
        val pending = pendingToolImageMessage ?: return
        pendingToolImageMessage = null
        for (index in messages.length() - 1 downTo 0) {
            if (messages.optJSONObject(index) === pending) {
                messages.remove(index)
                return
            }
        }
    }

    private companion object {
        /** 格式损坏的自愈重试上限：整个 run 内累计，避免单次请求体积翻倍失控。 */
        const val MAX_FORMAT_RETRY = 2

        /** 纠正提示只随当次请求发送，不写入持久会话，防止模型把自己的坏格式当示范。 */
        const val FORMAT_RETRY_HINT =
            "你上一轮的输出格式损坏：工具调用被写成了正文文字，没有生效。请改用工具调用通道重新输出本轮所需的调用，不要在正文里书写任何标签。"
    }
}
