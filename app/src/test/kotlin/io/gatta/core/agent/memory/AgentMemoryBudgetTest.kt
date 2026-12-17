package io.gatta.core.agent.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMemoryBudgetTest {
    private fun entryBlock(date: String, title: String, body: String): String =
        "## $date · $title\n- $body"

    private val sample = listOf(
        "# 核心记忆",
        "偏好：先给结论",
        "# 情境记忆",
        entryBlock("2026-11-01", "旧事一", "早先的结论已经过期"),
        entryBlock("2026-11-10", "旧事二", "第二条旧结论"),
        entryBlock("2026-11-25", "近期一", "近期结论"),
        entryBlock("2026-11-29", "近期二", "最新结论"),
        "# 检索档案",
        "## 构建链",
        "Gradle 离线构建",
    ).joinToString("\n")

    @Test
    fun underTotalBudgetProducesEmptyPlan() {
        val plan = AgentMemoryBudget.plan(sample, MemoryBudgetPolicy(totalSoftChars = sample.length + 1))

        assertFalse(plan.changed)
        assertFalse(plan.overBudgetBefore)
        assertEquals(sample.length, plan.charsBefore)
        assertEquals(sample.length, plan.charsAfter)
        assertTrue(plan.notes.isEmpty())
    }

    @Test
    fun evictsOldestDatedEntriesFirstAndKeepsRecentOnes() {
        val policy = MemoryBudgetPolicy(
            totalSoftChars = sample.length - 40,
            episodicSoftChars = 10_000,
            referenceSoftChars = 10_000,
            keepRecentEpisodic = 1,
            keepRecentReference = 1,
        )
        val plan = AgentMemoryBudget.plan(sample, policy)

        assertTrue(plan.changed)
        assertTrue(plan.steps.all { it.layer == MemoryLayer.EPISODIC })
        // 最新的那条（keepRecent=1）永远不进队列。
        assertFalse(plan.steps.any { it.date == "2026-11-29" })
        val dates = plan.steps.mapNotNull { it.date }
        assertEquals(dates.sorted(), dates)
        assertEquals("2026-11-01", dates.first())

        val after = AgentMemoryBudget.renderAfter(sample, plan.steps)
        assertTrue(after.contains("# 核心记忆"))
        assertTrue(after.contains("2026-11-29"))
        assertFalse(after.contains("2026-11-01"))
        assertTrue(after.length <= plan.charsBefore)
        assertEquals(after.length, plan.charsAfter)
    }

    @Test
    fun coreOnlyContentIsReportedButNeverEvicted() {
        val coreOnly = "# 核心记忆\n" + "a".repeat(200)
        val plan = AgentMemoryBudget.plan(coreOnly, MemoryBudgetPolicy(totalSoftChars = 50))

        assertTrue(plan.overBudgetBefore)
        assertFalse(plan.changed)
        assertTrue(plan.overBudgetAfter)
        assertTrue(plan.notes.any { it.contains("不参与自动淘汰") })
    }

    @Test
    fun implicitCoreFromBareHeadingsIsNeverEvicted() {
        // 纯 `## ` 文件整体归隐含核心层，容量策略不得动它
        val content = "## 设备环境\n" + "a".repeat(200)

        val plan = AgentMemoryBudget.plan(content, MemoryBudgetPolicy(totalSoftChars = 50))

        assertTrue(plan.overBudgetBefore)
        assertFalse(plan.changed)
        assertTrue(plan.overBudgetAfter)
        assertTrue(plan.notes.any { it.contains("不参与自动淘汰") })
    }

    @Test
    fun layerSoftBudgetTriggersEvenWhenTotalIsFine() {
        val episodic = "# 情境记忆\n" +
            entryBlock("2026-11-01", "一", "x".repeat(60)) + "\n" +
            entryBlock("2026-11-02", "二", "x".repeat(60)) + "\n" +
            entryBlock("2026-11-29", "三", "x".repeat(60))
        val policy = MemoryBudgetPolicy(
            totalSoftChars = episodic.length,
            episodicSoftChars = 100,
            keepRecentEpisodic = 1,
        )
        val plan = AgentMemoryBudget.plan(episodic, policy)

        assertFalse(plan.overBudgetBefore)
        assertTrue(plan.changed)
        assertTrue(plan.steps.all { it.reason == "超过该层软上限" })
    }

    @Test
    fun undatedEntriesAreOnlyEvictedAfterDatedOnes() {
        val content = "# 检索档案\n## 无日期\n" + "y".repeat(80) +
            "\n## 2026-11-01 · 有日期\n" + "z".repeat(80)
        val plan = AgentMemoryBudget.plan(
            content,
            MemoryBudgetPolicy(totalSoftChars = content.length - 90, keepRecentReference = 0),
        )

        assertTrue(plan.changed)
        assertEquals("2026-11-01", plan.steps.first().date)
    }
}
