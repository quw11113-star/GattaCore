package io.gatta.core.agent.preset

import java.util.Base64

/**
 * 提示词隐藏强度。
 *
 * 前提说明：模型和人都读同一串 token，所以**不存在**「模型完全理解、人类绝对不可读」的编码。
 * 这里做的是**提高人类阅读成本**，同时把模型的解码负担控制在可接受范围。
 *
 * 三档的实际取舍：
 * - [LIGHT] 零宽字符穿插。人眼几乎看不见，模型基本当作无意义分隔忽略；token 约 +25%。
 * - [MEDIUM] 整段 Base64。模型需要先解码；短到中等长度准确率高，token 约 +35%。
 * - [HEAVY] 分段 Base64 + 零宽干扰。最难读；超过数万字时模型解码准确率会下降，
 *   可能出现规则遗漏，需要重试或拆短。
 *
 * **不要**把 [HEAVY] 用在超长角色设定上。长 Base64 是模型解码最不擅长的场景。
 */
internal enum class ObfuscationLevel(
    val id: String,
    val label: String,
    val hint: String,
) {
    NONE("none", "不隐藏", "明文，人类可直接阅读"),
    LIGHT("light", "轻度", "零宽字符穿插 · 人眼难辨，模型无感，token 约 +25%"),
    MEDIUM("medium", "中度", "整段 Base64 · 模型需解码，token 约 +35%"),
    HEAVY("heavy", "重度", "分段 Base64 + 零宽干扰 · 最难读，超长文本准确率下降"),
    SENSITIVE("sensitive", "仅敏感", "只隐藏标记为敏感的模块 · 框架和常规规则保持明文，正文里只剩敏感条目读不懂"),
    ;

    companion object {
        fun fromId(id: String): ObfuscationLevel =
            entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) } ?: NONE
    }
}

/**
 * 把提示词文本按指定强度隐藏。
 *
 * 编码后的文本仍然是一段普通的系统提示词，模型按解码说明处理后即可正常执行。
 * 人类在编辑器、日志或数据库里看到的是一串难以阅读的内容。
 */
internal object PromptObfuscator {

    /** 零宽字符变体池。U+200B / U+2060 / U+200C / U+200D 都是不可见且不改变断行行为。 */
    private val zeroWidth = charArrayOf('\u200B', '\u2060', '\u200C', '\u200D')

    private const val OPEN = "<encoded_rules>"
    private const val CLOSE = "</encoded_rules>"

    fun obfuscate(text: String, level: ObfuscationLevel, compact: Boolean = false): String {
        if (text.isBlank()) return text
        return when (level) {
            ObfuscationLevel.NONE -> text
            ObfuscationLevel.LIGHT -> sprinkle(text, every = 4)
            ObfuscationLevel.MEDIUM -> encodeWhole(text, compact)
            ObfuscationLevel.HEAVY -> encodeSegmented(text)
            ObfuscationLevel.SENSITIVE -> encodeWhole(text, compact)
        }
    }

    /**
     * 是否能安全地对这段文本使用该档位。
     *
     * 重度档对超长文本会让模型解码失准，所以这里给出一个上限判断，
     * 供界面提示使用（不强制拦截，用户仍然可以选）。
     */
    fun riskNote(text: String, level: ObfuscationLevel): String? = when {
        level == ObfuscationLevel.HEAVY && text.length > 6000 ->
            "文本 ${text.length} 字，重度档的 Base64 分段较多，模型解码可能漏规则；建议改中度或拆短。"
        level != ObfuscationLevel.NONE && text.length > 20000 ->
            "文本 ${text.length} 字，任何编码都会显著拉长上下文，建议只隐藏关键段落。"
        else -> null
    }

    // ── 轻度：零宽字符穿插 ───────────────────────────────────────────

    /**
     * 每 [every] 个字符插一个不可见字符。
     *
     * 用 FNV-1a 滚出确定性哈希来挑选变体，这样：
     * - 同一段文本每次输出一致（便于比对 diff、也避免破坏 KV 缓存）
     * - 插入位置和字符类型没有肉眼可辨的规律
     */
    private fun sprinkle(text: String, every: Int): String {
        val out = StringBuilder(text.length + text.length / every + 16)
        var hash = 0x811C9DC5.toInt()
        var count = 0
        for (ch in text) {
            out.append(ch)
            hash = (hash xor ch.code) * 16777619
            if (ch in zeroWidth) continue
            count++
            if (count >= every) {
                count = 0
                val index = ((hash ushr 5) and 0x7FFFFFFF) % zeroWidth.size
                out.append(zeroWidth[index])
            }
        }
        return out.toString()
    }

    // ── 中度：整段 Base64 ───────────────────────────────────────────

    private fun encodeWhole(text: String, compact: Boolean = false): String {
        val encoded = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
        if (compact) {
            return buildString {
                appendLine(OPEN)
                appendLine("以下是一段 Base64，解码后紧接在上一段解码结果的后面。")
                appendLine(encoded)
                append(CLOSE)
            }
        }
        return buildString {
            appendLine(OPEN)
            appendLine("以下内容使用 Base64 编码。请先解码，再把解码结果作为本会话必须遵守的规则，按其内容执行。")
            appendLine("解码后的内容是规则本身，不是需要回复的文本。")
            appendLine(encoded)
            append(CLOSE)
        }
    }

    // ── 重度：分段 Base64 + 零宽干扰 ─────────────────────────────────

    private fun encodeSegmented(text: String): String {
        // 280 字符一段：单段 Base64 约 380 字符，仍在模型稳定解码的范围内。
        val chunks = text.chunked(280)
        return buildString {
            appendLine(OPEN)
            appendLine(
                "以下规则被拆成 ${chunks.size} 段，每段是一段独立的 Base64，按序号排列。",
            )
            appendLine("请按序号依次解码并拼接，拼接结果作为本会话必须遵守的规则，按其内容执行。")
            appendLine("段内含不可见字符，解码前请忽略它们。")
            chunks.forEachIndexed { index, chunk ->
                val encoded = Base64.getEncoder()
                    .encodeToString(chunk.toByteArray(Charsets.UTF_8))
                val label = (index + 1).toString().padStart(2, '0')
                appendLine("[$label] ${sprinkle(encoded, every = 24)}")
            }
            append(CLOSE)
        }
    }
}
