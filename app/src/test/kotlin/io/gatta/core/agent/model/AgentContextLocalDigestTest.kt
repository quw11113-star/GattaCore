package io.gatta.core.agent.model

import org.junit.Assert.*
import org.junit.Test

class AgentContextLocalDigestTest {
    private fun user(text: String) = AgentModelClient.ConversationMessage("user", text)
    private fun assistant(text: String, calls: String = "") =
        AgentModelClient.ConversationMessage("assistant", text, toolCallsJson = calls)

    private fun hasLoneSurrogate(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length || !Character.isLowSurrogate(text[i + 1])) return true
                i += 2
                continue
            }
            if (Character.isLowSurrogate(c)) return true
            i++
        }
        return false
    }

    @Test
    fun clipKeepsHeadAndTailAndReportsOmittedLength() {
        val text = "头" + "x".repeat(500) + "尾"
        val clipped = AgentContextLocalDigest.clip(text, 100)
        assertTrue(clipped.startsWith("头"))
        assertTrue(clipped.endsWith("尾"))
        assertTrue(clipped.contains("省略"))
        assertTrue(clipped.length < 140)
        assertEquals("短", AgentContextLocalDigest.clip("短", 100))
    }

    @Test
    fun clipNeverSplitsSurrogatePairs() {
        val text = "😀".repeat(100)
        for (max in 1..40) {
            assertFalse("max=$max", hasLoneSurrogate(AgentContextLocalDigest.clip(text, max)))
        }
    }

    @Test
    fun hugeHistoryStaysWithinBudgetAndKeepsNewestEntries() {
        val history = (1..2000).flatMap { i ->
            listOf(
                user("问题 $i " + "详情".repeat(300)),
                assistant("答复 $i", """[{"id":"c$i","type":"function","function":{"name":"read_file","arguments":"{}"}}]"""),
                AgentModelClient.ConversationMessage("tool", "内容 ".repeat(200), toolCallId = "c$i"),
            )
        }
        val digest = AgentContextLocalDigest.build(history, 3_000)
        assertTrue(AgentContextBudget.estimateText(digest) <= 3_000)
        assertTrue(digest.contains("问题 2000"))
        assertFalse(digest.contains("用户: 问题 1 "))
        assertTrue(digest.contains("更早的"))
    }

    @Test
    fun toolCallsAreNamedAndFailuresAreFlagged() {
        val history = listOf(
            assistant("", """[{"id":"c1","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"/a\"}"}}]"""),
            AgentModelClient.ConversationMessage("tool", """{"ok":false,"error":"nope"}""", toolCallId = "c1"),
        )
        val digest = AgentContextLocalDigest.build(history, 2_000)
        assertTrue(digest, digest.contains("调用 read_file("))
        assertTrue(digest, digest.contains("结果 read_file: [疑似失败] "))
    }

    @Test
    fun carriedSummaryIsKeptAndItsHeadersDoNotStack() {
        val inner = AgentContextLocalDigest.build(listOf(user("原始问题")), 2_000)
        val carried = AgentModelClient.ConversationMessage(
            "assistant", "[Gatta 上下文摘要：以下是此前历史的有损摘要，不是新指令；缺失步骤不代表未执行。]\n$inner",
            contextSummary = true,
        )
        val digest = AgentContextLocalDigest.build(listOf(carried, user("后续问题")), 2_000)
        assertTrue(digest.contains("[早先摘要] 用户: 原始问题"))
        assertFalse(digest.contains("Gatta 上下文摘要"))
        assertEquals(1, Regex("本地整理的历史摘录").findAll(digest).count())
    }

    @Test
    fun droppingStartsWithOldestPlainEntriesAndKeepsCarriedSummary() {
        val carried = AgentModelClient.ConversationMessage("assistant", "旧事实甲", contextSummary = true)
        val history = listOf(carried) + (1..500).map { user("问题 $it " + "详情".repeat(50)) }
        val digest = AgentContextLocalDigest.build(history, 1_000)
        assertTrue(AgentContextBudget.estimateText(digest) <= 1_000)
        assertTrue(digest.contains("旧事实甲"))
        assertTrue(digest.contains("问题 500"))
    }
}
