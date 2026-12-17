package io.gatta.core.agent.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMemoryLayersTest {
    private val sample = listOf(
        "# 核心记忆",
        "偏好：中文，直接给结论",
        "## 设备环境",
        "三星 S931N，Magisk 30.6",
        "# 情境记忆",
        "## 2026-11-20 · 提权链路",
        "- 结论：su 通道可用",
        "## 2026-11-29 · 记忆改造",
        "- 结论：分层只用于治理",
        "# 检索档案",
        "## 构建链",
        "PC 上 Gradle 编译，手机只打包",
    ).joinToString("\n")

    @Test
    fun classifiesHeadingsAndInheritsLayerForSubSections() {
        assertEquals(MemoryLayer.CORE, AgentMemoryLayers.layerOf("# 核心记忆"))
        assertEquals(MemoryLayer.EPISODIC, AgentMemoryLayers.layerOf("# 情境记忆"))
        assertEquals(MemoryLayer.REFERENCE, AgentMemoryLayers.layerOf("# 检索档案"))
        assertEquals(MemoryLayer.OTHER, AgentMemoryLayers.layerOf("# 项目"))
    }

    @Test
    fun parsesCategoriesAndKeepsSubSectionsInsideTheirParentLayer() {
        val layout = AgentMemoryLayers.parse(sample)

        assertEquals(3, layout.categories.size)
        assertEquals(MemoryLayer.CORE, layout.categories[0].layer)
        assertEquals(1, layout.categories[0].startLine)
        assertEquals(4, layout.categories[0].endLine)
        assertEquals(MemoryLayer.EPISODIC, layout.categories[1].layer)
        assertEquals(5, layout.categories[1].startLine)

        // 核心记忆下的 ## 设备环境 仍然算 CORE，容量策略不会动它。
        val episodic = layout.entriesOf(MemoryLayer.EPISODIC)
        assertEquals(2, episodic.size)
        assertEquals("## 2026-11-20 · 提权链路", episodic[0].heading)
        assertEquals("# 情境记忆", episodic[0].parentHeading)
        assertEquals("2026-11-20", episodic[0].date)
        assertEquals(6, episodic[0].startLine)
        assertEquals(7, episodic[0].endLine)

        assertEquals(1, layout.entriesOf(MemoryLayer.REFERENCE).size)
        assertFalse(MemoryLayer.CORE.prunable)
        assertTrue(MemoryLayer.EPISODIC.prunable)
    }

    @Test
    fun tracksDatesPerLayerAndAvoidsDuplicateDayBegs() {
        val layout = AgentMemoryLayers.parse(sample)

        assertEquals("2026-11-29", layout.latestDate(MemoryLayer.EPISODIC))
        assertTrue(layout.hasEntryOn(MemoryLayer.EPISODIC, "2026-11-29"))
        assertFalse(layout.hasEntryOn(MemoryLayer.EPISODIC, "2026-11-30"))
        assertNull(layout.latestDate(MemoryLayer.CORE))
    }

    @Test
    fun ignoresImpossibleDatesAndUnlabelledHeadings() {
        val layout = AgentMemoryLayers.parse("# 情境记忆\n## 2026-13-45 · 假日期\n- 内容\n## 没有日期\n- 内容")

        assertEquals(2, layout.entriesOf(MemoryLayer.EPISODIC).size)
        assertNull(layout.entriesOf(MemoryLayer.EPISODIC)[0].date)
        assertNull(layout.latestDate(MemoryLayer.EPISODIC))
    }

    @Test
    fun bareSubHeadingsWithoutAnyTopHeadingStillFormImplicitCoreLayer() {
        // 现存 MEMORY.md 的真实形态：181 行、一个 `# ` 都没有，全是 `## `
        val content = listOf(
            "## 设备环境",
            "- 三星 S931N，Magisk 30.6",
            "## 用户偏好",
            "- 中文，先给结论",
        ).joinToString("\n")

        val layout = AgentMemoryLayers.parse(content)

        assertEquals(1, layout.categories.size)
        assertEquals(MemoryLayer.CORE, layout.categories[0].layer)
        assertEquals(2, layout.entries.size)
        assertEquals("## 设备环境", layout.entries[0].heading)
        assertEquals(1, layout.entries[0].startLine)
        assertEquals(2, layout.entries[0].endLine)
        assertEquals(3, layout.entries[1].startLine)
        assertEquals(4, layout.entries[1].endLine)
    }

    @Test
    fun barePrefixBeforeFirstTopHeadingStaysInImplicitCore() {
        // 混合结构：后面插入了 `# 情境记忆`，前面的裸 `## ` 不能因此脱层
        val content = listOf(
            "## 设备环境",
            "- 三星",
            "# 情境记忆",
            "## 2026-11-29 · 改造",
            "- 结论",
        ).joinToString("\n")

        val layout = AgentMemoryLayers.parse(content)

        assertEquals(2, layout.categories.size)
        assertEquals(MemoryLayer.CORE, layout.categories[0].layer)
        assertEquals(1, layout.categories[0].startLine)
        assertEquals(2, layout.categories[0].endLine)
        assertEquals(MemoryLayer.EPISODIC, layout.categories[1].layer)
        assertEquals(3, layout.categories[1].startLine)
        assertEquals(5, layout.categories[1].endLine)
        assertEquals(1, layout.entriesOf(MemoryLayer.CORE).size)
        assertEquals(1, layout.entriesOf(MemoryLayer.EPISODIC).size)
        assertEquals("## 2026-11-29 · 改造", layout.entriesOf(MemoryLayer.EPISODIC)[0].heading)
    }

    @Test
    fun dateValidityChecksRangeNotJustShape() {
        assertTrue(AgentMemoryLayers.isValidDate("2026-11-29"))
        assertFalse(AgentMemoryLayers.isValidDate("2026-13-45"))
        assertFalse(AgentMemoryLayers.isValidDate("2026-00-10"))
        assertFalse(AgentMemoryLayers.isValidDate("2026-11-32"))
        assertFalse(AgentMemoryLayers.isValidDate("2026-11-9"))
        assertFalse(AgentMemoryLayers.isValidDate("2026-11-29abc"))
    }

    @Test
    fun emptyContentYieldsEmptyLayout() {
        val layout = AgentMemoryLayers.parse("")

        assertTrue(layout.categories.isEmpty())
        assertTrue(layout.entries.isEmpty())
        assertEquals(0, layout.totalChars)
    }
}
