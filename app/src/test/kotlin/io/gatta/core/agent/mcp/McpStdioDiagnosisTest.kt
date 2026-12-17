package io.gatta.core.agent.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 诊断函数的纯逻辑测试。
 *
 * 注意：这里刻意不用 `assertTrue(hint != null)` + 后续 `hint.contains(...)` 的写法——
 * Kotlin 对 JUnit 的断言函数不做智能类型转换，那种写法只能靠 `!!` 硬压，
 * 且压完之后变量静态类型仍是可空类型。统一用 [hintOf] 显式取非空值。
 */
class McpStdioDiagnosisTest {
    private fun hintOf(exitCode: Int?, stderr: String): String =
        diagnoseStdioExit(exitCode, stderr)
            ?: throw AssertionError("期望给出诊断提示，实际返回 null（exit=$exitCode, stderr=[$stderr]）")

    @Test
    fun permissionDeniedExplainsAndroidExecutionLimit() {
        val hint = hintOf(
            exitCode = 127,
            stderr = "sh: /system/bin/sed: Permission denied",
        )
        // stderr 已经点明 Permission denied 时，提示必须落到「执行上下文」而不是「命令名写错」
        assertTrue(hint.contains("root"))
        assertTrue(hint.contains("Permission denied") || hint.contains("拒绝执行"))
    }

    @Test
    fun missingScriptPointsAtPath() {
        val hint = hintOf(
            exitCode = 127,
            stderr = "sh: /nope.sh: No such file or directory",
        )
        assertTrue(hint.contains("不存在"))
    }

    @Test
    fun exit126ExplainsNotExecutable() {
        val hint = hintOf(exitCode = 126, stderr = "")
        assertTrue(hint.contains("126"))
    }

    @Test
    fun exit127WithoutStderrExplainsMissingCommand() {
        val hint = hintOf(exitCode = 127, stderr = "")
        assertTrue(hint.contains("127"))
    }

    @Test
    fun unknownFailureStaysSilent() {
        // 判不出来就不要给建议：错误信息里出现误导性的猜测比没有建议更糟
        assertNull(diagnoseStdioExit(exitCode = 0, stderr = ""))
        assertNull(diagnoseStdioExit(exitCode = 1, stderr = "boom"))
        assertNull(diagnoseStdioExit(exitCode = null, stderr = ""))
    }

    @Test
    fun permissionDeniedWinsOverExitCode() {
        // stderr 已说清原因时，不应退回到按退出码猜（126 会被误读成「缺执行权限」）
        val hint = hintOf(
            exitCode = 126,
            stderr = "java.lang.SecurityException: Permission denied",
        )
        assertTrue(hint.contains("root"))
    }

    @Test
    fun shellExitConventionsMatchDiagnosisBranches() {
        // 诊断逻辑依赖这两个约定值，钉住它们，避免以后改常量改坏分支
        assertEquals(126, McpStdioLimits.SHELL_EXIT_NOT_EXECUTABLE)
        assertEquals(127, McpStdioLimits.SHELL_EXIT_NOT_FOUND)
    }
}
