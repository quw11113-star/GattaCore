package io.gatta.core.ui.markdown

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.gatta.core.ui.app.LocalReadingSettings
import io.gatta.core.ui.components.LocalInstrumentPalette
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 正文与思考共用同一套渲染器，只在字号、颜色与留白上区分层级。 */
internal enum class MarkdownTone { Answer, Thinking }

/**
 * 一次渲染所需的全部样式。按极简仪器表皮与阅读设置整体记忆，确保在
 * 曜黑 INK / 素纸 PAPER / 壁纸轻纱 VEIL 三态下始终维持高对比清晰度。
 */
@Immutable
internal class MarkdownStyle(
    val tone: MarkdownTone,
    val body: TextStyle,
    private val headings: List<TextStyle>,
    val code: TextStyle,
    val table: TextStyle,
    val textColor: Color,
    val secondaryColor: Color,
    val markerColor: Color,
    val dividerColor: Color,
    val codeBackground: Color,
    val tableHeaderBackground: Color,
    val inline: MarkdownInlineStyle,
    /** 段落间距，单位 dp，来自阅读设置。 */
    val paragraphGap: Float = PARAGRAPH_GAP_DP,
) {
    fun heading(level: Int): TextStyle = headings[(level - 1).coerceIn(0, headings.lastIndex)]

    /** 引用块内的弱化样式：文字退到次要色，结构与字号不变。 */
    fun muted(): MarkdownStyle = MarkdownStyle(
        tone = tone,
        body = body.copy(color = secondaryColor),
        headings = headings.map { it.copy(color = secondaryColor) },
        code = code,
        table = table.copy(color = secondaryColor),
        textColor = secondaryColor,
        secondaryColor = secondaryColor,
        markerColor = markerColor,
        dividerColor = dividerColor,
        codeBackground = codeBackground,
        tableHeaderBackground = tableHeaderBackground,
        inline = inline.copy(strongColor = secondaryColor, highlightColor = inline.highlightColor),
        paragraphGap = paragraphGap,
    )
}

@Composable
internal fun rememberMarkdownStyle(tone: MarkdownTone): MarkdownStyle {
    val palette = LocalInstrumentPalette.current
    val textStyles = MiuixTheme.textStyles
    val reading = LocalReadingSettings.current
    return remember(tone, palette, textStyles, reading) {
        val answer = tone == MarkdownTone.Answer
        val textColor = if (answer) palette.textPrimary else palette.textSecondary
        val bodyFontSize = if (answer) reading.bodyFontSize else reading.bodyFontSize * THINKING_FONT_SCALE
        val bodyLineHeight = bodyFontSize * reading.bodyLineHeight
        val body = (if (answer) textStyles.body1 else textStyles.body2).copy(
            fontSize = bodyFontSize.sp,
            lineHeight = bodyLineHeight.sp,
            letterSpacing = reading.bodyLetterSpacing.em,
            color = textColor,
        )
        val headings = if (answer) {
            listOf(
                body.copy(fontSize = (bodyFontSize * 1.24f).sp, lineHeight = (bodyLineHeight * 1.24f).sp, fontWeight = FontWeight.Bold),
                body.copy(fontSize = (bodyFontSize * 1.12f).sp, lineHeight = (bodyLineHeight * 1.12f).sp, fontWeight = FontWeight.Bold),
                body.copy(fontSize = (bodyFontSize * 1.06f).sp, lineHeight = (bodyLineHeight * 1.06f).sp, fontWeight = FontWeight.SemiBold),
                body.copy(fontWeight = FontWeight.SemiBold),
            )
        } else {
            listOf(body.copy(fontSize = (bodyFontSize * 1.05f).sp, fontWeight = FontWeight.SemiBold))
        }
        val secondary = if (reading.contrastBoost) {
            palette.textPrimary.copy(alpha = SECONDARY_CONTRAST_ALPHA)
        } else {
            palette.textSecondary
        }
        MarkdownStyle(
            tone = tone,
            body = body,
            headings = headings,
            code = TextStyle(
                fontFamily = if (reading.codeMonospace) FontFamily.Monospace else FontFamily.Default,
                fontSize = (bodyFontSize * CODE_FONT_SCALE).sp,
                lineHeight = (bodyLineHeight * CODE_FONT_SCALE).sp,
                color = palette.textPrimary,
            ),
            table = body.copy(
                fontSize = (bodyFontSize * TABLE_FONT_SCALE).sp,
                lineHeight = (bodyLineHeight * TABLE_FONT_SCALE).sp,
            ),
            textColor = textColor,
            secondaryColor = secondary,
            markerColor = if (answer) palette.accent.copy(alpha = 0.85f) else palette.textMuted,
            dividerColor = palette.lineStrong,
            codeBackground = palette.code,
            tableHeaderBackground = palette.surface,
            inline = MarkdownInlineStyle(
                linkColor = palette.accent,
                codeBackground = palette.code,
                strongColor = if (answer) palette.textPrimary else palette.textSecondary,
                highlightColor = if (answer) palette.accent else textColor,
            ),
            paragraphGap = reading.paragraphSpacing,
        )
    }
}

internal fun markdownBlockGap(
    previous: MarkdownBlock?,
    current: MarkdownBlock,
    style: MarkdownStyle,
): TextUnit = markdownBlockGap(previous, current, style.tone, style.paragraphGap)

/** Pure layout policy overload, also used by unit tests without Compose theme state. */
internal fun markdownBlockGap(
    previous: MarkdownBlock?,
    current: MarkdownBlock,
    tone: MarkdownTone,
    paragraphGap: Float = PARAGRAPH_GAP_DP,
): TextUnit {
    if (previous == null) return 0.sp
    val scale = if (tone == MarkdownTone.Answer) 1f else THINKING_GAP_SCALE
    val gap = when {
        current is MarkdownHeading && previous is MarkdownHeading -> 8f
        current is MarkdownHeading -> if (current.level <= 2) 22f else 18f
        previous is MarkdownHeading -> 8f
        previous is MarkdownParagraph && current is MarkdownParagraph -> paragraphGap
        else -> 14f
    }
    return (gap * scale).sp
}

internal const val PARAGRAPH_GAP_DP = 12f

internal fun markdownCompactGap(previous: MarkdownBlock?, tone: MarkdownTone): TextUnit =
    if (previous == null) 0.sp else if (tone == MarkdownTone.Answer) 4.sp else 3.sp

internal const val THINKING_GAP_SCALE = 0.75f
internal const val THINKING_FONT_SCALE = 0.875f
private const val CODE_FONT_SCALE = 0.8125f
private const val TABLE_FONT_SCALE = 0.875f
private const val SECONDARY_CONTRAST_ALPHA = 0.78f
