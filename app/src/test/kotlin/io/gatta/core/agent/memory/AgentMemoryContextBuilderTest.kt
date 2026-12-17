package io.gatta.core.agent.memory

import io.gatta.core.data.repository.AgentMemorySnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMemoryContextBuilderTest {
    @Test
    fun coreBudgetTracksWindowWithSafeUnknownFallback() {
        assertEquals(8_000, AgentMemoryContextBuilder.coreBudgetChars(null))
        assertEquals(8_000, AgentMemoryContextBuilder.coreBudgetChars(128_000))
        assertEquals(16_000, AgentMemoryContextBuilder.coreBudgetChars(256_000))
        assertEquals(32_000, AgentMemoryContextBuilder.coreBudgetChars(1_000_000))
        assertEquals(4_000, AgentMemoryContextBuilder.coreBudgetChars(16_000))
    }

    @Test
    fun injectsOnlyCoreSectionAndBoundedHeadingIndex() {
        val content = "# 核心记忆\n长期偏好\n## 关系\n家人\n# 详细背景\n不应自动注入"
        val context = AgentMemoryContextBuilder.build(snapshot(content), 128_000)

        assertEquals("# 核心记忆\n长期偏好\n## 关系\n家人", context.coreContent)
        assertFalse(context.coreContent.contains("不应自动注入"))
        assertEquals("# 核心记忆\n## 关系\n# 详细背景", context.headingIndex)
        assertFalse(context.coreTruncated)
    }

    @Test
    fun oversizedCoreIsTruncatedWithoutDroppingRevision() {
        val content = "# 核心记忆\n" + "a".repeat(10_000)
        val snapshot = snapshot(content)
        val context = AgentMemoryContextBuilder.build(snapshot, null)

        assertEquals(8_000, context.coreContent.length)
        assertTrue(context.coreTruncated)
        assertEquals(snapshot.revision, context.revision)
    }

    @Test
    fun detailsWithoutCoreHeadingAreIndexedButNotAutomaticallyInjected() {
        val context = AgentMemoryContextBuilder.build(
            snapshot("# 项目\n只应按需读取的细节"),
            256_000,
        )

        assertEquals("", context.coreContent)
        assertEquals("# 项目", context.headingIndex)
    }

    @Test
    fun bareSubHeadingFileInjectsImplicitCoreInsteadOfNothing() {
        // 真实 MEMORY.md 的形态：没有 `# 核心记忆`，全是 `## `
        // 旧实现在这里 coreContent 恒为空串，等于系统提示里从来没注入过核心记忆正文
        val content = "## 设备环境\n- 三星 S931N，Magisk 30.6\n## 用户偏好\n- 中文，先给结论"
        val context = AgentMemoryContextBuilder.build(snapshot(content), 128_000)

        assertTrue(context.coreContent.startsWith("## 设备环境"))
        assertTrue(context.coreContent.contains("Magisk 30.6"))
        assertTrue(context.coreContent.contains("先给结论"))
        assertFalse(context.coreTruncated)
    }

    @Test
    fun implicitCoreStopsAtFirstTopHeading() {
        val content = "## 设备环境\n- 三星\n# 情境记忆\n## 2026-11-29 · 事\n- 不该注入"
        val context = AgentMemoryContextBuilder.build(snapshot(content), 128_000)

        assertTrue(context.coreContent.contains("三星"))
        assertFalse(context.coreContent.contains("不该注入"))
        assertFalse(context.coreContent.contains("# 情境记忆"))
    }

    @Test
    fun explicitCoreHeadingStillTakesPriorityOverImplicitFallback() {
        val content = "## 前言\n- 不该注入\n# 核心记忆\n- 只注入这个\n# 项目\n- 细节不注入"
        val context = AgentMemoryContextBuilder.build(snapshot(content), 128_000)

        assertEquals("# 核心记忆\n- 只注入这个", context.coreContent)
        assertFalse(context.coreContent.contains("不该注入"))
        assertFalse(context.coreContent.contains("细节不注入"))
    }

    private fun snapshot(content: String): AgentMemorySnapshot = AgentMemorySnapshot(
        content = content,
        revision = "a".repeat(64),
        byteSize = content.toByteArray(Charsets.UTF_8).size,
        lineCount = content.lines().size,
    )
}
