package io.gatta.core.agent.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMemorySectionsTest {
    private val sample = listOf(
        "# 核心记忆",
        "偏好：先给结论",
        "# 情境记忆",
        "## 2026-11-01 · 旧事",
        "- 旧结论",
        "# 检索档案",
        "## 构建链",
        "Gradle 离线构建",
    ).joinToString("\n")

    @Test
    fun appendsIntoExistingSectionBeforeNextTopLevelHeading() {
        val result = AgentMemorySections.insert(
            content = sample,
            sectionTitle = "情境记忆",
            block = "## 2026-11-29 · 新事\n- 新结论",
        )

        val index = result.indexOf("## 2026-11-29 · 新事")
        val heading = result.indexOf("# 检索档案")
        assertTrue(index in 0 until heading)
        assertTrue(result.contains("- 旧结论"))
        assertEquals(1, result.lines().count { it.startsWith("# 情境记忆") })
        assertTrue(result.contains("- 新结论\n# 检索档案"))
    }

    @Test
    fun createsSectionAtFileTailWhenMissing() {
        val result = AgentMemorySections.insert(
            content = "# 核心记忆\n偏好：先给结论",
            sectionTitle = "情境记忆",
            block = "## 2026-11-29 · 首条\n- 结论",
        )

        assertTrue(result.startsWith("# 核心记忆"))
        assertEquals(1, result.lines().count { it == "# 情境记忆" })
        assertTrue(result.indexOf("# 情境记忆") > result.indexOf("偏好"))
        assertTrue(result.trimEnd().endsWith("- 结论"))
    }

    @Test
    fun emptyMemoryStartsWithJustTheSection() {
        val result = AgentMemorySections.insert(
            content = "",
            sectionTitle = "情境记忆",
            block = "## 2026-11-29\n- 一条",
        )

        assertEquals("# 情境记忆\n\n## 2026-11-29\n- 一条\n", result)
    }

    @Test
    fun acceptsHeadingWithPrefixAndBlankContentIsNoop() {
        val withPrefix = AgentMemorySections.insert(
            content = "# 情境记忆\n## 2026-11-01 · a\n- x",
            sectionTitle = "# 情境记忆",
            block = "## 2026-11-29 · b\n- y",
        )
        assertEquals(1, withPrefix.lines().count { it == "# 情境记忆" })
        assertTrue(withPrefix.contains("2026-11-29"))

        assertEquals(sample, AgentMemorySections.insert(sample, "情境记忆", "   "))
    }
}
