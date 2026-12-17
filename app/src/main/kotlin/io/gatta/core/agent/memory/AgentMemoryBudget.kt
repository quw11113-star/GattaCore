package io.gatta.core.agent.memory

import java.nio.charset.StandardCharsets

/**
 * 记忆容量策略。
 *
 * MEMORY.md 只有一条硬上限（`AgentMemoryStore.MAX_FILE_BYTES` = 1 MiB，到顶直接写入失败），
 * 在那之前没有任何淘汰规则，于是「文件只会越长越长，直到某天写不进去」。
 * 这里把口径说死：
 *
 * 1. **层预算**：情境记忆、检索档案各自有软上限；核心记忆与未识别分类不受自动淘汰影响。
 * 2. **保留条数**：每层最近 N 条带日期的条目永不自动淘汰，防止把刚写的东西削掉。
 * 3. **淘汰顺序**：先削超出单层预算的那部分（最旧的先），再为总容量让步（最旧的先）。
 * 4. **无日期条目垫底**：没有日期就没法判断新旧，只在前面的都削完还不够时才动，且按行号先后。
 * 5. **只出计划**：`plan()` 不改文件；真正落盘由 `AgentMemoryStore` 用 revision 校验后执行，
 *    默认 dry-run。
 */
internal data class MemoryBudgetPolicy(
    val totalSoftChars: Int = 60_000,
    val episodicSoftChars: Int = 24_000,
    val referenceSoftChars: Int = 24_000,
    val keepRecentEpisodic: Int = 12,
    val keepRecentReference: Int = 8,
)

internal data class MemoryPruneStep(
    val layer: MemoryLayer,
    val heading: String,
    val date: String?,
    val startLine: Int,
    val endLine: Int,
    val charCount: Int,
    val reason: String,
)

internal data class MemoryPrunePlan(
    val steps: List<MemoryPruneStep>,
    val charsBefore: Int,
    val charsAfter: Int,
    val bytesAfter: Int,
    val overBudgetBefore: Boolean,
    val overBudgetAfter: Boolean,
    /** 策略层面的说明：为什么没削、削到哪儿为止。 */
    val notes: List<String>,
) {
    val changed: Boolean get() = steps.isNotEmpty()
}

internal object AgentMemoryBudget {
    private const val REASON_LAYER = "超过该层软上限"
    private const val REASON_TOTAL = "超过总容量软上限"

    fun plan(
        content: String,
        policy: MemoryBudgetPolicy = MemoryBudgetPolicy(),
    ): MemoryPrunePlan {
        val layout = AgentMemoryLayers.parse(content)
        val before = layout.totalChars

        val notes = ArrayList<String>()
        val steps = ArrayList<MemoryPruneStep>()
        val episodicQueue = EvictionQueue(evictable(layout.entriesOf(MemoryLayer.EPISODIC), policy.keepRecentEpisodic))
        val referenceQueue = EvictionQueue(evictable(layout.entriesOf(MemoryLayer.REFERENCE), policy.keepRecentReference))
        var remaining = before

        fun take(queue: EvictionQueue, budgetChars: Int, reason: String) {
            var freed = 0
            while (freed < budgetChars) {
                val entry = queue.next() ?: return
                steps += stepOf(entry, reason)
                freed += entry.charCount
                remaining -= entry.charCount
            }
        }

        // 第一轮：各自超出单层预算的部分，最旧先削。
        val episodicOverflow = layout.chars(MemoryLayer.EPISODIC) - policy.episodicSoftChars
        if (episodicOverflow > 0) take(episodicQueue, episodicOverflow, REASON_LAYER)
        val referenceOverflow = layout.chars(MemoryLayer.REFERENCE) - policy.referenceSoftChars
        if (referenceOverflow > 0) take(referenceQueue, referenceOverflow, REASON_LAYER)

        // 第二轮：总容量还不够，继续按「情境记忆 → 检索档案」最旧先削。
        if (remaining > policy.totalSoftChars) {
            take(episodicQueue, remaining - policy.totalSoftChars, REASON_TOTAL)
        }
        if (remaining > policy.totalSoftChars) {
            take(referenceQueue, remaining - policy.totalSoftChars, REASON_TOTAL)
        }

        // notes 用渲染后的真实长度：逐条累减只减条目正文，漏掉删除后一并消失的换行，
        // 实测会出现「说明里的剩余字符」比 charsAfter 多 7 的情况。
        val after = renderAfter(content, steps)
        if (after.length > policy.totalSoftChars) {
            notes += if (steps.isEmpty()) {
                "超出总容量软上限，但没有可回收条目；核心记忆与未识别分类不参与自动淘汰"
            } else {
                "可回收条目已用尽，仍超出总容量软上限 ${after.length - policy.totalSoftChars} 字符；" +
                    "核心记忆与未识别分类不参与自动淘汰"
            }
        } else if (steps.isNotEmpty()) {
            notes += "已回收 ${steps.size} 条，剩 ${after.length} 字符"
        }
        return MemoryPrunePlan(
            steps = steps,
            charsBefore = before,
            charsAfter = after.length,
            bytesAfter = after.toByteArray(StandardCharsets.UTF_8).size,
            overBudgetBefore = before > policy.totalSoftChars,
            overBudgetAfter = after.length > policy.totalSoftChars,
            notes = notes,
        )
    }

    /** 按计划删掉对应行区间；返回新内容。步骤顺序无关，这里从后往前删避免行号漂移。 */
    fun renderAfter(content: String, steps: List<MemoryPruneStep>): String {
        if (steps.isEmpty()) return content
        val lines: MutableList<String> =
            if (content.isEmpty()) mutableListOf() else content.split('\n').toMutableList()
        steps.sortedByDescending { it.startLine }.forEach { step ->
            val from = (step.startLine - 1).coerceIn(0, lines.size)
            val to = step.endLine.coerceIn(from, lines.size)
            lines.subList(from, to).clear()
        }
        return lines.joinToString("\n")
    }

    /**
     * 可淘汰顺序：带日期的按日期升序（最旧在前），不带日期的排在最后（无法判断新旧，更保守）。
     * 最近 `keepRecent` 条带日期条目永不进入队列。
     */
    private fun evictable(entries: List<MemoryEntry>, keepRecent: Int): List<MemoryEntry> {
        val dated = entries.filter { it.date != null }
            .sortedWith(compareBy<MemoryEntry>({ it.date }, { it.startLine }))
        val undated = entries.filter { it.date == null }.sortedBy { it.startLine }
        val keep = dated.takeLast(keepRecent.coerceAtLeast(0)).toSet()
        return dated.filter { it !in keep } + undated
    }

    private fun stepOf(entry: MemoryEntry, reason: String): MemoryPruneStep = MemoryPruneStep(
        layer = entry.layer,
        heading = entry.heading,
        date = entry.date,
        startLine = entry.startLine,
        endLine = entry.endLine,
        charCount = entry.charCount,
        reason = reason,
    )

    /** 简单游标，避免在局部函数里回传迭代状态。 */
    private class EvictionQueue(private val items: List<MemoryEntry>) {
        private var cursor = 0

        fun next(): MemoryEntry? = if (cursor < items.size) items[cursor++] else null
    }
}
