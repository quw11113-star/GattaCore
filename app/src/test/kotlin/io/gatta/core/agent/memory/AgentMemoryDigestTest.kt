package io.gatta.core.agent.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMemoryDigestTest {
    @Test
    fun requirementIsDueOncePerDayAndReportsLastEntry() {
        val content = "# 情境记忆\n## 2026-11-27 · 旧事\n- 结论"

        val before = AgentMemoryDigest.requirement(content, "2026-11-29")
        assertTrue(before.due)
        assertEquals("2026-11-27", before.lastDate)
        assertTrue(before.reason.contains("2026-11-27"))

        val written = content + "\n## 2026-11-29 · 今天\n- 结论"
        val after = AgentMemoryDigest.requirement(written, "2026-11-29")
        assertFalse(after.due)
        assertTrue(after.reason.contains("今天"))
    }

    @Test
    fun requirementOnEmptyMemoryIsDueWithoutLastDate() {
        val requirement = AgentMemoryDigest.requirement("", "2026-11-29")

        assertTrue(requirement.due)
        assertNull(requirement.lastDate)
    }

    @Test
    fun parsesBulletsOnlyAndIgnoresProseAndCodeFences() {
        val raw = """
            好的，下面是这次的要点：

            - 决定：分层只用于治理，不改系统提示
            2. 结论：单测要跑
            * 待办：装机后再验一次
            ```
            - 代码块里的不算
            ```
            - 决定：分层只用于治理，不改系统提示

            收尾一句没有列表符号的散文会被忽略，不算要点
        """.trimIndent()

        val bullets = AgentMemoryDigest.parse(raw)

        assertEquals(3, bullets.size)
        assertEquals("决定：分层只用于治理，不改系统提示", bullets[0])
        assertEquals("结论：单测要跑", bullets[1])
        assertEquals("待办：装机后再验一次", bullets[2])
    }

    @Test
    fun proseOnlyOutputParsesToNothingSoCallerDoesNotWriteEmptyRecords() {
        assertTrue(AgentMemoryDigest.parse("这次聊了很多，但没有给出列表。").isEmpty())
        assertNull(AgentMemoryDigest.block("2026-11-29", null, "只有一段散文"))
    }

    @Test
    fun rendersDatedBlockWithTitleAndCapsBullets() {
        val bullets = (1..12).map { "要点$it" }
        val block = AgentMemoryDigest.render("2026-11-29", "记忆改造", bullets)

        assertTrue(block.startsWith("## 2026-11-29 · 记忆改造"))
        assertEquals(
            AgentMemoryDigest.MAX_BULLETS,
            block.lines().count { it.startsWith("- ") },
        )
        assertTrue(block.contains("- 要点1"))
        assertFalse(block.contains("要点9"))
        assertFalse(block.endsWith("\n"))
    }

    @Test
    fun writeArgumentsProducesAppendIntoEpisodicSection() {
        val args = AgentMemoryDigest.writeArguments(
            content = "# 核心记忆\n偏好",
            today = "2026-11-29",
            revision = "a".repeat(64),
            modelReply = "- 结论一\n- 结论二",
            title = "记忆改造",
        )

        assertTrue(args != null)
        assertEquals("append", args!!["mode"])
        assertEquals(AgentMemoryDigest.SECTION_TITLE, args["section"])
        assertEquals("a".repeat(64), args["revision"])
        assertTrue((args["content"] as String).startsWith("## 2026-11-29 · 记忆改造"))
    }

    @Test
    fun writeArgumentsReturnsNullWhenTodayAlreadyWritten() {
        val content = "# 情境记忆\n## 2026-11-29 · 已写\n- 已有结论"
        val args = AgentMemoryDigest.writeArguments(
            content = content,
            today = "2026-11-29",
            revision = "a".repeat(64),
            modelReply = "- 新结论",
        )

        // 同一天不重复写；这不是失败，调用方应静默跳过
        assertNull(args)
    }

    @Test
    fun writeArgumentsReturnsNullWhenModelGaveNoBullets() {
        val args = AgentMemoryDigest.writeArguments(
            content = "",
            today = "2026-11-29",
            revision = "a".repeat(64),
            modelReply = "这次聊了很多，但没有给出列表。",
        )

        // 解析不出要点时不得写空记录
        assertNull(args)
    }

    @Test
    fun blockConvenienceReturnsNullWhenNothingParsed() {
        val block = AgentMemoryDigest.block(
            date = "2026-11-29",
            title = "标题",
            raw = "- 一条\n- 两条",
        )

        assertTrue(block!!.startsWith("## 2026-11-29 · 标题"))
        assertEquals(2, block.lines().count { it.startsWith("- ") })
    }
}
