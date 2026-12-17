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
                            "后台子任务暂不允许调用非只读工具 ${toolCall.name}"
                        } else {
                            "当前 Subagent ($profileName) 不允许调用工具 ${toolCall.name}"
                        },
                    )
                    .toString(),
            )
        }
        return delegate.execute(toolCall)
    }
}
