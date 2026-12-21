package io.gatta.core.agent.refactor

import java.io.File

/**
 * 确定性构建与单测门控（铁门 1：Verify-before-Advance）。
 *
 * 每个重构波次结束后强制执行真实编译/单测命令，并把冗长的构建日志降噪成精准的
 * `文件:行号:报错原因` 诊断列表，防止模型在 50KB 构建噪音里迷失，也禁止带着红灯进入下一波次。
 */
internal class RefactorVerifyGate(
    private val runner: RefactorCommandRunner = ProcessRefactorCommandRunner,
    private val defaultTimeoutMs: Long = 300_000L,
) {
    internal data class DiagnosticLine(
        val location: String,
        val message: String,
    ) {
        fun format(): String = if (location.isNotBlank()) "$location: $message" else message
    }

    internal data class VerifyResult(
        val passed: Boolean,
        val exitCode: Int,
        val timedOut: Boolean,
        val diagnostics: List<DiagnosticLine>,
        val compactReport: String,
    )

    fun verify(workingDir: File, command: List<String>, timeoutMs: Long = defaultTimeoutMs): VerifyResult {
        if (command.isEmpty()) {
            return VerifyResult(
                passed = true,
                exitCode = 0,
                timedOut = false,
                diagnostics = emptyList(),
                compactReport = "未配置校验命令，默认放行。",
            )
        }
        val result = runner.run(workingDir, command, timeoutMs)
        if (result.ok) {
            return VerifyResult(
                passed = true,
                exitCode = 0,
                timedOut = false,
                diagnostics = emptyList(),
                compactReport = "验证通过：${command.joinToString(" ")}",
            )
        }
        val diagnostics = extractDiagnostics(result.combinedOutput)
        val report = buildString {
            append("验证失败（exit=${result.exitCode}")
            if (result.timedOut) append(", timed_out=true")
            appendLine("）：${command.joinToString(" ")}")
            if (diagnostics.isNotEmpty()) {
                diagnostics.forEach { append("- ").append(it.format()).append('\n') }
            } else {
                val tail = result.combinedOutput.lineSequence()
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                    .toList()
                    .takeLast(12)
                tail.forEach { append("- ").append(it).append('\n') }
            }
        }.trimEnd()
        return VerifyResult(
            passed = false,
            exitCode = result.exitCode,
            timedOut = result.timedOut,
            diagnostics = diagnostics,
            compactReport = report,
        )
    }

    companion object {
        private const val MAX_DIAGNOSTICS = 25

        // Kotlin Gradle: e: file:///path/Foo.kt:42:13 Unresolved reference: bar
        private val KOTLIN_ERROR_REGEX = Regex(
            """^e:\s+(?:file://)?(.+?\.(?:kt|kts|java)):(\d+)(?::(\d+))?\s+(.+)$""",
        )

        // javac / gcc / clang / go: path/Foo.java:42: error: ...
        private val COMPILER_ERROR_REGEX = Regex(
            """^(.+?\.(?:java|kt|go|rs|c|cpp|h|hpp|py)):(\d+)(?::(\d+))?:\s*(?:error|FAILED|fatal error)\b[:\s]*(.+)$""",
            RegexOption.IGNORE_CASE,
        )

        // TypeScript: src/foo.ts(12,5): error TS2345: ...
        private val TS_ERROR_REGEX = Regex(
            """^(.+?\.(?:ts|tsx|js|jsx))\((\d+),(\d+)\):\s*error\s+(TS\d+:\s*.+)$""",
        )

        // JUnit / Gradle test failure: FooTest > bar FAILED
        private val TEST_FAILURE_REGEX = Regex(
            """^([A-Za-z0-9_.$-]+\s+>\s+.+?\s+FAILED.*)$""",
        )

        fun extractDiagnostics(rawOutput: String, maxItems: Int = MAX_DIAGNOSTICS): List<DiagnosticLine> {
            val seen = LinkedHashSet<String>()
            val result = ArrayList<DiagnosticLine>()
            for (rawLine in rawOutput.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                val parsed = parseLine(line) ?: continue
                val key = parsed.format()
                if (seen.add(key)) {
                    result += parsed
                    if (result.size >= maxItems) break
                }
            }
            return result
        }

        private fun parseLine(line: String): DiagnosticLine? {
            KOTLIN_ERROR_REGEX.matchEntire(line)?.let { m ->
                val file = m.groupValues[1]
                val ln = m.groupValues[2]
                val col = m.groupValues[3]
                val loc = if (col.isNotEmpty()) "$file:$ln:$col" else "$file:$ln"
                return DiagnosticLine(loc, m.groupValues[4].trim())
            }
            TS_ERROR_REGEX.matchEntire(line)?.let { m ->
                return DiagnosticLine("${m.groupValues[1]}:${m.groupValues[2]}:${m.groupValues[3]}", m.groupValues[4].trim())
            }
            COMPILER_ERROR_REGEX.matchEntire(line)?.let { m ->
                val file = m.groupValues[1]
                val ln = m.groupValues[2]
                val col = m.groupValues[3]
                val loc = if (col.isNotEmpty()) "$file:$ln:$col" else "$file:$ln"
                return DiagnosticLine(loc, m.groupValues[4].trim())
            }
            TEST_FAILURE_REGEX.matchEntire(line)?.let { m ->
                return DiagnosticLine("test", m.groupValues[1].trim())
            }
            if (line.startsWith("AssertionError:") || line.startsWith("org.junit.") || line.startsWith("FAILURE:")) {
                return DiagnosticLine("", line.take(240))
            }
            return null
        }
    }
}
