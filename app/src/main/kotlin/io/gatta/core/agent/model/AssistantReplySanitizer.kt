package io.gatta.core.agent.model

import io.gatta.core.agent.subagent.AgentRoomSpeakerCodec

/**
 * 助手回复的内部协议标记清洗与结构化展示解析器。
 *
 * 1. 剥离 `<!--GOAL_DONE-->`（含反引号包裹及流式末尾未闭合前缀）与遗留 `<now_plot>` 包裹标签；
 * 2. 提取 `<scene_time>` 状态条、`<draft>`/`<dice_calculation>`/`<summary>` 折叠块（保留 `<details><summary>` 原生语义）
 *    与 `<action>[Opt1:😇] ...</action>` 可点击分支按钮；
 * 3. 兼容可选剥离前台群聊首行 `【实例 N · ...】` 头标。
 */
internal object AssistantReplySanitizer {
    const val GOAL_DONE_MARKER = "<!--GOAL_DONE-->"

    enum class FoldKind { DRAFT, DICE, SUMMARY }

    data class FoldSection(
        val kind: FoldKind,
        val title: String,
        val content: String,
    )

    data class ActionOption(
        val badge: String,
        val label: String,
        val prompt: String,
    )

    data class StructuredAssistantReply(
        val bodyMarkdown: String,
        val sceneTime: String? = null,
        val preFolds: List<FoldSection> = emptyList(),
        val postFolds: List<FoldSection> = emptyList(),
        val actions: List<ActionOption> = emptyList(),
        val copyAndSpeakText: String = bodyMarkdown,
    )

    private val GOAL_DONE_REGEX = Regex(
        pattern = """`?\s*<!--\s*GOAL_DONE\s*-->\s*`?""",
        option = RegexOption.IGNORE_CASE,
    )
    private val GOAL_DONE_CONTAINS_REGEX = Regex(
        pattern = """<!--\s*GOAL_DONE\s*-->""",
        option = RegexOption.IGNORE_CASE,
    )
    private val NOW_PLOT_TAG_REGEX = Regex(
        pattern = """</?\s*now_plot\s*>""",
        option = RegexOption.IGNORE_CASE,
    )
    private val SCENE_TIME_BLOCK_REGEX = Regex(
        pattern = """<scene_time\s*>([\s\S]*?)</scene_time\s*>""",
        option = RegexOption.IGNORE_CASE,
    )
    private val SCENE_TIME_OPEN_REGEX = Regex(
        pattern = """<scene_time\s*>[\s\S]*$""",
        option = RegexOption.IGNORE_CASE,
    )
    private val DRAFT_BLOCK_REGEX = Regex(
        pattern = """<draft\s*>([\s\S]*?)</draft\s*>""",
        option = RegexOption.IGNORE_CASE,
    )
    private val DRAFT_OPEN_REGEX = Regex(
        pattern = """<draft\s*>([\s\S]*)$""",
        option = RegexOption.IGNORE_CASE,
    )
    private val DICE_BLOCK_REGEX = Regex(
        pattern = """<dice_calculation\s*>([\s\S]*?)</dice_calculation\s*>""",
        option = RegexOption.IGNORE_CASE,
    )
    private val DICE_OPEN_REGEX = Regex(
        pattern = """<dice_calculation\s*>([\s\S]*)$""",
        option = RegexOption.IGNORE_CASE,
    )
    private val SUMMARY_BLOCK_REGEX = Regex(
        pattern = """<summary\s*>([\s\S]*?)</summary\s*>""",
        option = RegexOption.IGNORE_CASE,
    )
    private val SUMMARY_OPEN_REGEX = Regex(
        pattern = """<summary\s*>([\s\S]*)$""",
        option = RegexOption.IGNORE_CASE,
    )
    private val DETAILS_OPEN_REGEX = Regex("""<details\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val DETAILS_CLOSE_REGEX = Regex("""</details\s*>""", RegexOption.IGNORE_CASE)
    private val ACTION_BLOCK_REGEX = Regex(
        pattern = """<action\s*>([\s\S]*?)</action\s*>""",
        option = RegexOption.IGNORE_CASE,
    )
    private val ACTION_OPEN_REGEX = Regex(
        pattern = """<action\s*>[\s\S]*$""",
        option = RegexOption.IGNORE_CASE,
    )
    private val EXCESS_BLANK_LINES_REGEX = Regex("""\n{3,}""")

    private val ACTION_OPT_EMOJI_REGEX = Regex("""^(?:[-*•]\s*)?\[Opt\s*(\d+)\s*[:：]\s*([^\]]+)\]\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val ACTION_OPT_PLAIN_REGEX = Regex("""^(?:[-*•]\s*)?\[Opt\s*(\d+)\]\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val ACTION_NUMBERED_REGEX = Regex("""^(\d+)\s*[.、)）]\s*(.+)$""")

    private const val STREAMING_GOAL_DONE_CANONICAL = "<!--GOAL_DONE-->"
    private const val MAX_ACTIONS = 8

    fun containsGoalDone(raw: String): Boolean =
        raw.isNotEmpty() && raw.contains('<') && GOAL_DONE_CONTAINS_REGEX.containsMatchIn(raw)

    /** 剥离内部控制标记与废弃包裹标签；普通无标记流式文本不裁切末尾空格。 */
    fun stripControlMarkers(raw: String, isStreaming: Boolean = false): String {
        if (raw.isEmpty() || !raw.contains('<')) return raw
        var changed = false
        var working = raw
        if (GOAL_DONE_REGEX.containsMatchIn(working)) {
            working = GOAL_DONE_REGEX.replace(working, "")
            changed = true
        }
        if (NOW_PLOT_TAG_REGEX.containsMatchIn(working)) {
            working = NOW_PLOT_TAG_REGEX.replace(working, "")
            changed = true
        }
        if (isStreaming) {
            val trimmedPrefix = stripTrailingGoalDonePrefix(working)
            if (trimmedPrefix !== working) {
                working = trimmedPrefix
                changed = true
            }
        }
        if (!changed) return raw
        working = EXCESS_BLANK_LINES_REGEX.replace(working, "\n\n")
        return working.trimStart('\r', '\n').trimEnd()
    }

    /** 若流式末尾正处于 `<!--GOAL_DONE-->`（含可选反引号）未闭合前缀，暂隐该残片防止 UI 闪烁。 */
    private fun stripTrailingGoalDonePrefix(text: String): String {
        val tailStart = (text.length - STREAMING_GOAL_DONE_CANONICAL.length - 4).coerceAtLeast(0)
        val tail = text.substring(tailStart)
        val commentIdx = tail.lastIndexOf("<!--")
        if (commentIdx < 0) return text
        val candidate = tail.substring(commentIdx)
        val normalized = candidate.filterNot(Char::isWhitespace).uppercase()
        if (normalized.length < STREAMING_GOAL_DONE_CANONICAL.length &&
            STREAMING_GOAL_DONE_CANONICAL.startsWith(normalized)
        ) {
            var cut = tailStart + commentIdx
            if (cut > 0 && text[cut - 1] == '`') cut -= 1
            return text.substring(0, cut).trimEnd()
        }
        return text
    }

    fun parseStructuredDisplay(
        raw: String,
        isStreaming: Boolean = false,
        stripRoomSpeakerHeader: Boolean = false,
    ): StructuredAssistantReply {
        val withoutHeader = if (stripRoomSpeakerHeader) AgentRoomSpeakerCodec.stripHeader(raw) else raw
        val cleaned = stripControlMarkers(withoutHeader, isStreaming)
        if (!cleaned.contains('<')) {
            return StructuredAssistantReply(
                bodyMarkdown = cleaned,
                copyAndSpeakText = cleaned.trim(),
            )
        }

        var working = cleaned
        var sceneTime: String? = null
        val preFolds = mutableListOf<FoldSection>()
        val postFolds = mutableListOf<FoldSection>()
        val actions = mutableListOf<ActionOption>()
        var extractedAny = false

        // 1. <scene_time>...</scene_time>
        SCENE_TIME_BLOCK_REGEX.find(working)?.let { match ->
            sceneTime = match.groupValues[1].lineSequence().map(String::trim).firstOrNull(String::isNotEmpty)
        }
        if (SCENE_TIME_BLOCK_REGEX.containsMatchIn(working)) {
            working = SCENE_TIME_BLOCK_REGEX.replace(working, "")
            extractedAny = true
        }
        if (isStreaming && SCENE_TIME_OPEN_REGEX.containsMatchIn(working)) {
            working = SCENE_TIME_OPEN_REGEX.replace(working, "")
            extractedAny = true
        }

        // 2. <draft>...</draft>
        DRAFT_BLOCK_REGEX.findAll(working).forEach { match ->
            val content = match.groupValues[1].trim()
            if (content.isNotEmpty()) preFolds += FoldSection(FoldKind.DRAFT, "推演草稿", content)
        }
        if (DRAFT_BLOCK_REGEX.containsMatchIn(working)) {
            working = DRAFT_BLOCK_REGEX.replace(working, "")
            extractedAny = true
        }
        if (isStreaming) {
            DRAFT_OPEN_REGEX.find(working)?.let { match ->
                val content = match.groupValues[1].trim()
                if (content.isNotEmpty()) preFolds += FoldSection(FoldKind.DRAFT, "推演草稿", content)
                working = working.substring(0, match.range.first)
                extractedAny = true
            }
        }

        // 3. <dice_calculation>...</dice_calculation>
        DICE_BLOCK_REGEX.findAll(working).forEach { match ->
            val content = match.groupValues[1].trim()
            if (content.isNotEmpty()) preFolds += FoldSection(FoldKind.DICE, "检定计算", content)
        }
        if (DICE_BLOCK_REGEX.containsMatchIn(working)) {
            working = DICE_BLOCK_REGEX.replace(working, "")
            extractedAny = true
        }
        if (isStreaming) {
            DICE_OPEN_REGEX.find(working)?.let { match ->
                val content = match.groupValues[1].trim()
                if (content.isNotEmpty()) preFolds += FoldSection(FoldKind.DICE, "检定计算", content)
                working = working.substring(0, match.range.first)
                extractedAny = true
            }
        }

        // 4. 独立 <summary>...</summary>（跳过位于 <details>...</details> 内的原生 HTML summary）
        val summaryExtracted = extractStandaloneSummaries(working, isStreaming)
        if (summaryExtracted.extracted) {
            working = summaryExtracted.remaining
            postFolds += summaryExtracted.sections
            extractedAny = true
        }

        // 5. <action>...</action>
        ACTION_BLOCK_REGEX.findAll(working).forEach { match ->
            actions += parseActionOptions(match.groupValues[1])
        }
        if (ACTION_BLOCK_REGEX.containsMatchIn(working)) {
            working = ACTION_BLOCK_REGEX.replace(working, "")
            extractedAny = true
        }
        if (isStreaming && ACTION_OPEN_REGEX.containsMatchIn(working)) {
            working = ACTION_OPEN_REGEX.replace(working, "")
            extractedAny = true
        }

        val finalBody = if (extractedAny) {
            EXCESS_BLANK_LINES_REGEX.replace(working, "\n\n").trim()
        } else {
            cleaned
        }
        val cappedActions = actions.distinctBy { it.prompt }.take(MAX_ACTIONS)
        val copyText = finalBody.trim().ifBlank {
            (preFolds + postFolds).joinToString("\n\n") { it.content }.trim()
        }
        return StructuredAssistantReply(
            bodyMarkdown = finalBody,
            sceneTime = sceneTime,
            preFolds = preFolds,
            postFolds = postFolds,
            actions = cappedActions,
            copyAndSpeakText = copyText,
        )
    }

    private data class SummaryExtractionResult(
        val remaining: String,
        val sections: List<FoldSection>,
        val extracted: Boolean,
    )

    private fun extractStandaloneSummaries(text: String, isStreaming: Boolean): SummaryExtractionResult {
        val sections = mutableListOf<FoldSection>()
        val removals = mutableListOf<IntRange>()
        SUMMARY_BLOCK_REGEX.findAll(text).forEach { match ->
            if (!isInsideDetails(text, match.range.first)) {
                val content = match.groupValues[1].trim()
                if (content.isNotEmpty()) sections += FoldSection(FoldKind.SUMMARY, "本轮纪要", content)
                removals += match.range
            }
        }
        var working = removeRanges(text, removals)
        var extracted = removals.isNotEmpty()
        if (isStreaming) {
            SUMMARY_OPEN_REGEX.find(working)?.let { match ->
                if (!isInsideDetails(working, match.range.first)) {
                    val content = match.groupValues[1].trim()
                    if (content.isNotEmpty()) sections += FoldSection(FoldKind.SUMMARY, "本轮纪要", content)
                    working = working.substring(0, match.range.first)
                    extracted = true
                }
            }
        }
        return SummaryExtractionResult(working, sections, extracted)
    }

    private fun isInsideDetails(text: String, position: Int): Boolean {
        val prefix = text.substring(0, position)
        val opens = DETAILS_OPEN_REGEX.findAll(prefix).count()
        val closes = DETAILS_CLOSE_REGEX.findAll(prefix).count()
        return opens > closes
    }

    private fun removeRanges(text: String, ranges: List<IntRange>): String {
        if (ranges.isEmpty()) return text
        val sb = StringBuilder(text.length)
        var cursor = 0
        for (range in ranges.sortedBy { it.first }) {
            if (range.first > cursor) sb.append(text, cursor, range.first)
            cursor = (range.last + 1).coerceAtLeast(cursor)
        }
        if (cursor < text.length) sb.append(text, cursor, text.length)
        return sb.toString()
    }

    private fun parseActionOptions(block: String): List<ActionOption> =
        block.lineSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .mapNotNull { line ->
                ACTION_OPT_EMOJI_REGEX.matchEntire(line)?.let { m ->
                    val label = m.groupValues[3].trim()
                    return@mapNotNull if (label.isNotEmpty()) {
                        ActionOption(badge = m.groupValues[2].trim(), label = label, prompt = label)
                    } else null
                }
                ACTION_OPT_PLAIN_REGEX.matchEntire(line)?.let { m ->
                    val label = m.groupValues[2].trim()
                    return@mapNotNull if (label.isNotEmpty()) {
                        ActionOption(badge = m.groupValues[1], label = label, prompt = label)
                    } else null
                }
                ACTION_NUMBERED_REGEX.matchEntire(line)?.let { m ->
                    val label = m.groupValues[2].trim()
                    return@mapNotNull if (label.isNotEmpty()) {
                        ActionOption(badge = m.groupValues[1], label = label, prompt = label)
                    } else null
                }
                val clean = line.removePrefix("- ").removePrefix("* ").removePrefix("• ").trim()
                if (clean.isNotEmpty()) ActionOption(badge = "▸", label = clean, prompt = clean) else null
            }
            .toList()
}
