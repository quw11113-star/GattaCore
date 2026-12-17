package io.gatta.core.agent.shizuku

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import org.json.JSONObject

internal data class SelfShizukuReply(val ok: Boolean, val result: JSONObject?, val code: String, val message: String)

/** App 侧客户端：与本地 app_process 服务对话，一次请求一条连接。 */
internal class SelfShizukuClient(
    private val port: Int = SelfShizukuProtocol.DEFAULT_PORT,
    private val token: String,
) {
    fun ping(timeoutMs: Int = 3_000): SelfShizukuReply =
        request(JSONObject().put("method", SelfShizukuProtocol.METHOD_PING), timeoutMs)

    fun exec(command: String, timeoutMs: Long = SelfShizukuProtocol.DEFAULT_TIMEOUT_MS): SelfShizukuReply =
        request(
            JSONObject()
                .put("method", SelfShizukuProtocol.METHOD_EXEC)
                .put("command", command)
                .put("timeoutMs", timeoutMs),
            // 网络等待要比服务端自己的执行超时再宽一点，避免先于服务端放弃。
            (timeoutMs + 5_000L).coerceAtMost(200_000L).toInt(),
        )

    fun stop(timeoutMs: Int = 3_000): SelfShizukuReply =
        request(JSONObject().put("method", SelfShizukuProtocol.METHOD_STOP), timeoutMs)

    private fun request(payload: JSONObject, timeoutMs: Int): SelfShizukuReply = runCatching {
        val id = System.nanoTime().toString()
        val request = payload.put("id", id).put("token", token)
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
            socket.soTimeout = timeoutMs
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            writer.write(request.toString())
            writer.write("\n")
            writer.flush()
            val line = reader.readLine()?.take(SelfShizukuProtocol.MAX_LINE_CHARS)
                ?: return SelfShizukuReply(false, null, "NO_REPLY", "服务端没有返回内容")
            val reply = JSONObject(line)
            SelfShizukuReply(
                ok = reply.optBoolean("ok"),
                result = reply.optJSONObject("result"),
                code = reply.optString("code"),
                message = reply.optString("message"),
            )
        }
    }.getOrElse { failure ->
        SelfShizukuReply(false, null, "CONNECT_FAILED", failure.message ?: failure.javaClass.simpleName)
    }
}
