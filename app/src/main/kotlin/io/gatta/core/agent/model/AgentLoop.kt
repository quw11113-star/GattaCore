package io.gatta.core.agent.model

import io.gatta.core.agent.runtime.AgentEvent
import io.gatta.core.agent.runtime.AgentRunController
import io.gatta.core.agent.roleplay.RoleplayRunContext
import io.gatta.core.agent.subagent.AgentSubagentToolCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import io.gatta.core.core.AndroidAgentLogger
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
) {
    data class Result(
        val content: String,
        val reasoningContent: String,
        val sensitiveToolCallIds: Set<String>,
    )

    private data class ToolOutcome(
        val call: AgentModelClient.ToolCall,
        val result: AgentModelClient.ToolResult,
        val retries: Int = 0,
        val executedArgs: String = call.argumentsJson,
        val durationMs: Long = 0L,
    )

    private var availableToolNames = emptySet<String>()
    private val accumulatedReasoning = StringBuilder()
    private val sensitiveToolCallIds = linkedSetOf<String>()
    private val toolBatchLock = Any()
    private val resultPages = AgentToolResultPages()
    private val rootCauseGuard = AgentRootCauseGuard()
    @Volatile private var guiObservationRequired = false
    private val uncertainWrites = mutableSetOf<String>()
    private val uncertainLargeWrites = mutableSetOf<String>()
    private var pendingToolImageMessage: JSONObject? = null
    private val context = AgentContextSession(
        config, messages, systemCount, operationId, provider, runController,
        { sensitiveToolCallIds }, onEvent, onContextSnapshot, { transcript.length() },
        roleplay = roleplayContext != null,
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

    /**
     * 观察最近一条用户输入，喂给情绪层。
     *
     * 只取文本，不碰工具结果——工具结果的 role 是 tool，不是 user。
     * 任何异常都吞掉：情绪是旁路，不能因为读不懂一句话就打断对话。
     */
    private fun observeLatestUserMessage() {
        if (!io.gatta.core.emotion.EmotionRuntime.isEnabled()) return
        val text = runCatching {
            for (index in messages.length() - 1 downTo systemCount) {
                val message = messages.optJSONObject(index) ?: continue
                if (message.optString("role") != "user") continue
                if (message.optBoolean("_gatta_observation")) continue
                val content = message.opt("content")
                if (content is String) return@runCatching content
                if (content is org.json.JSONArray) {
                    return@runCatching buildString {
                        for (part in 0 until content.length()) {
                            val item = content.optJSONObject(part) ?: continue
                            if (item.optString("type") in setOf("text", "input_text")) {
                                append(item.optString("text"))
                            }
                        }
                    }
                }
                return@runCatching ""
            }
            ""
        }.getOrDefault("")
        if (text.isBlank()) return
        runCatching { io.gatta.core.emotion.EmotionProjection.observeUserMessage(text) }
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
        var schemaTokens = 0
        // 格式自愈：整个 run 内累计计数，不按轮次重置，避免每轮都重试导致请求量失控。
        var formatRetry = 0
        var formatRetryHint: String? = null

        // 一次 run 对应一次用户输入：在这里观察称呼，只观察一次。
        // 放在循环外，工具调用的后续轮次不会重复计入。
        observeLatestUserMessage()

        while (true) {
            runController.throwIfCancelled()
            if (purpose.allowsTools && appendPendingSteeringMessage()) {
                progress.resetSignal()
                progressHint = null
            }

            val roundStartedAt = nowNanos()
            fun timedOut() = (nowNanos() - roundStartedAt) / 1_000_000L >= AgentLoopSafety.ROUND_BUDGET_MS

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
            val roundTools = if (baseTools === previousBaseTools) {
                checkNotNull(previousProjectedTools)
            } else {
                val projected = if (purpose.allowsTools && config.toolResultPagingCap != 0) resultPages.withSchema(baseTools) else baseTools
                previousBaseTools = baseTools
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
            fun buildRequestMessages(): JSONArray {
                val projectedMessages = io.gatta.core.emotion.EmotionProjection.project(
                    AssistantScreenContextProjection.project(
                        roleplayContext?.projectMessages(messages) ?: messages,
                    ),
                    enabled = roleplayContext != null,
                )
                // Prompt Cache 保护：动态运行期提示不改写顶层 system prompt，而是附着在尾部工具回执上，
                // 避免每轮/每 4 批击穿四大 Provider 的前缀缓存；仅无工具回执的格式自愈才走 system 提示。
                // 阶段确认提示频率低（每 4/8 批一次），仍走 system，避免改动既有契约；
                // 高频的 progress / rootCause 提示才附着到尾部工具回执，保护 Prompt Cache。
                val stageHint = stage?.takeIf {
                    it.batches >= 4 && (round - it.round > 1 || it.batches % 4 == 0)
                }?.display()
                val tailHint = if (config.limitedTools || signedResponsePending) null else listOfNotNull(
                    progressHint,
                    rootCauseGuard.pendingHint(),
                ).joinToString("\n").ifBlank { null }
                val tailInjected = if (tailHint != null && formatRetryHint == null) {
                    injectRuntimeHintOnTrailingToolResult(projectedMessages, tailHint)
                } else null
                val systemHint = if (config.limitedTools || signedResponsePending) null
                else formatRetryHint ?: stageHint ?: (if (tailInjected == null) tailHint else null)
                val baseProjected = tailInjected ?: projectedMessages
                return systemHint?.let {
                    JSONArray().also { copy ->
                        var inserted = false
                        for (index in 0 until baseProjected.length()) {
                            val message = baseProjected.get(index)
                            if (!inserted && (message as? JSONObject)?.optString("role") != "system") {
                                copy.put(AgentRuntimeHint.message(systemHint))
                                inserted = true
                            }
                            copy.put(message)
                        }
                        if (!inserted) copy.put(AgentRuntimeHint.message(systemHint))
                    }
                } ?: baseProjected.let { raw ->
                    if (!config.limitedTools) return@let raw
                    // 最后一道闸：角色设定、情绪投影、屏幕摘要都可能带 system，
                    // 小模型模式下一律剥掉，只留 user 和 assistant。
                    val kept = JSONArray()
                    var stripped = 0
                    for (index in 0 until raw.length()) {
                        val item = raw.optJSONObject(index) ?: continue
                        if (item.optString("role") == "system") {
                            stripped++
                        } else {
                            kept.put(item)
                        }
                    }
                    if (stripped > 0) {
                        android.util.Log.d("Gatta", "limited_tools: 剥掉 " + stripped + " 条 system 消息")
                    }
                    kept
                }
            }
            var requestMessages = buildRequestMessages()
            if (purpose.allowsTools && context.compact(schemaTokens = schemaTokens, requestMessages = requestMessages)) {
                requestMessages = buildRequestMessages()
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
            val completedRound = try {
                try {
                    runAttempt()
                } catch (failure: AgentModelFailure) {
                    // 服务端明确拒收体积：本地压缩后重发一次。已触发托管工具的请求不能重放。
                    val recoverable = failure.code == AgentModelFailure.CONTEXT_OVERFLOW &&
                        purpose.allowsTools && !hostedToolStarted && !overflowRecovered
                    if (!recoverable) throw failure
                    overflowRecovered = true
                    context.recordOverflow()
                    if (!context.compactAfterOverflow()) throw failure
                    accumulatedReasoning.setLength(reasoningLengthBeforeRound)
                    requestMessages = buildRequestMessages()
                    roundInputTokens = null
                    runAttempt()
                }
            } catch (failure: AgentModelFailure) {
                // 服务端拒绝的是一次真实超窗请求：把实测体积记下来，同模型下次提前压缩。
                if (failure.code == AgentModelFailure.CONTEXT_OVERFLOW) context.recordOverflow()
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
                    rejectedToolOutcome(round, call, "AGENT_TOOL_CALL_LIMIT", "本批超过本地工具调用预算，未执行。")
                } else {
                    localCalls += toolCalls.size
                    executeToolBatch(round, toolCalls, providerResponse.stopReason, ::timedOut)
                }
                outcomes.forEach { outcome ->
                    val guided = withFailureGuidance(outcome)
                    val result = rootCauseGuard.inspectAndAnnotate(outcome.call, outcome.executedArgs, guided)
                    val original = AgentConversationCodec.toolResultMessage(outcome.call, result)
                    val preview = if (!result.sensitive && outcome.call.id !in sensitiveToolCallIds &&
                        result.images.isEmpty() && AgentToolResultPages.NAME in availableToolNames
                    ) {
                        resultPages.preview(outcome.call.name, result.content, context.effectiveContextWindow, config.toolResultPagingCap, arguments = runCatching { JSONObject(outcome.call.argumentsJson.ifBlank { "{}" }) }.getOrNull())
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
                    outcomes.isNotEmpty() && outcomes.all(::countsTowardsFailureLimit)
                val observation = progress.recordBatch(outcomes.size, fingerprint, entirelyFailed)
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
        val supplement = runController.pollSteeringMessage() ?: return false
        appendMessage(steeringMessage(supplement))
        context.userAppended()
        return true
    }

    private fun appendPendingSteeringOrSeal(): Boolean {
        val supplement = runController.pollSteeringOrSeal() ?: return false
        appendMessage(steeringMessage(supplement))
        context.userAppended()
        return true
    }

    private fun steeringPrompt(supplement: String): String =
        "用户补充指令：$supplement\n\n请基于当前任务上下文继续执行，不要从头重复已经完成或已经验证过的操作。"

    private fun steeringMessage(supplement: String): JSONObject =
        AgentConversationCodec.userTextMessage(steeringPrompt(supplement))
            .put("_gatta_message_id", "user-$operationId-supplement-${++supplementIndex}")

    private fun executeToolBatch(
        round: Int,
        toolCalls: List<AgentModelClient.ToolCall>,
        stopReason: AssistantStopReason,
        timedOut: () -> Boolean,
    ): List<ToolOutcome> {
        if (stopReason != AssistantStopReason.TOOL_USE) {
            return toolCalls.map { call ->
                when (stopReason) {
                    AssistantStopReason.OUTPUT_LIMIT -> rejectedToolOutcome(
                        round, call, "TRUNCATED_TOOL_CALL",
                        "模型输出达到长度上限，工具参数可能不完整；本次调用未执行，请重新提交完整参数。",
                    )
                    else -> rejectedToolOutcome(
                        round, call, "UNEXPECTED_TOOL_CALL",
                        "模型在 ${stopReason.name} 终止状态下返回了工具调用；本批调用未执行，请重新规划。",
                    )
                }
            }
        }

        val outcomes = mutableListOf<ToolOutcome>()
        var index = 0
        while (index < toolCalls.size) {
            if (timedOut()) {
                outcomes += toolCalls.drop(index).map { call ->
                    rejectedToolOutcome(round, call, "AGENT_ROUND_TIME_LIMIT", "本轮时间预算已用完，此调用未执行。")
                }
                break
            }
            val current = toolCalls[index]
            val lane = AgentLoopSafety.parallelExecutionLane(current)
            if (lane != null && current.name in availableToolNames) {
                val parallelCalls = mutableListOf(current.copy(round = round))
                val lanes = mutableSetOf(lane)
                while (index + parallelCalls.size < toolCalls.size && parallelCalls.size < AgentLoopSafety.MAX_PARALLEL_READS) {
                    val next = toolCalls[index + parallelCalls.size]
                    val nextLane = AgentLoopSafety.parallelExecutionLane(next) ?: break
                    if (next.name !in availableToolNames || !lanes.add(nextLane)) break
                    parallelCalls += next.copy(round = round)
                }
                outcomes += if (parallelCalls.size == 1) {
                    listOf(executeTool(round, parallelCalls.single()))
                } else {
                    runBlocking(Dispatchers.IO) {
                        supervisorScope {
                            parallelCalls.map { call -> async { executeTool(round, call) } }.awaitAll()
                        }
                    }
                }
                index += parallelCalls.size
            } else if (current.name == AgentSubagentToolCatalog.TOOL_NAME && current.name in availableToolNames) {
                val parallelBatch = mutableListOf<AgentModelClient.ToolCall>()
                while (
                    index < toolCalls.size &&
                    toolCalls[index].name == AgentSubagentToolCatalog.TOOL_NAME &&
                    toolCalls[index].name in availableToolNames
                ) {
                    parallelBatch += toolCalls[index].copy(round = round)
                    index += 1
                }
                if (parallelBatch.size == 1) {
                    outcomes += executeTool(round, parallelBatch.single())
                } else {
                    outcomes += executeParallelSubagents(round, parallelBatch)
                }
            } else {
                outcomes += executeTool(round, current.copy(round = round))
                index += 1
            }
        }
        return outcomes
    }

    private fun executeParallelSubagents(
        round: Int,
        calls: List<AgentModelClient.ToolCall>,
    ): List<ToolOutcome> {
        runController.throwIfCancelled()
        calls.forEach { toolCall ->
            synchronized(toolBatchLock) {
                onEvent(
                    AgentEvent.ToolStarted(
                        round = round,
                        toolCallId = toolCall.id,
                        name = toolCall.name,
                        argsPreview = traceFormatter.summarizeArguments(toolCall),
                        command = traceFormatter.displayCommand(toolCall),
                    ),
                )
            }
        }
        val outcomes = runBlocking(Dispatchers.IO) {
            supervisorScope {
                calls.map { toolCall ->
                    async {
                        val startedAt = nowNanos()
                        val result = try {
                            val prepared = prepareToolCall(toolCall)
                            val blocked = prepared.blocked
                            if (blocked != null) hookBlocked(blocked)
                            else toolExecutor.execute(toolCall.copy(argumentsJson = prepared.argumentsJson))
                        } catch (throwable: Exception) {
                            if (runController.isCancelled) {
                                AgentModelClient.ToolResult(
                                    content = JSONObject()
                                        .put("ok", false)
                                        .put("code", "SUBAGENT_CANCELLED")
                                        .put("message", "已停止")
                                        .toString(),
                                )
                            } else {
                                AgentModelClient.ToolResult(
                                    content = JSONObject()
                                        .put("ok", false)
                                        .put("code", "TOOL_ERROR")
                                        .put("message", throwable.message ?: throwable.javaClass.simpleName)
                                        .toString(),
                                )
                            }
                        }
                        synchronized(toolBatchLock) {
                            if (result.sensitive || AgentSensitiveToolPolicy.isSensitive(toolCall.name)) {
                                sensitiveToolCallIds += toolCall.id
                            }
                            val elapsedMs = ((nowNanos() - startedAt) / 1_000_000L).coerceAtLeast(0L)
                            if (!runController.isCancelled) {
                                emitToolFinished(round, toolCall, result, elapsedMs)
                            }
                            ToolOutcome(toolCall, result, durationMs = elapsedMs)
                        }
                    }
                }.awaitAll()
            }
        }
        runController.throwIfCancelled()
        return outcomes
    }

    private fun executeTool(
        round: Int,
        toolCall: AgentModelClient.ToolCall,
    ): ToolOutcome {
        runController.throwIfCancelled()
        val catalogUnlocked = if (toolCall.name !in availableToolNames) {
            toolGroupUnlocker?.invoke(toolCall.name) == true
        } else false
        if (toolCall.name !in availableToolNames && !catalogUnlocked) {
            // 目录投影会把档位不够的工具藏起来。直接报 TOOL_NOT_AVAILABLE 的话，
            // 模型看到的是「没有这个工具」，于是换个工具再试一遍，白烧一轮；
            // 它需要的其实是「你还差一档，去哪儿补」。
            val denial = toolDenial?.invoke(
                toolCall.name,
                runCatching { JSONObject(toolCall.argumentsJson) }.getOrElse { JSONObject() },
            )
            if (denial != null) return deniedToolOutcome(round, toolCall, denial)
            return rejectedToolOutcome(
                round = round,
                toolCall = toolCall,
                code = "TOOL_NOT_AVAILABLE",
                message = "工具未在本轮能力目录中提供，请使用当前可用工具",
            )
        }
        if (guiObservationRequired && toolCall.name != "observe_screen" && toolCall.name != "release_gui" &&
            io.gatta.core.agent.tool.AgentToolRequirements.requiresGuiControl(toolCall.name)
        ) {
            return rejectedToolOutcome(round, toolCall, "OBSERVATION_REQUIRED",
                "上一条 GUI 动作结果未确认。请先成功执行 observe_screen，再判断是否需要继续操作。")
        }
        val roundCall = if (toolCall.round == round) toolCall else toolCall.copy(round = round)
        val prepared = prepareToolCall(roundCall)
        val blocked = prepared.blocked
        if (blocked != null) return deniedToolOutcome(round, roundCall, hookBlocked(blocked).content)
        val executionCall = roundCall.copy(argumentsJson = prepared.argumentsJson)
        val guardedWrite = AgentToolRetryPolicy.hasKnownEffects(roundCall.name, executionCall.argumentsJson) &&
            !io.gatta.core.agent.tool.AgentToolRequirements.requiresGuiControl(roundCall.name)
        val replayKey = if (guardedWrite) AgentLoopSafety.replayKey(roundCall.name, executionCall.argumentsJson) else null
        val replayBlocked = guardedWrite && synchronized(toolBatchLock) {
            roundCall.name in uncertainLargeWrites || replayKey in uncertainWrites
        }
        if (replayBlocked) {
            return rejectedToolOutcome(round, roundCall, "ACTION_REPLAY_BLOCKED",
                "同一操作此前结果未确认，本次未执行。请先用只读方式核对，再由用户决定是否另开任务。")
        }
        synchronized(toolBatchLock) { onEvent(
            AgentEvent.ToolStarted(
                round = round,
                toolCallId = roundCall.id,
                name = roundCall.name,
                argsPreview = traceFormatter.summarizeArguments(roundCall),
                command = traceFormatter.displayCommand(roundCall),
            )
        ) }

        if (roundCall.name == "edit_file" || roundCall.name == "write_file") {
            runCatching { JSONObject(executionCall.argumentsJson).optString("path") }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let(rootCauseGuard::captureBaselineIfNeeded)
        }
        val toolStartedAt = nowNanos()
        var retries = 0
        val result = try {
            var attempt = if (roundCall.name == AgentToolResultPages.NAME && resultPages.ownsName) {
                resultPages.read(roundCall.argumentsJson)
            } else toolExecutor.execute(executionCall)
            while (retries < AgentToolRetryPolicy.MAX_RETRIES && !attempt.sensitive &&
                !AgentSensitiveToolPolicy.isSensitive(roundCall.name) && attempt.images.isEmpty() &&
                AgentToolRetryPolicy.parse(attempt.content)?.let {
                    AgentToolRetryPolicy.classify(roundCall.name, it, executionCall.argumentsJson)
                } == AgentToolRetryPolicy.Kind.TRANSIENT
            ) {
                val delayMs = AgentToolRetryPolicy.delayMs(retries)
                waitBeforeToolRetry(runController, delayMs)
                runController.throwIfCancelled()
                retries++
                // 只记工具名和次数，不记 URL、参数或回执。
                runCatching { AndroidAgentLogger.info("tool_retry tool=${roundCall.name} attempt=$retries delay_ms=$delayMs") }
                attempt = toolExecutor.execute(executionCall)
            }
            attempt
        } catch (throwable: Exception) {
            runController.throwIfCancelled()
            AgentModelClient.ToolResult(
                content = JSONObject()
                    .put("ok", false)
                    .put("code", "TOOL_ERROR")
                    .put("message", throwable.message ?: throwable.javaClass.simpleName)
                    .toString(),
            )
        }
        synchronized(toolBatchLock) {
        if (result.sensitive || AgentSensitiveToolPolicy.isSensitive(roundCall.name)) {
            sensitiveToolCallIds += roundCall.id
        }

        val receipt = AgentToolRetryPolicy.parse(result.content)
        if (guardedWrite && receipt != null && AgentToolRetryPolicy.classify(roundCall.name, receipt, executionCall.argumentsJson) in setOf(
                AgentToolRetryPolicy.Kind.UNKNOWN_OUTCOME, AgentToolRetryPolicy.Kind.POSSIBLE_SIDE_EFFECT,
            )) {
            if (replayKey == null) uncertainLargeWrites += roundCall.name else uncertainWrites += replayKey
        }
        if (roundCall.name == "observe_screen" && receipt?.opt("ok") == true) {
            guiObservationRequired = false
        } else if (io.gatta.core.agent.tool.AgentToolRequirements.requiresGuiControl(roundCall.name) &&
            roundCall.name != "observe_screen" && receipt != null &&
            AgentToolRetryPolicy.classify(roundCall.name, receipt, roundCall.argumentsJson) in setOf(
                AgentToolRetryPolicy.Kind.UNKNOWN_OUTCOME, AgentToolRetryPolicy.Kind.POSSIBLE_SIDE_EFFECT,
            )
        ) {
            guiObservationRequired = true
        }
        val durationMs = ((nowNanos() - toolStartedAt) / 1_000_000L).coerceAtLeast(0L)
        emitToolFinished(round, roundCall, result, durationMs)
        return ToolOutcome(roundCall, result, retries, executionCall.argumentsJson, durationMs)
        }
    }

    private fun hookBlocked(reason: String) = AgentModelClient.ToolResult(
        JSONObject().put("ok", false).put("code", "HOOK_BLOCKED").put("message", reason).toString(),
    )

    /** 用已经拼好的拒绝体直接回执，不再套一层 ok/code/message 外壳。 */
    private fun deniedToolOutcome(
        round: Int,
        toolCall: AgentModelClient.ToolCall,
        content: String,
    ): ToolOutcome {
        val result = AgentModelClient.ToolResult(
            content = content,
            sensitive = AgentSensitiveToolPolicy.isSensitive(toolCall.name),
        )
        synchronized(toolBatchLock) {
            onEvent(
                AgentEvent.ToolStarted(
                    round = round,
                    toolCallId = toolCall.id,
                    name = toolCall.name,
                    argsPreview = traceFormatter.summarizeArguments(toolCall),
                    command = traceFormatter.displayCommand(toolCall),
                ),
            )
            if (result.sensitive) sensitiveToolCallIds += toolCall.id
            emitToolFinished(round, toolCall, result)
        }
        return ToolOutcome(toolCall, result)
    }
    private fun rejectedToolOutcome(
        round: Int,
        toolCall: AgentModelClient.ToolCall,
        code: String,
        message: String,
    ): ToolOutcome {
        val result = AgentModelClient.ToolResult(
            content = JSONObject()
                .put("ok", false)
                .put("code", code)
                .put("message", message)
                .toString(),
            sensitive = AgentSensitiveToolPolicy.isSensitive(toolCall.name),
        )
        synchronized(toolBatchLock) {
            onEvent(
                AgentEvent.ToolStarted(
                    round = round,
                    toolCallId = toolCall.id,
                    name = toolCall.name,
                    argsPreview = traceFormatter.summarizeArguments(toolCall),
                    command = traceFormatter.displayCommand(toolCall),
                ),
            )
            if (result.sensitive) sensitiveToolCallIds += toolCall.id
            emitToolFinished(round, toolCall, result)
        }
        return ToolOutcome(toolCall, result)
    }

    private fun countsTowardsFailureLimit(outcome: ToolOutcome): Boolean {
        val (call, result) = outcome
        if (result.sensitive || call.id in sensitiveToolCallIds || result.images.isNotEmpty()) return false
        val receipt = AgentToolRetryPolicy.parse(result.content) ?: return false
        return when (AgentToolRetryPolicy.classify(call.name, receipt, outcome.executedArgs)) {
            AgentToolRetryPolicy.Kind.OTHER,
            AgentToolRetryPolicy.Kind.UNKNOWN_OUTCOME,
            AgentToolRetryPolicy.Kind.ARGUMENT -> true
            else -> false
        }
    }

    private fun withFailureGuidance(outcome: ToolOutcome): AgentModelClient.ToolResult {
        val (call, result) = outcome
        if (result.sensitive || call.id in sensitiveToolCallIds) return result
        val receipt = AgentToolRetryPolicy.parse(result.content) ?: return result
        val kind = AgentToolRetryPolicy.classify(call.name, receipt, outcome.executedArgs) ?: return result
        val gui = io.gatta.core.agent.tool.AgentToolRequirements.requiresGuiControl(call.name)
        receipt.put("_gatta_recovery", JSONObject()
            .put("kind", kind.name)
            .put("retry_count", outcome.retries)
            .put("next_step", AgentToolRetryPolicy.guidance(kind, gui, outcome.retries)))
        return result.copy(content = receipt.toString())
    }

    /**
     * 把动态运行期提醒附着到最后一条非敏感工具回执的副本中，避免改写顶层 system prompt 击穿缓存。
     * 若当前消息尾端没有可安全附着的 JSON 工具回执，返回 null 由调用方回退到 system 提示。
     */
    private fun injectRuntimeHintOnTrailingToolResult(source: JSONArray, hint: String): JSONArray? {
        var targetIndex = -1
        for (index in source.length() - 1 downTo systemCount) {
            val item = source.optJSONObject(index) ?: continue
            val role = item.optString("role")
            if (role == "tool") {
                val callId = item.optString("tool_call_id")
                if (callId !in sensitiveToolCallIds) {
                    targetIndex = index
                    break
                }
            } else if (!item.optBoolean("_gatta_observation")) {
                break
            }
        }
        if (targetIndex < 0) return null
        val target = source.optJSONObject(targetIndex) ?: return null
        val rawContent = target.opt("content") as? String ?: return null
        val parsed = runCatching { JSONObject(rawContent) }.getOrNull() ?: return null
        parsed.put("_gatta_runtime_hint", hint)
        return JSONArray().also { copy ->
            for (index in 0 until source.length()) {
                if (index == targetIndex) {
                    copy.put(JSONObject(target.toString()).put("content", parsed.toString()))
                } else {
                    copy.put(source.get(index))
                }
            }
        }
    }

    private fun emitToolFinished(
        round: Int,
        toolCall: AgentModelClient.ToolCall,
        result: AgentModelClient.ToolResult,
        durationMs: Long? = null,
    ) {
        onEvent(
            AgentEvent.ToolFinished(
                round = round,
                toolCallId = toolCall.id,
                name = toolCall.name,
                resultSummary = traceFormatter.summarizeResult(toolCall.name, result),
                imageCount = result.images.size,
                imageBytes = result.images.sumOf { it.bytes },
                success = traceFormatter.isSuccessResult(result) && (toolCall.name != "pc_act" ||
                    AgentToolRetryPolicy.parse(result.content)?.let {
                        !AgentToolRetryPolicy.isFailure(toolCall.name, it)
                    } != false),
                command = result.command,
                durationMs = durationMs,
            )
        )
    }

    private fun appendToolImages(
        round: Int,
        outcomes: List<ToolOutcome>,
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

    private fun ProviderEvent.toAgentEvent(round: Int): AgentEvent? =
        when (this) {
            ProviderEvent.RequestStarted -> AgentEvent.ProviderRequestStarted(round)
            is ProviderEvent.ResponseHeaders -> AgentEvent.ProviderResponseStarted(round, httpCode)
            is ProviderEvent.BlockStart -> AgentEvent.AssistantBlockStart(
                round = round,
                kind = kind.toRuntimeKind(),
                index = index,
                blockId = blockId,
                name = name,
            )
            is ProviderEvent.BlockDelta -> AgentEvent.AssistantBlockDelta(
                round = round,
                kind = kind.toRuntimeKind(),
                index = index,
                deltaChars = delta.length,
                delta = delta,
            )
            is ProviderEvent.BlockEnd -> AgentEvent.AssistantBlockEnd(
                round = round,
                kind = kind.toRuntimeKind(),
                index = index,
                blockId = blockId,
                name = name,
                contentChars = content.length,
                replacementContent = content.takeIf { replaceContent },
            )
            is ProviderEvent.Usage -> AgentEvent.UsageReceived(round = round, usage = usage)
            is ProviderEvent.HostedToolStarted -> AgentEvent.HostedToolStarted(
                round = round,
                toolCallId = id,
                name = name,
            )
            is ProviderEvent.HostedToolFinished -> AgentEvent.HostedToolFinished(
                round = round,
                toolCallId = id,
                name = name,
                success = success,
            )
            is ProviderEvent.SearchSuggestions -> AgentEvent.SearchSuggestions(round, index, html)
            is ProviderEvent.Completed -> null
        }

    private fun AssistantBlockKind.toRuntimeKind(): AgentEvent.AssistantBlockKind =
        when (this) {
            AssistantBlockKind.TEXT -> AgentEvent.AssistantBlockKind.TEXT
            AssistantBlockKind.THINKING -> AgentEvent.AssistantBlockKind.THINKING
            AssistantBlockKind.TOOL_CALL -> AgentEvent.AssistantBlockKind.TOOL_CALL
        }

    private companion object {
        /** 格式损坏的自愈重试上限：整个 run 内累计，避免单次请求体积翻倍失控。 */
        const val MAX_FORMAT_RETRY = 2

        /** 纠正提示只随当次请求发送，不写入持久会话，防止模型把自己的坏格式当示范。 */
        const val FORMAT_RETRY_HINT =
            "你上一轮的输出格式损坏：工具调用被写成了正文文字，没有生效。请改用工具调用通道重新输出本轮所需的调用，不要在正文里书写任何标签。"
    }
}
