package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentToolSchema
import org.json.JSONObject

/** 只声明当前会话的历史检索，不允许模型指定其他会话身份。 */
internal object AgentConversationToolCatalog {
    const val READ_HISTORY = "conversation_history"

    fun schema(): JSONObject = AgentToolSchema.tool(
        name = READ_HISTORY,
        description = "读取当前会话（或接力链上一棒父会话）的完整脱敏历史。上下文摘要有损，或接力后需要核对旧指令、操作细节、报错日志时使用。" +
            "scope 可选 current（默认）或 parent（仅限本会话的接力父会话）；query 可搜索文本；省略 query 则按 message_index、offset 分页读取。" +
            "沿 next_message_index 和 next_offset 继续，续读固定同一份历史，从零开始可刷新；不要把分页内容误认为完整历史。敏感工具原文和瞬时图片不在持久历史中。",
        properties = AgentToolSchema.props(
            "scope" to AgentToolSchema.enumStr(null, "current", "parent"),
            "query" to AgentToolSchema.str(maxLength = 500),
            "message_index" to AgentToolSchema.int(min = 0),
            "offset" to AgentToolSchema.int(min = 0),
            "max_chars" to AgentToolSchema.int(min = 256, max = 8000),
        ),
    )
}
