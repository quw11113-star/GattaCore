package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentConversationCodec
import io.gatta.core.agent.model.AgentModelClient
import org.json.JSONArray
import org.json.JSONObject

/** loader 由 Runtime 绑定当前会话；分页只限制返回内容，不修改持久历史。 */
internal class ConversationHistoryTool(
    private val loader: () -> List<AgentModelClient.ConversationMessage>,
    private val parentLoader: (() -> List<AgentModelClient.ConversationMessage>)? = null,
) : AgentModelClient.ToolExecutor {
    constructor(loader: () -> List<AgentModelClient.ConversationMessage>) : this(loader, null)
    private var currentSnapshot: List<AgentModelClient.ConversationMessage>? = null
    private var parentSnapshot: List<AgentModelClient.ConversationMessage>? = null

    override fun execute(toolCall: AgentModelClient.ToolCall): AgentModelClient.ToolResult {
        val args = JSONObject(toolCall.argumentsJson)
        val scope = args.optString("scope", "current").trim().lowercase().ifEmpty { "current" }
        if (scope != "current" && scope != "parent") {
            return errorResult("INVALID_ARGUMENT", "scope 仅支持 current 或 parent。")
        }
        val query = args.optString("query")
        require(query.length <= 500)
        var index = args.optInt("message_index", 0)
        var offset = args.optInt("offset", 0)
        var remaining = args.optInt("max_chars", 8000)
        require(index >= 0 && offset >= 0 && remaining in 256..8000)
        val history = if (scope == "parent") {
            val pLoader = parentLoader
                ?: return errorResult("NO_PARENT_CONVERSATION", "当前会话没有上一棒接力父会话。")
            if (parentSnapshot == null || (index == 0 && offset == 0)) parentSnapshot = pLoader()
            checkNotNull(parentSnapshot)
        } else {
            // 续读固定同一份历史，不能追着本工具新产生的日志无限读取。
            if (currentSnapshot == null || (index == 0 && offset == 0)) currentSnapshot = loader()
            checkNotNull(currentSnapshot)
        }
        require(index <= history.size)
        val entries = JSONArray()
        while (index < history.size && remaining > 0 && entries.length() < 20) {
            val message = history[index]
            val text = AgentConversationCodec.toJsonObject(message).toString()
            if (query.isNotBlank() && !text.contains(query, ignoreCase = true)) {
                index++
                offset = 0
                continue
            }
            require(offset <= text.length)
            var end = minOf(text.length, offset + remaining)
            if (end < text.length && end > offset && text[end - 1].isHighSurrogate()) end--
            if (end == offset && offset < text.length) break
            entries.put(JSONObject().put("message_index", index).put("offset", offset)
                .put("text", text.substring(offset, end)).put("complete", end == text.length))
            remaining -= end - offset
            if (end < text.length) {
                offset = end
                break
            }
            index++
            offset = 0
        }
        return AgentModelClient.ToolResult(JSONObject()
            .put("ok", true).put("scope", scope).put("total_messages", history.size).put("entries", entries)
            .put("has_more", index < history.size)
            .put("next_message_index", index).put("next_offset", offset).toString())
    }

    private fun errorResult(code: String, message: String) = AgentModelClient.ToolResult(
        JSONObject().put("ok", false).put("code", code).put("message", message).toString(),
    )
}
