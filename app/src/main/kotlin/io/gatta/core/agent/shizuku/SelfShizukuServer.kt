package io.gatta.core.agent.shizuku

import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * app_process 入口，以 shell（uid 2000）身份运行。
 *
 * 只做三件事：回声（ping）、执行命令（exec）、退出（stop）。
 * 不加载 Android 组件，也不持有任何界面状态，避免把危险能力扩散到不需要的地方。
 */
internal object SelfShizukuServer {
    private const val MAX_OUTPUT_CHARS = 256 * 1024

    @JvmStatic
    fun main(args: Array<String>) {
        val port = args.getOrNull(0)?.toIntOrNull() ?: SelfShizukuProtocol.DEFAULT_PORT
        val token = args.getOrNull(1).orEmpty()
        if (token.isBlank()) {
            System.err.println("SELF_SHIZUKU: missing token")
            return
        }
        val server = ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))
        System.err.println("SELF_SHIZUKU: listening on 127.0.0.1:$port uid=${android.os.Process.myUid()}")
        while (true) {
            val socket = runCatching { server.accept() }.getOrNull() ?: continue
            Thread({ handle(socket, token) }, "self-shizuku-conn").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handle(socket: Socket, token: String) {
        socket.use { connection ->
            connection.soTimeout = 0
            val reader = BufferedReader(InputStreamReader(connection.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(connection.getOutputStream(), Charsets.UTF_8))
            val line = reader.readLine()?.take(SelfShizukuProtocol.MAX_LINE_CHARS) ?: return
            val request = runCatching { JSONObject(line) }.getOrNull()
                ?: return reply(writer, SelfShizukuProtocol.error("", SelfShizukuProtocol.CODE_BAD_REQUEST, "请求不是合法 JSON"))
            val id = request.optString("id")
            if (request.optString("token") != token) {
                return reply(writer, SelfShizukuProtocol.error(id, SelfShizukuProtocol.CODE_AUTH_FAILED, "令牌不匹配"))
            }
            when (request.optString("method")) {
                SelfShizukuProtocol.METHOD_PING -> reply(
                    writer,
                    SelfShizukuProtocol.ok(id, JSONObject()
                        .put("uid", android.os.Process.myUid())
                        .put("pid", android.os.Process.myPid())
                        .put("port", SelfShizukuProtocol.DEFAULT_PORT)),
                )
                SelfShizukuProtocol.METHOD_EXEC -> reply(writer, exec(id, request))
                SelfShizukuProtocol.METHOD_STOP -> {
                    reply(writer, SelfShizukuProtocol.ok(id, JSONObject().put("stopping", true)))
                    runCatching { writer.flush() }
                    kotlin.system.exitProcess(0)
                }
                else -> reply(writer, SelfShizukuProtocol.error(id, SelfShizukuProtocol.CODE_BAD_REQUEST, "未知方法"))
            }
        }
    }

    private fun exec(id: String, request: JSONObject): String {
        val command = request.optString("command")
        if (command.isBlank()) {
            return SelfShizukuProtocol.error(id, SelfShizukuProtocol.CODE_BAD_REQUEST, "command 不能为空")
        }
        val timeoutMs = request.optLong("timeoutMs", SelfShizukuProtocol.DEFAULT_TIMEOUT_MS)
            .coerceIn(1_000L, 180_000L)
        val process = runCatching {
            ProcessBuilder("sh", "-c", command).redirectErrorStream(false).start()
        }.getOrNull() ?: return SelfShizukuProtocol.error(id, SelfShizukuProtocol.CODE_EXEC_FAILED, "无法启动命令进程")
        val stdout = StringBuilder()
        val stderr = StringBuilder()
        val outThread = Thread({ drain(process.inputStream.bufferedReader(), stdout) }, "self-shizuku-out").apply { isDaemon = true; start() }
        val errThread = Thread({ drain(process.errorStream.bufferedReader(), stderr) }, "self-shizuku-err").apply { isDaemon = true; start() }
        val finished = runCatching { process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!finished) {
            runCatching { process.destroyForcibly() }
            return SelfShizukuProtocol.error(id, SelfShizukuProtocol.CODE_EXEC_FAILED, "命令执行超时（${timeoutMs}ms）")
        }
        runCatching { outThread.join(500) }
        runCatching { errThread.join(500) }
        return SelfShizukuProtocol.ok(id, JSONObject()
            .put("uid", android.os.Process.myUid())
            .put("exitCode", process.exitValue())
            .put("stdout", stdout.toString().take(MAX_OUTPUT_CHARS))
            .put("stderr", stderr.toString().take(MAX_OUTPUT_CHARS)))
    }

    private fun drain(reader: BufferedReader, sink: StringBuilder) {
        runCatching {
            reader.use { input ->
                val buffer = CharArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (sink.length < MAX_OUTPUT_CHARS) sink.append(buffer, 0, count)
                }
            }
        }
    }

    private fun reply(writer: BufferedWriter, text: String) {
        runCatching {
            writer.write(text)
            writer.write("\n")
            writer.flush()
        }
    }
}
