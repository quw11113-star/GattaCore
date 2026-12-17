package io.gatta.core.agent.memory

import java.util.Locale

/**
 * MEMORY.md 的分层视图。
 *
 * 分层只决定两件事：这条内容能不能被容量策略自动淘汰，以及检索时怎么归组。
 * **它不改变系统提示的注入内容**——系统提示仍然只取 `# 核心记忆` 一节，
 * 因为系统提示是请求前缀的开头，任何字节变化都会让该会话此前的全部历史失去缓存。
 *
 * 约定的一级标题：
 * - `# 核心记忆` → CORE：默认注入、永不自动淘汰
 * - `# 情境记忆` → EPISODIC：按日期累积的会话要点，超限时最旧的先淘汰
 * - `# 检索档案` → REFERENCE：按需检索的细节，超限时最旧的先淘汰
 * - 其它一级标题 → OTHER：未识别，默认受保护，不自动淘汰
 *
 * 二级标题 `## …` 继承所属一级分类的层，因此 `# 核心记忆` 下的 `## 设备环境`
 * 仍然是 CORE，不会被容量策略动到。
 */
internal enum class MemoryLayer(val title: String) {
    CORE("核心记忆"),
    EPISODIC("情境记忆"),
    REFERENCE("检索档案"),
    OTHER(""),
    ;

    /** 只有情境记忆与检索档案可以被容量策略回收；未识别分类一律不动。 */
    val prunable: Boolean get() = this == EPISODIC || this == REFERENCE
}

/** 一个一级标题覆盖的行区间，1 起始、闭区间。 */
internal data class MemoryCategory(
    val heading: String,
    val layer: MemoryLayer,
    val startLine: Int,
    val endLine: Int,
)

/**
 * 容量策略与检索的最小单位。
 *
 * 分类下有二级标题时，每个二级块是一条独立条目（可以单独淘汰）；
 * 分类下没有二级标题时，整个分类算一条条目。
 */
internal data class MemoryEntry(
    val layer: MemoryLayer,
    val parentHeading: String,
    val heading: String,
    val level: Int,
    val startLine: Int,
    val endLine: Int,
    val charCount: Int,
    /** 标题里出现的 `yyyy-MM-dd`，没有则为 null。 */
    val date: String?,
) {
    val lineSpan: Int get() = endLine - startLine + 1
}

internal data class MemoryLayerStats(
    val layer: MemoryLayer,
    val entries: Int,
    val chars: Int,
)

internal data class MemoryLayout(
    val categories: List<MemoryCategory>,
    val entries: List<MemoryEntry>,
    val stats: List<MemoryLayerStats>,
    /** 整份 MEMORY.md 的字符数（不是条目字符数之和，分类标题行也算进来）。 */
    val totalChars: Int,
) {
    fun chars(layer: MemoryLayer): Int = stats.firstOrNull { it.layer == layer }?.chars ?: 0

    fun entriesOf(layer: MemoryLayer): List<MemoryEntry> = entries.filter { it.layer == layer }

    fun hasEntryOn(layer: MemoryLayer, date: String): Boolean =
        entries.any { it.layer == layer && it.date == date }

    /** 该层里最新的一条日期；没有日期条目时为 null。ISO 日期可直接按字符串比大小。 */
    fun latestDate(layer: MemoryLayer): String? =
        entriesOf(layer).mapNotNull { it.date }.maxOrNull()
}

internal object AgentMemoryLayers {
    /** 隐含核心层的虚拟标题：文件里没有这行，但它让 `insert("核心记忆")` 能定位到前言区。 */
    private val IMPLICIT_HEADING = "# " + MemoryLayer.CORE.title

    private const val EPISODIC_ALIAS = "事件记忆"
    private const val REFERENCE_ALIAS = "主题档案"
    private const val LEVEL1_PREFIX = "# "
    private const val LEVEL2_PREFIX = "## "

    private val DATE = Regex("""(\d{4})-(\d{2})-(\d{2})""")

    fun layerOf(heading: String): MemoryLayer {
        val title = heading.trimStart('#').trim()
        return when {
            title.contains(MemoryLayer.CORE.title) -> MemoryLayer.CORE
            title.contains(MemoryLayer.EPISODIC.title) || title.contains(EPISODIC_ALIAS) ->
                MemoryLayer.EPISODIC
            title.contains(MemoryLayer.REFERENCE.title) || title.contains(REFERENCE_ALIAS) ->
                MemoryLayer.REFERENCE
            else -> MemoryLayer.OTHER
        }
    }

    /** 把工具参数里的层名解析成枚举；认不出返回 null（调用方回错误码，不猜）。 */
    fun parseLayer(text: String): MemoryLayer? {
        val normalized = text.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return null
        MemoryLayer.entries.firstOrNull { it.name.lowercase(Locale.ROOT) == normalized }?.let { return it }
        return MemoryLayer.entries.firstOrNull { layer ->
            layer.title.isNotEmpty() && text.contains(layer.title)
        }
    }

    fun parse(content: String): MemoryLayout {
        val lines = if (content.isEmpty()) emptyList() else content.split('\n')
        if (lines.isEmpty()) {
            return MemoryLayout(emptyList(), emptyList(), emptyList(), 0)
        }
        val level1 = ArrayList<Int>()
        val level2 = ArrayList<Int>()
        lines.forEachIndexed { index, line ->
            val trimmed = line.trimEnd()
            when {
                trimmed.startsWith(LEVEL2_PREFIX) -> level2 += index
                trimmed.startsWith(LEVEL1_PREFIX) -> level1 += index
            }
        }
        val categories = ArrayList<MemoryCategory>(level1.size + 1)
        val entries = ArrayList<MemoryEntry>()
        // 隐含核心层：出现在第一个 `# ` 之前的 `## ` 段落。
        // 现存 MEMORY.md 是纯 `## ` 结构、没有 `# 核心记忆`，若只认 `# ` 会导致 0 个条目、
        // 召回与统计全部失灵；反过来若后续有人插入 `# `，前面那段裸 `## ` 又会整段脱层。
        // 因此把这两段都归入隐含核心层，两种结构都成立。
        val firstLevel1 = level1.firstOrNull() ?: lines.size
        val implicitChildren = level2.filter { it < firstLevel1 }
        if (implicitChildren.isNotEmpty()) {
            val implicitEnd = firstLevel1 - 1
            categories += MemoryCategory(IMPLICIT_HEADING, MemoryLayer.CORE, 1, implicitEnd + 1)
            implicitChildren.forEachIndexed { childPosition, childStart ->
                val childEnd = if (childPosition + 1 < implicitChildren.size) {
                    implicitChildren[childPosition + 1] - 1
                } else {
                    implicitEnd
                }
                entries += entry(
                    lines = lines,
                    layer = MemoryLayer.CORE,
                    parentHeading = IMPLICIT_HEADING,
                    heading = lines[childStart].trimEnd(),
                    level = 2,
                    start = childStart,
                    end = childEnd,
                )
            }
        }
        level1.forEachIndexed { position, start ->
            val end = if (position + 1 < level1.size) level1[position + 1] - 1 else lines.lastIndex
            val heading = lines[start].trimEnd()
            val layer = layerOf(heading)
            categories += MemoryCategory(heading, layer, start + 1, end + 1)
            val children = level2.filter { it > start && it <= end }
            if (children.isEmpty()) {
                entries += entry(lines, layer, heading, heading, 1, start, end)
            } else {
                children.forEachIndexed { childPosition, childStart ->
                    val childEnd =
                        if (childPosition + 1 < children.size) children[childPosition + 1] - 1 else end
                    entries += entry(
                        lines = lines,
                        layer = layer,
                        parentHeading = heading,
                        heading = lines[childStart].trimEnd(),
                        level = 2,
                        start = childStart,
                        end = childEnd,
                    )
                }
            }
        }
        val stats = MemoryLayer.entries.map { layer ->
            val ofLayer = entries.filter { it.layer == layer }
            MemoryLayerStats(
                layer = layer,
                entries = ofLayer.size,
                chars = ofLayer.sumOf { it.charCount },
            )
        }
        return MemoryLayout(
            categories = categories,
            entries = entries,
            stats = stats,
            totalChars = content.length,
        )
    }

    private fun entry(
        lines: List<String>,
        layer: MemoryLayer,
        parentHeading: String,
        heading: String,
        level: Int,
        start: Int,
        end: Int,
    ): MemoryEntry = MemoryEntry(
        layer = layer,
        parentHeading = parentHeading,
        heading = heading,
        level = level,
        startLine = start + 1,
        endLine = end + 1,
        charCount = sliceLength(lines, start, end),
        date = dateIn(heading),
    )

    private fun sliceLength(lines: List<String>, start: Int, end: Int): Int =
        lines.subList(start, end + 1).joinToString("\n").length

    /**
     * 日期是否合法：既看格式 `yyyy-MM-dd`，也看月日范围。
     * 工具入参校验必须与这里同一判据，否则会出现「2026-13-45 被接受」而条目又匹配不上。
     */
    fun isValidDate(text: String): Boolean {
        val match = DATE.matchEntire(text) ?: return false
        return inRange(match)
    }

    private fun dateIn(heading: String): String? {
        val match = DATE.find(heading) ?: return null
        return if (inRange(match)) match.value else null
    }

    private fun inRange(match: MatchResult): Boolean {
        val month = match.groupValues[2].toIntOrNull() ?: return false
        val day = match.groupValues[3].toIntOrNull() ?: return false
        return month in 1..12 && day in 1..31
    }
}
