package io.gatta.core.ui.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `==高亮==` 与 `**粗体**` 染色的解析护栏。
 *
 * `==` 不是 Markdown 记号：intellij-markdown 不会给它单独的 token，
 * 整段 `==文字==` 会躺进普通 TEXT 叶子。所以配对只能在文本层做，
 * 这里测的就是那一层的边界。
 */
class MarkdownHighlightInlineTest {
    private val strongColor = Color(0xFF6A4BC4)
    private val highlightColor = Color(0xFFE8A33D)

    private fun style() = MarkdownInlineStyle(
        linkColor = Color(0xFF3482FF),
        codeBackground = Color(0x1F808080),
        strongColor = strongColor,
        highlightColor = highlightColor,
    )

    private fun paragraphOf(source: String): MarkdownParagraph =
        StreamingGfmParserSession()
            .parse(source, isComplete = true, style = style())
            .document.blocks.filterIsInstance<MarkdownParagraph>().single()

    private fun AnnotatedString.hasSpanCovering(
        substring: String,
        predicate: (SpanStyle) -> Boolean,
    ): Boolean {
        val start = text.indexOf(substring)
        if (start < 0) return false
        val end = start + substring.length
        return spanStyles.any { range ->
            range.start <= start && range.end >= end && predicate(range.item)
        }
    }

    /** 基本情形：成对的高亮被染色，等号消失。 */
    @Test
    fun pairedHighlightIsColouredAndMarkersRemoved() {
        val paragraph = paragraphOf("这是 ==重点== 内容")
        assertEquals("这是 重点 内容", paragraph.text.text)
        assertFalse(paragraph.text.text.contains("=="))
        assertTrue(
            paragraph.text.hasSpanCovering("重点") { it.color == highlightColor },
        )
        assertFalse(
            "高亮不该波及前后文字",
            paragraph.text.hasSpanCovering("内容") { it.color == highlightColor },
        )
    }

    /** 落单的 `==` 不许染色，也不许吃掉字符。 */
    @Test
    fun unbalancedHighlightFallsBackToLiteral() {
        val paragraph = paragraphOf("价格 a == b")
        assertEquals("价格 a == b", paragraph.text.text)
        assertTrue(
            "落单等号不应产生高亮 span",
            paragraph.text.spanStyles.none { it.item.color == highlightColor },
        )
    }

    /** 多个高亮各自独立配对。 */
    @Test
    fun multipleHighlightsPairIndependently() {
        val text = paragraphOf("==甲== 与 ==乙==").text
        assertFalse(text.text.contains("=="))
        assertTrue(text.hasSpanCovering("甲") { it.color == highlightColor })
        assertTrue(text.hasSpanCovering("乙") { it.color == highlightColor })
        assertFalse(
            "中间的文字不该被染色",
            text.hasSpanCovering("与") { it.color == highlightColor },
        )
    }

    /** 粗体染成强调色，字重保持 SemiBold。 */
    @Test
    fun strongTextUsesAccentColour() {
        val text = paragraphOf("**重点词**收尾").text
        assertTrue(text.hasSpanCovering("重点词") { it.color == strongColor })
        assertTrue(
            text.hasSpanCovering("重点词") { it.fontWeight == FontWeight.SemiBold },
        )
    }

    /** 宽松配对的落单 `**`（模型常见写法）也要染色。 */
    @Test
    fun looseStrongDelimitersAlsoColoured() {
        val text = paragraphOf("**加粗。**接下文").text
        assertFalse(text.text.contains('*'))
        assertTrue(
            "宽松配对的粗体也要带强调色",
            text.hasSpanCovering("加粗。") { it.color == strongColor },
        )
    }

    /** 行内代码里的 `==` 不能被当成高亮。 */
    @Test
    fun highlightInsideCodeSpanIsUntouched() {
        val text = paragraphOf("`a == b`").text
        assertTrue("代码内容应保留", text.text.contains("a == b"))
        assertFalse(
            "代码内不应出现高亮色",
            text.spanStyles.any { it.item.color == highlightColor },
        )
    }
}
