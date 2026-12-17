package io.gatta.core.agent.model

/**
 * 模型把工具调用写进正文时的归一化与破损判定。
 *
 * 现场证据（gatta.db 的 conversation_messages）里出现过四种形态：
 * 1. `<｜｜DSML｜｜tool_use>`：DeepSeek 系原生特殊 token 漏进正文；
 * 2. `<\\/parameter_name>`：转义残留，且开标签名被当成闭合标签；
 * 3. `</parameter_name>`：缺 invoke 骨架的残片；
 * 4. 参数体整段灌进正文（污染型）。
 *
 * 这里只做确定性的文本替换与判定：不解析工具调用，不执行任何工具，
 * 也不决定是否重试——重试由 AgentLoop 依据 [isBroken] 的结论决定。
 */
internal object ToolCallTextNormalizer {

    /** DeepSeek 系原生特殊 token 分隔符；正常回答不会出现。 */
    const val DSML_MARK = "｜｜DSML｜｜"

    /** 结构标签：只剥离标签自身，标签之间的内容原样保留。 */
    private val STRUCTURE_TAG = Regex(
        "<\\s*/?\\s*(?:invoke|parameter(?:_name)?|tool_use|function_calls|function_call|tool_calls)\\b[^>]*>",
    )

    /** 错位闭合标签：正常正文里不会出现，是格式损坏的直接证据。 */
    private val BROKEN_FRAGMENT = Regex("</?\\s*parameter_name\\b[^>]*>")

    /**
     * 结构名被写进参数的 name 属性（现场序号 1737 的 `<parameter name="tool_use">`）。
     * 这是错位而非讲解：正常正文不会把 invoke/parameter 当成参数名。
     */
    private val MISPLACED_PARAMETER_NAME =
        Regex("<\\s*parameter\\s+name=\"(?:tool_use|invoke|parameter|function_calls|function_call)\"")

    /** 归一化：去掉特殊 token 分隔符，并还原被转义的斜杠。 */
    fun normalize(raw: String): String =
        raw.replace(DSML_MARK, "").replace("<\\/", "</")

    /** 剥离全部结构标签，得到可展示、可入库的正文。 */
    fun strip(raw: String): String = STRUCTURE_TAG.replace(normalize(raw), "").trim()

    /**
     * 本轮输出是否为「工具调用落到正文」的破损形态。
     *
     * 只用强信号，避免把正常讲解里出现的标签示例误判成破损：
     * 特殊 token 分隔符、错位闭合标签、转义残留，或带本轮真实可用工具名的 invoke 开标签。
     */
    fun isBroken(raw: String, availableToolNames: Set<String>): Boolean {
        if (raw.contains(DSML_MARK)) return true
        if (BROKEN_FRAGMENT.containsMatchIn(raw)) return true
        if (MISPLACED_PARAMETER_NAME.containsMatchIn(raw)) return true
        if (raw.contains("<\\/parameter") || raw.contains("<\\/invoke")) return true
        return availableToolNames.any { name ->
            name.isNotBlank() && raw.contains("<invoke name=\"$name\"")
        }
    }
}
