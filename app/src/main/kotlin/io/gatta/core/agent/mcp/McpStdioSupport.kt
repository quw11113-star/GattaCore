package io.gatta.core.agent.mcp

import java.io.IOException

/**
 * stdio 传输的常量与异常。
 * 单独一个文件，是为了让实现文件保持在可 review 的体量内。
 */
internal object McpStdioLimits {
    const val CLIENT_VERSION = "1"
    const val DEFAULT_PROTOCOL_VERSION = "2025-06-18"
    /** App 进程 PATH 为空时的兜底；注意它挡不住 SELinux 拒绝执行，那只与其执行上下文有关。 */
    const val DEFAULT_PATH = "/system/bin:/system_ext/bin:/vendor/bin:/odm/bin"
    const val STARTUP_TIMEOUT_MS = 20_000L
    const val REQUEST_TIMEOUT_MS = 30_000L
    const val CALL_TIMEOUT_MS = 120_000L
    const val CLOSE_WAIT_MS = 1_500L
    const val MAX_LINE_CHARS = 1_048_576
    const val MAX_STDERR_CHARS = 4_096
    const val MAX_LIST_PAGES = 8
    const val MAX_DISCOVERED_TOOLS = 128
    const val MAX_RESTARTS = 3
    /** 读到 EOF 后等进程真正回收的时间；exitValue() 在进程未回收时会抛非法线程状态。 */
    const val EXIT_GRACE_MS = 500L
    /** 读到 EOF 后等 stderr 线程把剩余输出读完的时间。 */
    const val STDERR_DRAIN_MS = 300L
    /** shell 约定：126 表示找到了但不可执行，127 表示命令不存在。 */
    const val SHELL_EXIT_NOT_EXECUTABLE = 126
    const val SHELL_EXIT_NOT_FOUND = 127
}

internal open class McpStdioException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

internal class McpStdioClosedException : McpStdioException("MCP stdio 客户端已关闭")

internal class McpStdioRestartLimitException(restarts: Int) : McpStdioException(
    "MCP stdio 服务器已连续异常退出，重启次数超过上限（$restarts），请检查启动命令"
)

internal class McpStdioRootUnavailableException : McpStdioException(
    "该 MCP 服务器配置为以 root 运行，但当前没有可用的 root 通道"
)

internal class McpStdioStartException(message: String) : McpStdioException(message)

internal class McpStdioProtocolException(message: String) : McpStdioException(message)

internal class McpStdioTimeoutException(
    method: String,
    timeoutMs: Long,
) : McpStdioException("MCP stdio 请求超时：$method（${timeoutMs}ms）")

internal class McpStdioRpcException(
    val code: Int,
    safeMessage: String,
) : McpStdioException("MCP 协议错误：code=$code ${safeMessage.take(200)}")

internal class McpStdioChannelException(message: String) : McpStdioException(message)

/**
 * 把「退出码 + stderr 尾巴」翻译成一句能照着做的提示；判断不了就返回 null，
 * 绝不硬猜——错误信息里出现误导性的建议比没有建议更糟。
 *
 * 判定顺序有讲究：先看 stderr 的具体原因，再看退出码。因为 126/127 只是
 * shell 的粗略归类，同一个 127 既可能是「命令不存在」也可能是「解释器缺失」，
 * stderr 已经说清的时候不该退回到按码猜。
 *
 * 注意：不要在这里断言「某个程序在应用域一律不能执行」。实测本机
 * `untrusted_app` 下 `sed`、`awk` 都能正常跑（`[实测 2026-11-29]`），
 * 早期那版文案那样写过，是错的。
 */
internal fun diagnoseStdioExit(exitCode: Int?, stderr: String): String? {
    val tail = stderr.lowercase()
    return when {
        tail.contains("permission denied") || tail.contains("operation not permitted") -> {
            "启动命令里的某个程序被拒绝执行（Permission denied）。常见原因：" +
                "文件没有可执行权限、位于应用无权访问的位置，" +
                "或它依赖的运行时（python/node 等）在本机并不存在。" +
                "请先确认路径与权限；若该程序确实需要更高特权，可勾选「以 root 运行」走 su 通道。"
        }
        tail.contains("no such file or directory") || tail.contains("not found") -> {
            "启动命令或它引用的脚本不存在，请检查路径是否写错，" +
                "以及该文件是否对应用可读（放进应用私有目录最稳）。"
        }
        exitCode == McpStdioLimits.SHELL_EXIT_NOT_EXECUTABLE -> {
            "找到命令但无法执行（exit=126）。常见原因是文件没有可执行权限，" +
                "或该文件位于应用无法访问的位置。"
        }
        exitCode == McpStdioLimits.SHELL_EXIT_NOT_FOUND -> {
            "找不到要执行的命令（exit=127）。请检查命令名拼写，或在启动命令里写绝对路径。"
        }
        else -> null
    }
}
