package io.gatta.core.agent.model

import io.gatta.core.agent.runtime.AgentEvent
import io.gatta.core.agent.runtime.AgentRunController
import io.gatta.core.agent.subagent.AgentSubagentToolCatalog
import io.gatta.core.agent.tool.AgentToolRequirements
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.hook.HookToolBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.json.JSONObject

/**
 * 单轮工具批次执行器：负责按并发泳道分发只读/子智能体调用、Hook 与权限守卫、
 * GUI 观察强制复核、写操作防重放、瞬时错误重试以及失败恢复指导注入。
 */
internal class AgentToolBatchExecutor(
    private val toolExecutor: AgentModelClient.ToolExecutor,
    private val runController: AgentRunController,
    private val traceFormatter: AgentTraceFormatter,
    private val onEvent: (AgentEvent) -> Unit,
    private val prepareToolCall: (AgentModelClient.ToolCall) -> HookToolBridge.Decision,
    private val toolGroupUnlocker: ((String) -> Boolean)?,
    private val toolDenial: ((String, JSONObject) -> String?)?,
    private val resultPages: AgentToolResultPages,
    private val rootCauseGuard: AgentRootCauseGuard,
    private val sensitiveToolCallIds: MutableSet<String>,
    private val availableToolNamesProvider: () -> Set<String>,
    private val nowNanos: () -> Long,
    private val waitBeforeToolRetry: (AgentRunController, Long) -> Unit,
) {
    data class ToolOutcome(
        val call: AgentModelClient.ToolCall,
        val result: AgentModelClient.ToolResult,
        val retries: Int = 0,
        val executedArgs: String = call.argumentsJson,
        val durationMs: Long = 0L,
    )

    private val toolBatchLock = Any()
    @Volatile private var guiObservationRequired = false
    private val uncertainWrites = mutableSetOf<String>()
    private val uncertainLargeWrites = mutableSetOf<String>()

    fun executeToolBatch(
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

        val availableToolNames = availableToolNamesProvider()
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
                outcomes += if (parallelBatch.size == 1) {
                    listOf(executeTool(round, parallelBatch.single()))
                } else {
                    executeParallelSubagents(round, parallelBatch)
                }
            } else {
                outcomes += executeTool(round, current.copy(round = round))
                index += 1
            }
        }
        return outcomes
    }

    fun rejectedToolOutcome(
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

    fun countsTowardsFailureLimit(outcome: ToolOutcome): Boolean {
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

    fun withFailureGuidance(outcome: ToolOutcome): AgentModelClient.ToolResult {
        val (call, result) = outcome
        if (result.sensitive || call.id in sensitiveToolCallIds) return result
        val receipt = AgentToolRetryPolicy.parse(result.content) ?: return result
        val kind = AgentToolRetryPolicy.classify(call.name, receipt, outcome.executedArgs) ?: return result
        val gui = AgentToolRequirements.requiresGuiControl(call.name)
        receipt.put(
            "_gatta_recovery",
            JSONObject()
                .put("kind", kind.name)
                .put("retry_count", outcome.retries)
                .put("next_step", AgentToolRetryPolicy.guidance(kind, gui, outcome.retries)),
        )
        return result.copy(content = receipt.toString())
    }

    private fun executeParallelSubagents(
        round: Int,
        calls: List<AgentModelClient.ToolCall>,
    ): List<ToolOutcome> {
        runController.throwIfCancelled()
        val outcomes = runBlocking(Dispatchers.IO) {
            supervisorScope {
                calls.map { toolCall ->
                    async { executeTool(round, toolCall) }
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
        val availableToolNames = availableToolNamesProvider()
        val catalogUnlocked = if (toolCall.name !in availableToolNames) {
            toolGroupUnlocker?.invoke(toolCall.name) == true
        } else false
        if (toolCall.name !in availableToolNames && !catalogUnlocked) {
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
        val trimmedArgs = toolCall.argumentsJson.trim()
        if (trimmedArgs.isNotEmpty()) {
            val parseFailure = runCatching { JSONObject(trimmedArgs) }.exceptionOrNull()
            if (parseFailure != null) {
                return rejectedToolOutcome(
                    round = round,
                    toolCall = toolCall,
                    code = "INVALID_ARGUMENTS_JSON",
                    message = "工具参数不是合法的 JSON 对象（${parseFailure.message ?: "语法错误"}），本次未执行；请修正参数 JSON 后重新调用。",
                )
            }
        }
        if (guiObservationRequired && toolCall.name != "observe_screen" && toolCall.name != "release_gui" &&
            AgentToolRequirements.requiresGuiControl(toolCall.name)
        ) {
            return rejectedToolOutcome(
                round,
                toolCall,
                "OBSERVATION_REQUIRED",
                "上一条 GUI 动作结果未确认。请先成功执行 observe_screen，再判断是否需要继续操作。",
            )
        }
        val roundCall = if (toolCall.round == round) toolCall else toolCall.copy(round = round)
        val prepared = prepareToolCall(roundCall)
        val blocked = prepared.blocked
        if (blocked != null) return deniedToolOutcome(round, roundCall, hookBlocked(blocked).content)
        val executionCall = roundCall.copy(argumentsJson = prepared.argumentsJson)
        val guardedWrite = AgentToolRetryPolicy.hasKnownEffects(roundCall.name, executionCall.argumentsJson) &&
            !AgentToolRequirements.requiresGuiControl(roundCall.name)
        val replayKey = if (guardedWrite) AgentLoopSafety.replayKey(roundCall.name, executionCall.argumentsJson) else null
        val replayBlocked = guardedWrite && synchronized(toolBatchLock) {
            roundCall.name in uncertainLargeWrites || replayKey in uncertainWrites
        }
        if (replayBlocked) {
            return rejectedToolOutcome(
                round,
                roundCall,
                "ACTION_REPLAY_BLOCKED",
                "同一操作此前结果未确认，本次未执行。请先用只读方式核对，再由用户决定是否另开任务。",
            )
        }
        synchronized(toolBatchLock) {
            onEvent(
                AgentEvent.ToolStarted(
                    round = round,
                    toolCallId = roundCall.id,
                    name = roundCall.name,
                    argsPreview = traceFormatter.summarizeArguments(roundCall),
                    command = traceFormatter.displayCommand(roundCall),
                ),
            )
        }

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
                runCatching {
                    AndroidAgentLogger.info("tool_retry tool=${roundCall.name} attempt=$retries delay_ms=$delayMs")
                }
                attempt = toolExecutor.execute(executionCall)
            }
            attempt
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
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
                    AgentToolRetryPolicy.Kind.UNKNOWN_OUTCOME,
                    AgentToolRetryPolicy.Kind.POSSIBLE_SIDE_EFFECT,
                )
            ) {
                if (replayKey == null) uncertainLargeWrites += roundCall.name else uncertainWrites += replayKey
            }
            if (roundCall.name == "observe_screen" && receipt?.opt("ok") == true) {
                guiObservationRequired = false
            } else if (AgentToolRequirements.requiresGuiControl(roundCall.name) &&
                roundCall.name != "observe_screen" && receipt != null &&
                AgentToolRetryPolicy.classify(roundCall.name, receipt, roundCall.argumentsJson) in setOf(
                    AgentToolRetryPolicy.Kind.UNKNOWN_OUTCOME,
                    AgentToolRetryPolicy.Kind.POSSIBLE_SIDE_EFFECT,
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
            ),
        )
    }
}
