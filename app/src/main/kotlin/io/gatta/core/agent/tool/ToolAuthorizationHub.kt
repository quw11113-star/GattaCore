package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.runtime.AgentRunController
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject

internal enum class ToolAuthorizationDecision {
    Approved,
    Rejected,
    Cancelled,
}

internal data class PendingToolAuthorization(
    val requestId: String,
    val conversationId: String?,
    val toolName: String,
    val assessment: ToolDangerAssessment,
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * 高危系统命令的进程内挂起授权信箱（与 AskUserQuestionHub 同构）：
 * - 对话模式下触发高危命令时挂起工具线程，等待用户在聊天底部长按 0.6s 放行或点击驳回；
 * - 目标闭环（自主推进）模式通过 [setGoalLoopActive] 标记，自动免确认直通，不阻塞无人值守闭环。
 */
internal object ToolAuthorizationHub {
    private data class WaiterEntry(
        val pending: PendingToolAuthorization,
        val continuation: CancellableContinuation<ToolAuthorizationDecision>,
    )

    private val lock = Any()
    private val mutableFlow = MutableStateFlow<PendingToolAuthorization?>(null)
    private val queue = ArrayDeque<WaiterEntry>()
    private val goalLoopActiveConversations = mutableSetOf<String>()
    private var sequence = 0

    val flow: StateFlow<PendingToolAuthorization?> get() = mutableFlow

    fun setGoalLoopActive(conversationId: String?, active: Boolean) {
        if (conversationId.isNullOrBlank()) return
        synchronized(lock) {
            if (active) {
                goalLoopActiveConversations.add(conversationId)
            } else {
                goalLoopActiveConversations.remove(conversationId)
            }
        }
    }

    fun isGoalLoopActive(conversationId: String?): Boolean {
        if (conversationId.isNullOrBlank()) return false
        return synchronized(lock) { conversationId in goalLoopActiveConversations }
    }

    fun nextRequestId(): String = synchronized(lock) {
        sequence += 1
        "tool_auth_$sequence"
    }

    suspend fun requestAndAwait(
        pending: PendingToolAuthorization,
    ): ToolAuthorizationDecision = suspendCancellableCoroutine { continuation ->
        synchronized(lock) {
            queue.addLast(WaiterEntry(pending, continuation))
            if (queue.size == 1) {
                mutableFlow.value = pending
            }
        }

        continuation.invokeOnCancellation {
            synchronized(lock) {
                queue.removeAll { it.pending.requestId == pending.requestId }
                if (mutableFlow.value?.requestId == pending.requestId) {
                    mutableFlow.value = queue.firstOrNull()?.pending
                }
            }
        }
    }

    fun approve(requestId: String) = resolve(requestId, ToolAuthorizationDecision.Approved)

    fun reject(requestId: String) = resolve(requestId, ToolAuthorizationDecision.Rejected)

    fun cancel(requestId: String) = resolve(requestId, ToolAuthorizationDecision.Cancelled)

    private fun resolve(requestId: String, decision: ToolAuthorizationDecision) {
        val waiter: CancellableContinuation<ToolAuthorizationDecision>? = synchronized(lock) {
            val index = queue.indexOfFirst { it.pending.requestId == requestId }
            if (index >= 0) {
                val removed = queue.removeAt(index)
                if (mutableFlow.value?.requestId == requestId) {
                    mutableFlow.value = queue.firstOrNull()?.pending
                }
                removed.continuation
            } else {
                null
            }
        }
        if (waiter != null && waiter.isActive) {
            waiter.resume(decision)
        }
    }
}

/**
 * 在 [AgentRuntimeRunExecutor] 工具调度入口处调用的高危安全守卫。
 * 返回 null 表示安全或已获用户物理放行；返回非空 [AgentModelClient.ToolResult] 表示拦截并返回原因给模型。
 */
internal object ToolAuthorizationGuard {

    fun interceptIfDangerous(
        conversationId: String?,
        toolName: String,
        argumentsJson: String,
        runController: AgentRunController,
        criticalOnly: Boolean = false,
        interactiveUiAvailable: Boolean = true,
    ): AgentModelClient.ToolResult? {
        if (!runCatching { ToolSafetyGatePrefs.isDialogGateEnabled() }.getOrDefault(true)) return null
        val assessment = ToolSafetyPolicy.assess(toolName, argumentsJson) ?: run {
            io.gatta.core.core.AndroidAgentLogger.info("safety-gate: tool=$toolName assessed=SAFE")
            return null
        }
        io.gatta.core.core.AndroidAgentLogger.info(
            "safety-gate: tool=$toolName assessed=${assessment.severity.name} " +
                "criticalOnly=$criticalOnly interactive=$interactiveUiAvailable " +
                "risk=${assessment.riskTitle} target=${assessment.targetSummary}",
        )
        if (criticalOnly && assessment.severity != ToolRiskSeverity.CRITICAL) {
            io.gatta.core.core.AndroidAgentLogger.info("safety-gate: skipped non-critical in relaxed run")
            return null
        }
        runController.throwIfCancelled()
        if (!interactiveUiAvailable) {
            return AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", false)
                    .put("code", "DANGEROUS_COMMAND_REQUIRES_UI_AUTH")
                    .put(
                        "message",
                        "高危系统命令（${assessment.riskTitle}：${assessment.targetSummary}）需要交互界面人工授权，" +
                            "当前后台/无界面入口无法弹窗确认，已拦截执行。",
                    )
                    .toString(),
            )
        }

        val requestId = ToolAuthorizationHub.nextRequestId()
        val pending = PendingToolAuthorization(
            requestId = requestId,
            conversationId = conversationId,
            toolName = toolName,
            assessment = assessment,
        )

        val cancelBinding = runController.register {
            ToolAuthorizationHub.cancel(requestId)
        }
        val decision = try {
            runController.measureInteractiveWait {
                runBlocking {
                    ToolAuthorizationHub.requestAndAwait(pending)
                }
            }
        } finally {
            cancelBinding.close()
        }

        return when (decision) {
            ToolAuthorizationDecision.Approved -> null
            ToolAuthorizationDecision.Cancelled -> {
                runController.throwIfCancelled()
                AgentModelClient.ToolResult(
                    JSONObject()
                        .put("ok", false)
                        .put("code", "TOOL_AUTH_CANCELLED")
                        .put("message", "高危命令授权已取消，本次工具未执行。")
                        .toString(),
                )
            }
            ToolAuthorizationDecision.Rejected -> AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", false)
                    .put("code", "USER_REJECTED_DANGEROUS_COMMAND")
                    .put(
                        "message",
                        "操作员已驳回该高危系统命令（${assessment.riskTitle}：${assessment.targetSummary}）。" +
                            "请勿原样重试，请改用安全方案或先向用户说明风险。",
                    )
                    .toString(),
            )
        }
    }
}
