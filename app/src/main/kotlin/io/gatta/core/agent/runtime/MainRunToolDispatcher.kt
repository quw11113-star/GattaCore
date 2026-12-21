package io.gatta.core.agent.runtime

import android.content.Context
import io.gatta.core.agent.memory.ConversationMemoryPins
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.refactor.RefactorForgeTools
import io.gatta.core.agent.roleplay.CharacterMemoryTools
import io.gatta.core.agent.subagent.AgentCollabStore
import io.gatta.core.agent.subagent.AgentRoomEngine
import io.gatta.core.agent.subagent.AgentRoomToolCatalog
import io.gatta.core.agent.subagent.AgentSubagentToolCatalog
import io.gatta.core.agent.subagent.GroupChatMode
import io.gatta.core.agent.subagent.SubagentExecutor
import io.gatta.core.agent.subagent.SubagentTaskResultTools
import io.gatta.core.agent.taskqueue.TaskMemoryQueueRepository
import io.gatta.core.agent.taskqueue.TaskPlanTools
import io.gatta.core.agent.tool.AgentAskToolCatalog
import io.gatta.core.agent.tool.AgentConversationToolCatalog
import io.gatta.core.agent.tool.ConversationHistoryTool
import io.gatta.core.agent.tool.ToolAuthorizationGuard
import io.gatta.core.agent.tool.ToolAuthorizationHub
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** 构建主智能体单次运行的扩展工具目录（子智能体、历史回读、群聊协作、长任务计划）。 */
internal fun buildMainRunTools(
    mcpTools: JSONArray,
    limitedTools: Boolean,
    subagentAllowed: Boolean,
    hasHistoryTool: Boolean,
    activeGroupMode: GroupChatMode?,
    hasCharacterMemoryTools: Boolean,
    memoryEnabled: Boolean,
    isRoleplay: Boolean,
    hasHandoffTool: Boolean = false,
): JSONArray = JSONArray(mcpTools.toString()).also { tools ->
    if (limitedTools) return@also
    if (subagentAllowed) {
        AgentSubagentToolCatalog.appendSchemas(tools)
        SubagentTaskResultTools.appendSchemas(tools)
    }
    if (hasHistoryTool) tools.put(AgentConversationToolCatalog.schema())
    if (hasHandoffTool) tools.put(io.gatta.core.agent.handoff.SessionHandoffTool.schema())
    if (activeGroupMode == GroupChatMode.LEAD) {
        AgentRoomToolCatalog.appendLeadSchemas(tools)
    }
    if (hasCharacterMemoryTools && memoryEnabled) {
        CharacterMemoryTools.appendSchemas(tools)
    }
    if (!isRoleplay && activeGroupMode == null) {
        TaskPlanTools.appendSchemas(tools)
        RefactorForgeTools.appendSchemas(tools)
    }
}

/** 组装主智能体单轮 prompt（按需前置后台子任务雷达与活跃长任务计划快照）。 */
internal fun composeMainRunPrompt(
    context: Context,
    request: AgentRuntimeWire.RunRequest,
    browserKey: String,
    activeGroupMode: GroupChatMode?,
    isRoleplay: Boolean,
): String {
    val basePrompt = if (
        activeGroupMode == null &&
        request.operation == AgentRuntimeWire.OP_CHAT &&
        AgentCollabStore.isBackgroundRadarEnabled(context) &&
        !request.prompt.trimStart().startsWith("[后台任务雷达]")
    ) {
        val radar = io.gatta.core.agent.subagent.AgentBackgroundRadar.buildHint(context, browserKey)
        if (radar.isNotBlank()) "$radar\n\n${request.prompt}" else request.prompt
    } else {
        request.prompt
    }
    return if (
        activeGroupMode == null &&
        !isRoleplay &&
        request.operation == AgentRuntimeWire.OP_CHAT &&
        !basePrompt.contains(TaskPlanTools.SNAPSHOT_HEADER)
    ) {
        val planSnapshot = runCatching {
            runBlocking {
                val activePlan = TaskMemoryQueueRepository.from(context)
                    .activePlanForConversation(browserKey)
                    ?: return@runBlocking ""
                val recentSubagents = io.gatta.core.agent.subagent.SubagentTaskRuntime.repository(context)
                    .recentForConversation(browserKey, limit = 16)
                TaskPlanTools.buildPromptSnapshot(activePlan, recentSubagents)
            }
        }.getOrDefault("")
        val refactorSnapshot = if (!basePrompt.contains(RefactorForgeTools.SNAPSHOT_HEADER)) {
            runCatching { RefactorForgeTools.buildPromptSnapshot(context) }.getOrDefault("")
        } else ""
        val prefix = listOf(planSnapshot, refactorSnapshot).filter(String::isNotBlank).joinToString("\n\n")
        if (prefix.isNotBlank()) "$prefix\n\n$basePrompt" else basePrompt
    } else {
        basePrompt
    }
}

/** 主运行工具调度与安全闸门拦截器：从 AgentRuntimeRunExecutor 中拆出以保持执行器清晰简洁。 */
internal class MainRunToolDispatcher(
    private val appContext: Context,
    private val request: AgentRuntimeWire.RunRequest,
    private val conversationId: String?,
    private val browserKey: String,
    private val runController: AgentRunController,
    private val routingExecutor: AgentModelClient.ToolExecutor,
    private val subagentAllowed: () -> Boolean,
    private val subagentExecutor: SubagentExecutor,
    private val historyTool: ConversationHistoryTool?,
    private val characterMemoryTools: CharacterMemoryTools?,
    private val leadRoomEngine: AgentRoomEngine?,
    private val handoffTool: io.gatta.core.agent.handoff.SessionHandoffTool? = null,
) : AgentModelClient.ToolExecutor {

    override fun execute(call: AgentModelClient.ToolCall): AgentModelClient.ToolResult {
        if (leadRoomEngine != null && call.name in AgentRoomToolCatalog.LEAD_NAMES) {
            return leadRoomEngine.executeLeadTool(call)
        }
        val isInteractiveAppUi =
            request.handoff?.source == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE &&
                !request.runId.startsWith(AgentProactiveReplyPolicy.RUN_PREFIX)
        val relaxedSafetyRun =
            request.runId.startsWith(AgentProactiveReplyPolicy.RUN_PREFIX) ||
                request.prompt.trimStart().startsWith("【目标】") ||
                ToolAuthorizationHub.isGoalLoopActive(conversationId)
        val blockedBySafetyGate = ToolAuthorizationGuard.interceptIfDangerous(
            conversationId = conversationId,
            toolName = call.name,
            argumentsJson = call.argumentsJson,
            runController = runController,
            criticalOnly = relaxedSafetyRun,
            interactiveUiAvailable = isInteractiveAppUi,
        )
        if (blockedBySafetyGate != null) return blockedBySafetyGate

        return when {
            call.name == AgentAskToolCatalog.ASK_USER_QUESTION && !isInteractiveAppUi ->
                // 后台/外部入口没有卡片可点，直接拒绝，避免工作线程无限期挂起。
                errorResult(
                    "ASK_UNAVAILABLE_IN_BACKGROUND",
                    "当前入口不支持交互追问卡片，请直接按合理假设继续或文字回复用户。",
                )

            call.name in SubagentTaskResultTools.names ->
                if (!subagentAllowed()) errorResult("SUBAGENT_DISABLED", "Subagent 权限已关闭")
                else SubagentTaskResultTools.execute(appContext, browserKey, call)

            call.name in AgentSubagentToolCatalog.names ->
                when {
                    !subagentAllowed() -> errorResult("SUBAGENT_DISABLED", "Subagent 权限已关闭")
                    call.name == AgentSubagentToolCatalog.PROFILE_TOOL_NAME ->
                        subagentExecutor.executeProfileManagement(call)
                    else -> subagentExecutor.execute(call.round, call)
                }

            call.name == AgentConversationToolCatalog.READ_HISTORY && historyTool != null ->
                historyTool.execute(call)

            call.name == io.gatta.core.agent.handoff.SessionHandoffTool.TOOL_NAME && handoffTool != null ->
                handoffTool.execute(call)

            call.name in TaskPlanTools.names ->
                TaskPlanTools.execute(appContext, browserKey, call)

            call.name in RefactorForgeTools.names ->
                RefactorForgeTools.execute(appContext, conversationId, call)

            call.name in CharacterMemoryTools.NAMES && characterMemoryTools != null ->
                characterMemoryTools.execute(call)

            else -> routingExecutor.execute(call).also { result ->
                if (call.name == "memory_write") {
                    runCatching { JSONObject(result.content) }.getOrNull()
                        ?.takeIf { it.optBoolean("ok") }
                        ?.let { ConversationMemoryPins.recordOwnWrite(conversationId, it.optString("revision")) }
                }
            }
        }
    }

    private fun errorResult(code: String, message: String) = AgentModelClient.ToolResult(
        JSONObject().put("ok", false).put("code", code).put("message", message).toString(),
    )
}
