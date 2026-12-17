package io.gatta.core.agent.memory

import java.util.Locale

/** 检索请求。字段都可省，省掉即不过滤。 */
internal data class MemoryRecallRequest(
    val query: String,
    val layer: MemoryLayer? = null,
    /** 起始日期 `yyyy-MM-dd`，含当日；只对标题带日期的条目生效。 */
    val since: String? = null,
    /** 结束日期 `yyyy-MM-dd`，含当日。 */
    val until: String? = null,
    val topK: Int = 5,
    val maxChars: Int = 12_000,
)

internal data class MemoryRecallHit(
    val heading: String,
    val parentHeading: String,
    val layer: MemoryLayer,
    val startLine: Int,
    val endLine: Int,
    val score: Double,
    val matchedTerms: List<String>,
    val excerpt: String,
)

internal data class MemoryRecallResult(
    val hits: List<MemoryRecallHit>,
    val consideredEntries: Int,
    val matchedEntries: Int,
    val truncated: Boolean,
    val filters: List<String>,
)

/**
 * 记忆检索：多关键词打分 + 按层/日期过滤 + 只回片段。
 *
 * 与 `AgentMemoryStore.read(query=…)` 的区别是那一条是**逐行包含匹配**（保留给角色记忆的
 * 兼容路径），这一条以「条目」为单位，能区分标题命中与正文命中，并按相关度排序，
 * 因此不必把整份 MEMORY.md 读进来再自己筛。
 *
 * 纯函数，不碰文件、不碰模型，可单独单测。
 */
internal object AgentMemoryRecall {
    private val WHITESPACE = Regex("\\s+")
    private const val MAX_TOP_K = 20
    private const val MIN_EXCERPT_CHARS = 240
    private const val MAX_EXCERPT_LINES = 6

    private data class RecallTerm(val text: String, val weight: Double)

    fun recall(content: String, request: MemoryRecallRequest): MemoryRecallResult {
        val layout = AgentMemoryLayers.parse(content)
        val filters = describeFilters(request)
        val terms = termsOf(request.query)
        if (terms.isEmpty() || layout.entries.isEmpty()) {
            return MemoryRecallResult(
                hits = emptyList(),
                consideredEntries = layout.entries.size,
                matchedEntries = 0,
                truncated = false,
                filters = filters,
            )
        }
        val lines = if (content.isEmpty()) emptyList() else content.split('\n')
        val candidates = layout.entries.filter { entry ->
            (request.layer == null || entry.layer == request.layer) &&
                inDateRange(entry.date, request.since, request.until)
        }
        val perHitChars = (request.maxChars / request.topK.coerceIn(1, MAX_TOP_K))
            .coerceAtLeast(MIN_EXCERPT_CHARS)
        val scored = candidates.mapNotNull { entry ->
            score(entry, lines, terms, perHitChars)
        }.sortedWith(compareByDescending<MemoryRecallHit> { it.score }.thenBy { it.startLine })
        val topK = request.topK.coerceIn(1, MAX_TOP_K)
        return MemoryRecallResult(
            hits = scored.take(topK),
            consideredEntries = candidates.size,
            matchedEntries = scored.size,
            truncated = scored.size > topK,
            filters = filters,
        )
    }

    private fun describeFilters(request: MemoryRecallRequest): List<String> = buildList {
        request.layer?.let { add("layer=${it.name.lowercase(Locale.ROOT)}") }
        request.since?.let { add("since=$it") }
        request.until?.let { add("until=$it") }
    }

    private fun inDateRange(date: String?, since: String?, until: String?): Boolean {
        if (since == null && until == null) return true
        if (date == null) return false
        if (since != null && date < since) return false
        if (until != null && date > until) return false
        return true
    }

    private fun score(
        entry: MemoryEntry,
        lines: List<String>,
        terms: List<RecallTerm>,
        perHitChars: Int,
    ): MemoryRecallHit? {
        val headingLower = entry.heading.lowercase(Locale.ROOT)
        val bodyLines = lines.subList(entry.startLine - 1, entry.endLine)
        val bodyLower = bodyLines.joinToString("\n").lowercase(Locale.ROOT)
        var score = 0.0
        val matched = LinkedHashSet<String>()
        terms.forEach { term ->
            val inHeading = headingLower.contains(term.text)
            val bodyHits = countOccurrences(bodyLower, term.text)
            if (inHeading || bodyHits > 0) {
                matched += term.text
                score += term.weight * (bodyHits.toDouble() + if (inHeading) 3.0 else 0.0)
            }
        }
        if (score <= 0.0 || matched.isEmpty()) return null
        return MemoryRecallHit(
            heading = entry.heading,
            parentHeading = entry.parentHeading,
            layer = entry.layer,
            startLine = entry.startLine,
            endLine = entry.endLine,
            score = score,
            matchedTerms = matched.toList(),
            excerpt = excerpt(bodyLines, matched, perHitChars),
        )
    }

    private fun excerpt(
        bodyLines: List<String>,
        matched: Collection<String>,
        maxChars: Int,
    ): String {
        val picked = ArrayList<String>()
        var used = 0
        for (line in bodyLines) {
            if (picked.size >= MAX_EXCERPT_LINES || used >= maxChars) break
            picked += line
            used += line.length + 1
        }
        if (picked.isEmpty() || used <= maxChars) return picked.joinToString("\n").take(maxChars)
        // 超预算时只留命中行：先命中行，再补上下文，最后按字符上限截断。
        val lower = matched.map { it.lowercase(Locale.ROOT) }
        val hitsOnly = bodyLines.filter { line ->
            val lineLower = line.lowercase(Locale.ROOT)
            lower.any { lineLower.contains(it) }
        }.take(MAX_EXCERPT_LINES)
        val source = if (hitsOnly.isEmpty()) picked else hitsOnly
        val output = StringBuilder()
        for (line in source) {
            val separator = if (output.isEmpty()) 0 else 1
            if (output.length + separator + line.length > maxChars) {
                val remaining = maxChars - output.length - separator
                if (remaining > 8) {
                    if (output.isNotEmpty()) output.append('\n')
                    output.append(line.take(remaining)).append('…')
                }
                break
            }
            if (output.isNotEmpty()) output.append('\n')
            output.append(line)
        }
        return output.toString()
    }

    private fun countOccurrences(text: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var index = text.indexOf(needle)
        while (index >= 0) {
            count++
            index = text.indexOf(needle, index + needle.length)
        }
        return count
    }

    /**
     * 查询拆词：空白分词为主权重；中文没有空格，额外把长词切成二元组当弱权重，
     * 这样「记忆容量策略」也能命中只写了「容量策略」的条目。
     */
    private fun termsOf(query: String): List<RecallTerm> {
        val tokens = query.trim().split(WHITESPACE)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val weights = LinkedHashMap<String, Double>()
        tokens.forEach { token ->
            val key = token.lowercase(Locale.ROOT)
            val weight = if (key.length <= 1) 0.3 else 0.5 + minOf(key.length, 8).toDouble() / 8.0
            weights[key] = maxOf(weights[key] ?: 0.0, weight)
            if (key.length >= 3 && key.any { it.code > 0x2E80 }) {
                key.windowed(2).distinct().forEach { bigram ->
                    if (bigram !in weights) weights[bigram] = 0.3
                }
            }
        }
        return weights.map { (text, weight) -> RecallTerm(text, weight) }
    }
}
