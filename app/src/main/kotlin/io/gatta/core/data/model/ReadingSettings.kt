package io.gatta.core.data.model

import kotlinx.serialization.Serializable

/**
 * 阅读体验设置。
 *
 * 独立于 [AppearanceSettings]：外观管"看起来什么样"，这里管"读起来累不累"。
 * 两者拆分，是因为它们的约束完全不同——外观可以任意搭配，阅读有硬下限。
 *
 * 所有下限常量在 [normalized] 中强制执行，界面层的滑块也使用同一组常量，
 * 保证"能拖到的值"与"被接受的值"始终一致，不出现拖完被悄悄改掉的情况。
 */
@Serializable
data class ReadingSettings(
    /** 正文字号，单位 sp。 */
    val bodyFontSize: Float = DEFAULT_BODY_FONT_SIZE,
    /** 正文行高倍数。 */
    val bodyLineHeight: Float = DEFAULT_BODY_LINE_HEIGHT,
    /** 正文字距，单位 em。 */
    val bodyLetterSpacing: Float = DEFAULT_BODY_LETTER_SPACING,
    /** 段落间距，单位 dp。 */
    val paragraphSpacing: Float = DEFAULT_PARAGRAPH_SPACING,
    /** 正文最大宽度，单位 dp。0 表示不限宽。 */
    val messageMaxWidth: Int = DEFAULT_MESSAGE_MAX_WIDTH,
    /** 代码块与等宽内容使用等宽字体。 */
    val codeMonospace: Boolean = true,
    /** 对比度强化：把正文与次要文字推到更高对比。 */
    val contrastBoost: Boolean = false,
    /** 当前选中的预设标识，用户手动改动任意参数后转为 CUSTOM。 */
    val preset: ReadingPreset = ReadingPreset.DEFAULT,
) {
    /**
     * 钳制到合法范围。
     *
     * 这里是唯一的真相源：界面滑块、持久化读取、运行时使用都走它，
     * 避免同一组边界在三个地方各写一遍然后慢慢漂移。
     */
    fun normalized(): ReadingSettings = copy(
        bodyFontSize = bodyFontSize.coerceIn(MIN_BODY_FONT_SIZE, MAX_BODY_FONT_SIZE),
        bodyLineHeight = bodyLineHeight.coerceIn(MIN_BODY_LINE_HEIGHT, MAX_BODY_LINE_HEIGHT),
        bodyLetterSpacing = bodyLetterSpacing.coerceIn(MIN_BODY_LETTER_SPACING, MAX_BODY_LETTER_SPACING),
        paragraphSpacing = paragraphSpacing.coerceIn(MIN_PARAGRAPH_SPACING, MAX_PARAGRAPH_SPACING),
        messageMaxWidth = messageMaxWidth.coerceIn(0, MAX_MESSAGE_MAX_WIDTH),
    )
}

/**
 * 阅读预设。
 *
 * 预设只是把一组参数打包，不引入新语义：应用预设等于把参数写死成对应值，
 * 用户之后仍可逐项修改，修改后自动转为 [CUSTOM]。
 */
@Serializable
enum class ReadingPreset(val persistedValue: String) {
    /** 默认：16sp / 1.6 行高，适合大多数人。 */
    DEFAULT("default"),

    /** 大字舒适：18sp / 1.75 行高，适合长文与夜间。 */
    COMFORTABLE("comfortable"),

    /** 紧凑：14sp / 1.45 行高，信息密度优先。 */
    COMPACT("compact"),

    /** 终端：14sp / 1.35 行高 + 等宽，偏技术使用。 */
    TERMINAL("terminal"),

    /** 用户逐项改动后的状态。 */
    CUSTOM("custom");

    companion object {
        fun fromPersisted(value: String?): ReadingPreset =
            entries.firstOrNull { it.persistedValue == value } ?: DEFAULT
    }
}

// ---- 取值范围 ----
// 下限来自可读性要求，不是审美偏好，不可调低。

const val MIN_BODY_FONT_SIZE = 13f
const val MAX_BODY_FONT_SIZE = 22f
const val DEFAULT_BODY_FONT_SIZE = 16f

const val MIN_BODY_LINE_HEIGHT = 1.3f
const val MAX_BODY_LINE_HEIGHT = 2.2f
const val DEFAULT_BODY_LINE_HEIGHT = 1.6f

const val MIN_BODY_LETTER_SPACING = -0.02f
const val MAX_BODY_LETTER_SPACING = 0.08f
const val DEFAULT_BODY_LETTER_SPACING = 0f

const val MIN_PARAGRAPH_SPACING = 4f
const val MAX_PARAGRAPH_SPACING = 28f
const val DEFAULT_PARAGRAPH_SPACING = 12f

/** 0 表示不限宽。上限按"一行不超过约 62 个中文字符"估算。 */
const val MAX_MESSAGE_MAX_WIDTH = 900
const val DEFAULT_MESSAGE_MAX_WIDTH = 720

/**
 * 把预设展开成具体参数。
 *
 * 预设值本身也必须落在合法区间内，否则 [ReadingSettings.normalized] 会改掉它，
 * 导致"选了预设却得到另一组值"的观感问题。
 */
fun ReadingPreset.toSettings(): ReadingSettings = when (this) {
    ReadingPreset.DEFAULT -> ReadingSettings(
        bodyFontSize = 16f,
        bodyLineHeight = 1.6f,
        messageMaxWidth = 720,
        preset = this,
    )

    ReadingPreset.COMFORTABLE -> ReadingSettings(
        bodyFontSize = 18f,
        bodyLineHeight = 1.75f,
        paragraphSpacing = 14f,
        messageMaxWidth = 720,
        preset = this,
    )

    ReadingPreset.COMPACT -> ReadingSettings(
        bodyFontSize = 14f,
        bodyLineHeight = 1.45f,
        paragraphSpacing = 8f,
        messageMaxWidth = 900,
        preset = this,
    )

    ReadingPreset.TERMINAL -> ReadingSettings(
        bodyFontSize = 14f,
        bodyLineHeight = 1.35f,
        paragraphSpacing = 6f,
        messageMaxWidth = 900,
        codeMonospace = true,
        preset = this,
    )

    // CUSTOM 不是一个可展开的预设：它表示用户已经逐项改过，
    // 具体值就是当前持有的那份 ReadingSettings 本身。
    ReadingPreset.CUSTOM -> ReadingSettings(preset = this)
}
