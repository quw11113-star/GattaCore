package io.gatta.core.agent.mcp

import io.gatta.core.agent.device.rootChannelAvailable
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONObject

/**
 * 一个 stdio 子进程和它的两条读线程。只管进程、读写与回收，不认识协议语义。
 *
 * 走 `sh -c` / `su -c` 而不是 ProcessBuilder(argv)：切目录、设环境变量、
 * exec 到目标这三件事必须发生在同一个子进程里，而 su 只吃一个命令串。
 */
internal class McpStdioProcess(
    private val spec: McpStdioLaunchSpec,
) {
    private class Pending {
        val queue = LinkedBlockingQueue<JSONObject>(1)
    }

    private val process: Process
    private val reader: BufferedReader
    private val writer: BufferedWriter
    private val pending = ConcurrentHashMap<Long, Pending>()
    private val stderrTail = StringBuilder()

    /**
     * stderr 读完的信号。
     *
     * 两条读线程是并行的：stdout 读到 EOF 时 stderr 线程往往还没读完，
     * 此时直接拼 failureSummary 会丢掉真正的死因（第一版就这么丢的）。
     * 收尾时必须先等它读完，并且只等一个有界时间，不能为此挂住。
     */
    private val stderrDone = CountDownLatch(1)

    @Volatile
    var failed: Boolean = false
        private set

    @Volatile
    var exitCode: Int? = null
        private set

    @Volatile
    var closed: Boolean = false
        private set

    init {
        if (spec.isEmpty()) throw McpStdioStartException("MCP stdio 启动命令为空")
        val script = spec.script()
        val command = if (spec.asRoot) {
            if (!rootChannelAvailable()) throw McpStdioRootUnavailableException()
            listOf("su", "-c", script)
        } else {
            listOf("sh", "-c", script)
        }
        val builder = ProcessBuilder(command).redirectErrorStream(false)
        if (builder.environment()["PATH"].isNullOrBlank()) {
            builder.environment()["PATH"] = McpStdioLimits.DEFAULT_PATH
        }
        process = try {
            builder.start()
        } catch (failure: IOException) {
            throw McpStdioStartException(
                "MCP stdio 进程启动失败：${failure.message ?: "原因未知"}"
            )
        }
        reader = BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8))
        writer = BufferedWriter(OutputStreamWriter(process.outputStream, Charsets.UTF_8))
        thread(name = "mcp-stdio-stdout", isDaemon = true) { readStdout() }
        thread(name = "mcp-stdio-stderr", isDaemon = true) { readStderr() }
    }

    fun isAlive(): Boolean = !failed && !closed && process.isAlive

    fun register(id: Long) {
        pending[id] = Pending()
    }

    fun unregister(id: Long) {
        pending.remove(id)
    }

    fun write(message: JSONObject) {
        synchronized(writer) {
            writer.write(message.toString())
            writer.write("\n")
            writer.flush()
        }
    }

    /** 等这一条响应；超时返回 null，中断也返回 null（由上层判成超时）。 */
    fun await(id: Long, timeoutMs: Long): JSONObject? {
        val slot = pending[id] ?: return null
        return try {
            slot.queue.poll(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            null
        }
    }

    fun shutdown() {
        closed = true
        failPending("MCP stdio 客户端已关闭")
        runCatching { process.outputStream.close() }
        runCatching { process.destroy() }
        val exited = runCatching {
            process.waitFor(McpStdioLimits.CLOSE_WAIT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
        if (!exited) {
            runCatching { process.destroyForcibly() }
            runCatching { process.waitFor(McpStdioLimits.CLOSE_WAIT_MS, TimeUnit.MILLISECONDS) }
        }
        captureExitCode()
    }

    fun failureSummary(): String = buildString {
        append("MCP stdio 进程已退出（exit=")
        append(exitCode ?: "未知")
        append('）')
        val tail = stderrSummary()
        if (tail.isNotBlank()) append("，stderr: ").append(tail)
        val hint = diagnoseStdioExit(exitCode, tail)
        if (hint != null) append("。").append(hint)
    }

    private fun readStdout() {
        try {
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank() || line.length > McpStdioLimits.MAX_LINE_CHARS) continue
                val message = runCatching { JSONObject(line) }.getOrNull() ?: continue
                val rawId = message.opt("id")
                if (rawId == null || rawId == JSONObject.NULL) continue
                val id = rawId.toString().toLongOrNull() ?: continue
                pending[id]?.queue?.offer(message)
            }
        } catch (_: IOException) {
        } catch (_: Throwable) {
        } finally {
            failed = true
            // 先让 stderr 线程收尾，再取退出码：两者都影响这条错误信息的可读性。
            runCatching {
                stderrDone.await(McpStdioLimits.STDERR_DRAIN_MS, TimeUnit.MILLISECONDS)
            }
            captureExitCode()
            failPending(failureSummary())
        }
    }

    private fun readStderr() {
        try {
            val errorReader = BufferedReader(
                InputStreamReader(process.errorStream, Charsets.UTF_8)
            )
            errorReader.use { source ->
                while (true) {
                    val line = source.readLine() ?: break
                    if (line.isEmpty()) continue
                    synchronized(stderrTail) {
                        stderrTail.append(line).append('\n')
                        val overflow = stderrTail.length - McpStdioLimits.MAX_STDERR_CHARS
                        if (overflow > 0) stderrTail.delete(0, overflow)
                    }
                }
            }
        } catch (_: IOException) {
        } catch (_: Throwable) {
        } finally {
            stderrDone.countDown()
        }
    }

    /**
     * 取退出码。
     *
     * 读到 EOF 只说明输出流关掉了，进程未必已经被 wait 回收；
     * 直接调 exitValue() 会抛 IllegalThreadStateException，退出码就变成「未知」。
     * 先给一个有界宽限等它真正退出，再取；仍取不到才是真的未知。
     */
    private fun captureExitCode() {
        if (exitCode != null) return
        runCatching {
            process.waitFor(McpStdioLimits.EXIT_GRACE_MS, TimeUnit.MILLISECONDS)
            process.exitValue()
        }.onSuccess { exitCode = it }
    }

    private fun failPending(reason: String) {
        val payload = JSONObject().put(
            "error",
            JSONObject().put("code", -32001).put("message", reason),
        )
        pending.values.forEach { it.queue.offer(payload) }
        pending.clear()
    }

    private fun stderrSummary(): String {
        val tail = synchronized(stderrTail) { stderrTail.toString() }
        return tail.replace('\n', ' ').trim().take(200)
    }
}
