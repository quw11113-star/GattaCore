package io.gatta.core.agent.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMemoryRecallTest {
    private val sample = listOf(
        "# 核心记忆",
        "偏好：先给结论，再给证据",
        "# 情境记忆",
        "## 2026-11-20 · 提权链路",
        "- su 通道可用，Shizuku 走 ADB 模式",
        "## 2026-11-25 · 构建回传",
        "- 手机打包，PC 上 Gradle 编译，APK 走 HTTP 回传",
        "# 检索档案",
        "## 构建链",
        "Gradle 9.7.1 离线构建，产物走 Wi-Fi",
    ).joinToString("\n")

    @Test
    fun returnsEntryGranularityHitsWithLineRanges() {
        val result = AgentMemoryRecall.recall(
            content = sample,
            request = MemoryRecallRequest(query = "Gradle"),
        )

        assertEquals(2, result.hits.size)
        assertTrue(result.hits.all { it.matchedTerms.contains("gradle") })
        val lines = result.hits.map { it.startLine }
        assertEquals(lines.sorted(), lines)
        assertTrue(result.hits.all { it.excerpt.isNotEmpty() })
        // 候选按「层无关」计：核心记忆无二级标题，整个分类算一条，共 4 条。
        assertEquals(4, result.consideredEntries)
        assertEquals(2, result.matchedEntries)
        // 标题命中权重更高，因此排在前面的分数不会更低。
        assertTrue(result.hits[0].score >= result.hits[1].score)
    }

    @Test
    fun layerFilterAndDateWindowNarrowCandidates() {
        val episodic = AgentMemoryRecall.recall(
            content = sample,
            request = MemoryRecallRequest(query = "Gradle", layer = MemoryLayer.EPISODIC),
        )
        assertEquals(1, episodic.hits.size)
        assertEquals("## 2026-11-25 · 构建回传", episodic.hits[0].heading)
        assertTrue(episodic.filters.contains("layer=episodic"))

        val window = AgentMemoryRecall.recall(
            content = sample,
            request = MemoryRecallRequest(
                query = "Gradle",
                since = "2026-11-22",
                until = "2026-11-30",
            ),
        )
        assertEquals(1, window.hits.size)
        assertTrue(window.hits[0].heading.contains("2026-11-25"))
    }

    @Test
    fun chineseBigramsMatchWithoutExactPhrase() {
        val result = AgentMemoryRecall.recall(
            content = sample,
            request = MemoryRecallRequest(query = "构建回传"),
        )

        assertTrue(result.hits.isNotEmpty())
        assertEquals("## 2026-11-25 · 构建回传", result.hits[0].heading)
    }

    @Test
    fun topKIsEnforcedAndTruncationIsReported() {
        val result = AgentMemoryRecall.recall(
            content = sample,
            request = MemoryRecallRequest(query = "Gradle", topK = 1),
        )

        assertEquals(1, result.hits.size)
        assertTrue(result.truncated)
        assertEquals(2, result.matchedEntries)
    }

    @Test
    fun bareSubHeadingFileIsRecallable() {
        // D1 回归：真实 MEMORY.md 没有 `# `，旧实现这里 considered_entries 恒为 0、永远搜不到
        val content = listOf(
            "## 设备环境",
            "- 三星 Galaxy S25，Magisk 30600，漏洞库匹配按运行时 getprop",
            "## 用户偏好",
            "- 中文，先给结论",
        ).joinToString("\n")

        val result = AgentMemoryRecall.recall(
            content = content,
            request = MemoryRecallRequest(query = "Magisk 漏洞库"),
        )

        assertEquals(2, result.consideredEntries)
        assertEquals(1, result.hits.size)
        assertEquals("## 设备环境", result.hits[0].heading)
        assertEquals(1, result.hits[0].startLine)
        assertTrue(result.hits[0].score > 0)
    }

    @Test
    fun emptyQueryYieldsNoHitsInsteadOfWholeFile() {
        val result = AgentMemoryRecall.recall(
            content = sample,
            request = MemoryRecallRequest(query = "   "),
        )

        assertTrue(result.hits.isEmpty())
        assertFalse(result.truncated)
    }
}
