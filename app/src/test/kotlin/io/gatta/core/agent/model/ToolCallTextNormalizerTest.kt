package io.gatta.core.agent.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用例全部来自真机 gatta.db 的 conversation_messages（2026-11-12 现场），
 * 不是自造样本：模型把工具调用写进正文时出现过四种形态，这里逐一钉住。
 */
class ToolCallTextNormalizerTest {

    private val tools = setOf("terminal", "read_file", "observe_screen")

    /** 1758 / 1779 / 1786 / 1794：整轮只有骨架，参数一个没留下。 */
    @Test
    fun shellOnlyInvokeIsBroken() {
        val raw = "版本号方法已经加好，接着修改工具层。\n" +
            "<parameter name=\"tool_use\">\n\n" +
            "<\\/｜｜DSML｜｜ parameter>\n<\\/｜｜DSML｜｜ invoke>\n<\\/｜｜DSML｜｜ calls>"

        assertTrue(ToolCallTextNormalizer.isBroken(raw, tools))
        assertTrue(ToolCallTextNormalizer.isBroken(raw.replace("\n", " "), tools))
    }

    /** 1810 / 1815 / 1820 / 1825 / 1834：开标签名被当成闭合标签。 */
    @Test
    fun mismatchedClosingTagIsBroken() {
        val raw = "格式已经正常。现在装进 Linux 侧的 CLI。\n" +
            "<parameter name=\"tool_use\">\n\n<\\/parameter_name>"

        assertTrue(ToolCallTextNormalizer.isBroken(raw, tools))
        assertEquals("格式已经正常。现在装进 Linux 侧的 CLI。", ToolCallTextNormalizer.strip(raw))
    }

    /** 1837：DeepSeek 原生特殊 token 整段漏进正文，本轮 109 字全是骨架。 */
    @Test
    fun nativeSpecialTokenIsBroken() {
        val raw = "凭据已经停用，临时文件也已经清理。现在重新编译。\n" +
            "<｜｜DSML｜｜tool_use>\n\n" +
            "<\\/｜｜DSML｜｜parameter>\n<\\/｜｜DSML｜｜invoke>\n<\\/｜｜DSML｜｜function_calls>"

        assertTrue(ToolCallTextNormalizer.isBroken(raw, tools))
        assertEquals("凭据已经停用，临时文件也已经清理。现在重新编译。", ToolCallTextNormalizer.strip(raw))
    }

    /** 1804：污染型，连 shell 命令体都灌进了正文；标签必须全部剥掉。 */
    @Test
    fun pollutedBodyIsStrippedCompletely() {
        val raw = "改用最简单的方式直接传值。\n" +
            "<｜｜DSML｜｜tool_use>\n" +
            "<｜｜DSML｜｜invoke name=\"terminal\">\n" +
            "<｜｜DSML｜｜parameter name=\"command\">AT=$(strings /data/x.pb | grep -oE 'efv2a_[0-9a-f]{64}' | head -1)\n" +
            "printf '{\"a\":\"%s\"}' \"${'$'}AT\" > /tmp/ef.json\n" +
            "<\\/｜｜DSML｜｜parameter>\n<\\/｜｜DSML｜｜invoke>\n<\\/｜｜DSML｜｜function_calls>"

        assertTrue(ToolCallTextNormalizer.isBroken(raw, tools))
        val stripped = ToolCallTextNormalizer.strip(raw)
        assertTrue(stripped.startsWith("改用最简单的方式直接传值。"))
        assertFalse(stripped.contains("DSML"))
        assertFalse(stripped.contains("<invoke"))
        assertFalse(stripped.contains("</parameter"))
    }

    /** 用本轮真实工具名补上的 invoke 开标签，也要判破损。 */
    @Test
    fun invokeWithKnownToolNameIsBroken() {
        val raw = "现在执行。\n<invoke name=\"terminal\">\n<parameter name=\"command\">ls</parameter>\n</invoke>"

        assertTrue(ToolCallTextNormalizer.isBroken(raw, tools))
        assertEquals("现在执行。\nls", ToolCallTextNormalizer.strip(raw))
    }

    /** 1737：结构名被写进参数名，只有开标签、没有骨架，也不许漏判。 */
    @Test
    fun misplacedParameterNameIsBroken() {
        val raw = "两个端点已确认。现在把 `profileRefreshContext` 加进代码。\n<parameter name=\"tool_use\">"

        assertTrue(ToolCallTextNormalizer.isBroken(raw, tools))
        assertEquals("两个端点已确认。现在把 `profileRefreshContext` 加进代码。", ToolCallTextNormalizer.strip(raw))
    }

    /** 讲解某个字段名本身，不是错位，不能判破损。 */
    @Test
    fun explainingAParameterNameIsNotBroken() {
        val raw = "这段讲的是 <parameter name=\"command\"> 这个字段的用途。"

        assertFalse(ToolCallTextNormalizer.isBroken(raw, tools))
    }

    /** 正常正文里出现的比较符、尖括号、代码片段，一律不许误判。 */
    @Test
    fun ordinaryTextWithAngleBracketsIsNotBroken() {
        val raw = "在 Kotlin 里 `if (a < b && b > c) return` 这样写；DOM 用 `<div>` 表示容器。"

        assertFalse(ToolCallTextNormalizer.isBroken(raw, tools))
        assertEquals(raw, ToolCallTextNormalizer.strip(raw))
    }

    /** 未在本轮工具表里的名字，不能当成破损信号，避免误杀讲解内容。 */
    @Test
    fun unknownToolNameIsNotBroken() {
        val raw = "示例：<invoke name=\"some_unknown_tool\"><parameter name=\"x\">1</parameter></invoke>"

        assertFalse(ToolCallTextNormalizer.isBroken(raw, tools))
    }

    /** 剥离是幂等的：第二次处理不得再改动正文。 */
    @Test
    fun stripIsIdempotent() {
        val raw = "结尾。\n<｜｜DSML｜｜tool_use>\n<\\/parameter_name>"

        val once = ToolCallTextNormalizer.strip(raw)
        assertEquals(once, ToolCallTextNormalizer.strip(once))
        assertEquals("结尾。", once)
    }
}
