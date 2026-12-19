package io.gatta.core.agent.voice

import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.parser.MarkdownParser

internal object SpeechText {
    private val GFM_FLAVOUR = GFMFlavourDescriptor()
    private val SPACES_REGEX = Regex("[ \\t]+")
    private val REPEATED_PUNCT_REGEX = Regex("([。！？.!?])\\1+")
    private val NEWLINE_SPACES_REGEX = Regex("\\s*\\n\\s*")
    private val MULTI_NEWLINE_REGEX = Regex("\\n{2,}")

    fun readable(markdown: String): String {
        val root = MarkdownParser(GFM_FLAVOUR)
            .buildMarkdownTreeFromString(markdown)
        val raw = buildString {
            fun appendNode(node: ASTNode) {
                when (node.type) {
                    // 代码块整体丢弃；但必须留一个停顿，
                    // 否则块前后两段正文会直接粘成一句，朗读时断句错乱。
                    MarkdownElementTypes.CODE_FENCE,
                    MarkdownElementTypes.CODE_BLOCK -> append("。")
                    MarkdownElementTypes.IMAGE,
                    MarkdownElementTypes.LINK_DEFINITION,
                    MarkdownElementTypes.HTML_BLOCK,
                    MarkdownTokenTypes.HTML_TAG,
                    MarkdownTokenTypes.HORIZONTAL_RULE,
                    MarkdownTokenTypes.ATX_HEADER,
                    MarkdownTokenTypes.SETEXT_1,
                    MarkdownTokenTypes.SETEXT_2,
                    MarkdownTokenTypes.LIST_BULLET,
                    MarkdownTokenTypes.LIST_NUMBER,
                    MarkdownTokenTypes.BLOCK_QUOTE,
                    MarkdownTokenTypes.BACKTICK,
                    MarkdownTokenTypes.EMPH,
                    GFMTokenTypes.TILDE,
                    GFMTokenTypes.TABLE_SEPARATOR,
                    GFMTokenTypes.CHECK_BOX -> Unit
                    MarkdownElementTypes.INLINE_LINK,
                    MarkdownElementTypes.FULL_REFERENCE_LINK,
                    MarkdownElementTypes.SHORT_REFERENCE_LINK -> {
                        val label = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT }
                            ?: node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_LABEL }
                        label?.children?.filterNot { it.type == MarkdownTokenTypes.LBRACKET ||
                            it.type == MarkdownTokenTypes.RBRACKET }?.forEach(::appendNode)
                    }
                    else -> if (node.children.isEmpty()) append(markdown, node.startOffset, node.endOffset)
                        else node.children.forEach(::appendNode)
                }
                if (node.type == GFMTokenTypes.CELL) append(' ')
            }
            appendNode(root)
        }
        return stripStageDirections(raw)
            .replace(SPACES_REGEX, " ")
            .replace(REPEATED_PUNCT_REGEX, "$1")
            .replace(NEWLINE_SPACES_REGEX, "\n")
            .replace(MULTI_NEWLINE_REGEX, "\n")
            .trim()
            .trimStart('。', '，', ',', '.', '、')
    }

    /**
     * 去掉括号里的动作神态描写，例如「（我把书合上，抬眼看你）」。
     *
     * 朗读时这些不该出声：它们是舞台指示，不是对白。
     * 全角（）与半角 () 都处理，按括号深度配对。
     * 未闭合的左括号保留原样——宁可多读一句，也不要吞掉后文。
     */
    internal fun stripStageDirections(text: String): String {
        if (text.indexOf('（') < 0 && text.indexOf('(') < 0) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '（' || c == '(') {
                var depth = 0
                var j = i
                var found = -1
                while (j < text.length) {
                    when (text[j]) {
                        '（', '(' -> depth++
                        '）', ')' -> {
                            depth--
                            if (depth == 0) { found = j; break }
                        }
                    }
                    j++
                }
                if (found > 0 && depth == 0 && found - i <= MAX_STAGE_DIRECTION) {
                    // 括号整段丢弃，补一个逗号保持句中停顿
                    if (out.isNotEmpty() && out.last() !in "，。！？；,.;!? ") out.append('，')
                    i = found + 1
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    fun chunks(text: String, limit: Int = 500): List<String> {
        require(limit >= 2)
        val result = mutableListOf<String>()
        var remaining = text.trim()
        while (remaining.isNotEmpty()) {
            var end = minOf(limit, remaining.length)
            if (end < remaining.length) {
                val boundary = remaining.take(end).indexOfLast { it in "。！？.!?；;\n" }
                if (boundary >= end / 2) end = boundary + 1
                if (remaining[end - 1].isHighSurrogate()) end--
            }
            val piece = remaining.substring(0, end).trim()
            if (piece.isNotBlank()) result += piece
            remaining = remaining.substring(end).trimStart()
        }
        return result
    }

    /** 超过这个长度的括号内容视为正文引用，不做剔除。 */
    private const val MAX_STAGE_DIRECTION = 120
}
