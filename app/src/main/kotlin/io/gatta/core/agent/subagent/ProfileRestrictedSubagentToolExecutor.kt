package io.gatta.core.agent.subagent

import io.gatta.core.agent.model.AgentModelClient
import org.json.JSONObject

/** Last-mile profile allowlist enforcement around every child tool call. */
internal class ProfileRestrictedSubagentToolExecutor(
    private val profileName: String,
    private val isToolAllowed: (String) -> Boolean,
    private val detached: Boolean,
    private val delegate: AgentModelClient.ToolExecutor,
    private val checkCancellation: () -> Unit,
    /** 每次实际执行后的回执观察：用于记录子智能体真正写过的文件。观察失败不影响工具结果。 */
    private val onResult: (AgentModelClient.ToolCall, AgentModelClient.ToolResult) -> Unit = { _, _ -> },
) : AgentModelClient.ToolExecutor {
    override fun execute(toolCall: AgentModelClient.ToolCall): AgentModelClient.ToolResult {
        checkCancellation()
        if (!isToolAllowed(toolCall.name) ||
            detached && !DetachedSubagentToolPolicy.isAllowed(toolCall.name)
        ) {
            return AgentModelClient.ToolResult(
                content = JSONObject()
                    .put("ok", false)
                    .put("code", if (detached && isToolAllowed(toolCall.name)) "DETACHED_TOOL_FORBIDDEN" else "SUBAGENT_TOOL_FORBIDDEN")
                    .put(
                        "message",
                        if (detached && isToolAllowed(toolCall.name)) {
                            "后台子任务不能调用 GUI 或子智能体类工具 ${toolCall.name}；请改用文件、终端或只读工具，或在报告中说明需要主 Agent 接手"
                        } else {
                            "当前 Subagent ($profileName) 不允许调用工具 ${toolCall.name}"
                        },
                    )
                    .toString(),
            )
        }
        val result = delegate.execute(toolCall)
        runCatching { onResult(toolCall, result) }
        return result
    }
}
