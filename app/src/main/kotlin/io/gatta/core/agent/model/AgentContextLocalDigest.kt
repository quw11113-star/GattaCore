package io.gatta.core.agent.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * 不依赖模型的历史摘录。
 *
 * 压缩的目的是让请求不再超出窗口，因此第一步必须能在本地完成：
 * 把较早的轮次折成逐条短记录（用户原话、助手结论、每次工具调用与结果），
 * 过长的正文保留头尾并标明省略字数。体积由调用方给定的 token 预算约束，
 * 超出时先逐档收紧单条上限，仍超出再丢弃最旧的条目。
 *
 * 输出只陈述历史里确实出现过的内容；工具结果是否失败只按固定特征做提示，
 * 标注为“疑似失败”，不当作定论。
 */
internal object AgentContextLocalDigest {
    private data class Limits(
        val user: Int,
        val assistant: Int,
        val toolArgs: Int,
        val toolResult: Int,
        val carriedSummary: Int,
    )

    private class Entry(val text: String, val carried: Boolean) {
        val tokens: Int = AgentContextBudget.estimateText(text) + 1
    }

    private val levels = listOf(
        Limits(user = 700, assistant = 600, toolArgs = 160, toolResult = 320, carriedSummary = 4_000),
        Limits(user = 350, assistant = 300, toolArgs = 100, toolResult = 160, carriedSummary = 2_500),
        Limits(user = 180, assistant = 150, toolArgs = 60, toolResult = 80, carriedSummary = 1_200),
    )

    private const val HEADER = "（以下是本地整理的历史摘录，按时间从旧到新；较长内容已截断，截断处标有“省略”字样。）"
    private const val SUMMARY_PREFIX = "[Gatta Core 上下文摘要"
    private val whitespace = Regex("\\s+")
    private val failureHint = Regex(
        "\"ok\"\\s*:\\s*false|TOOL_INTERRUPTED|\"error\"\\s*:\\s*(\\{|\"[^\"])|\"status\"\\s*:\\s*\"failed\"",
    )

    /** 生成摘录；结果的估算 token 不超过 [budgetTokens]。 */
    fun build(history: List<AgentModelClient.ConversationMessage>, budgetTokens: Int): String {
        if (history.isEmpty()) return ""
        val budget = budgetTokens.coerceAtLeast(MIN_BUDGET_TOKENS)
        var entries = emptyList<Entry>()
        for (level in levels) {
            entries = render(history, level)
            if (entries.sumOf { it.tokens } + HEADER_TOKENS <= budget) return join(entries, 0)
        }
        val kept = entries.toMutableList()
        var total = kept.sumOf { it.tokens } + HEADER_TOKENS
        var dropped = 0
        while (total > budget) {
            val index = kept.indexOfFirst { !it.carried }
            if (index < 0) break
            total -= kept.removeAt(index).tokens
            dropped++
        }
        val text = join(kept, dropped)
        // 只剩旧摘要仍超出时按字符硬截：一个字符最多折算一个 token，截到预算即不会超。
        return if (AgentContextBudget.estimateText(text) <= budget) text else clip(text, budget)
    }

    private fun render(history: List<AgentModelClient.ConversationMessage>, limits: Limits): List<Entry> {
        val toolNames = HashMap<String, String>()
        val out = ArrayList<Entry>()
        for (message in history) {
            when {
                message.contextSummary -> out += Entry(
                    "[早先摘要] " + clip(stripSummaryHeader(message.content), limits.carriedSummary), true,
                )
                message.role == "user" -> if (message.content.isNotBlank()) {
                    out += Entry("用户: " + clip(message.content, limits.user), false)
                }
                message.role == "assistant" -> {
                    val calls = parseCalls(message.toolCallsJson)
                    calls.forEach { toolNames[it.id] = it.name }
                    if (message.content.isNotBlank()) {
                        out += Entry("助手: " + clip(message.content, limits.assistant), false)
                    }
                    calls.forEach {
                        out += Entry("调用 ${it.name}(${clip(it.argumentsJson, limits.toolArgs)})", false)
                    }
                }
                message.role == "tool" -> {
                    val name = toolNames[message.toolCallId] ?: "工具"
                    val flag = if (looksFailed(message.content)) "[疑似失败] " else ""
                    out += Entry("结果 $name: $flag" + clip(message.content, limits.toolResult), false)
                }
                else -> if (message.content.isNotBlank()) {
                    out += Entry("${message.role}: " + clip(message.content, limits.assistant), false)
                }
            }
        }
        return out
    }

    private fun join(entries: List<Entry>, dropped: Int): String = buildString {
        append(HEADER)
        if (dropped > 0) append("\n[更早的 $dropped 条记录因篇幅省略]")
        entries.forEach { append('\n').append(it.text) }
    }

    private fun stripSummaryHeader(content: String): String {
        var body = if (content.startsWith(SUMMARY_PREFIX)) content.substringAfter('\n', "") else content
        // 旧摘要本身就是一份摘录时去掉它的说明行，避免反复压缩后说明行层层叠加。
        if (body.startsWith(HEADER)) body = body.substringAfter('\n', "")
        return body
    }

    private fun parseCalls(json: String): List<AgentModelClient.ToolCall> {
        if (json.isBlank()) return emptyList()
        return runCatching {
            AgentConversationCodec.parseToolCalls(JSONObject().put("tool_calls", JSONArray(json)))
        }.getOrDefault(emptyList())
    }

    private fun looksFailed(content: String): Boolean = failureHint.containsMatchIn(content.take(400))

    /** 折叠空白后按头 65%、尾 35% 保留，中间标注省略字数。 */
    internal fun clip(raw: String, max: Int): String {
        val text = raw.trim().replace(whitespace, " ")
        if (max <= 0) return ""
        if (text.length <= max) return text
        var headEnd = (max * 0.65).toInt().coerceIn(0, text.length)
        if (headEnd in 1 until text.length && Character.isHighSurrogate(text[headEnd - 1])) headEnd--
        var tailStart = text.length - (max - headEnd).coerceAtLeast(0)
        if (tailStart < headEnd) tailStart = headEnd
        if (tailStart in 1 until text.length && Character.isLowSurrogate(text[tailStart])) tailStart++
        return text.substring(0, headEnd) + "…[省略 ${tailStart - headEnd} 字]…" + text.substring(tailStart)
    }

    private const val MIN_BUDGET_TOKENS = 400
    private val HEADER_TOKENS = AgentContextBudget.estimateText(HEADER) + 8
}
