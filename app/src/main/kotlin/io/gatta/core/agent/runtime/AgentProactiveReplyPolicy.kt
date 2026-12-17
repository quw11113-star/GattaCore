package io.gatta.core.agent.runtime

import io.gatta.core.agent.model.AgentModelClient

/** Ensures proactive background runs persist only the final assistant-facing reply. */
internal object AgentProactiveReplyPolicy {
    const val RUN_PREFIX = "proactive-"

    fun transform(result: AgentRuntimeWire.RunResult): AgentRuntimeWire.RunResult {
        if (!result.runId.startsWith(RUN_PREFIX)) return result
        if (!result.ok) {
            return result.copy(
                reasoningContent = "",
                transcript = emptyList(),
                contextSnapshot = null,
            )
        }
        val content = sanitize(result.content)
        if (content.isBlank()) {
            return result.copy(
                ok = false,
                content = "",
                error = "主动消息正文为空或仅包含内部分析",
                reasoningContent = "",
                transcript = emptyList(),
                contextSnapshot = null,
            )
        }
        return result.copy(
            content = content,
            reasoningContent = "",
            transcript = listOf(
                AgentModelClient.ConversationMessage(
                    role = "assistant",
                    content = content,
                    messageId = "assistant-${result.runId}-gift",
                ),
            ),
            contextSnapshot = null,
        )
    }

    internal fun sanitize(raw: String): String {
        var text = raw
            .replace(Regex("(?is)<analysis>.*?</analysis>"), "")
            .replace(Regex("(?is)<think>.*?</think>"), "")
            .replace(Regex("(?is)```(?:analysis|reasoning|thinking).*?```"), "")
            .trim()
        val blockedPrefixes = listOf(
            "analysis:", "reasoning:", "thinking:", "internal analysis:",
            "we need ", "we should ", "i need to ", "the user asks ",
        )
        text = text.lineSequence()
            .dropWhile { line ->
                val normalized = line.trim().lowercase()
                normalized.isBlank() || blockedPrefixes.any(normalized::startsWith)
            }
            .joinToString("\n")
            .trim()
        return text.take(MAX_REPLY_CHARS).trim()
    }

    private const val MAX_REPLY_CHARS = 800
}