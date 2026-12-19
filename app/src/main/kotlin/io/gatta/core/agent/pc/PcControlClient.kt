package io.gatta.core.agent.pc

import io.gatta.core.agent.model.AgentHttpClient
import io.gatta.core.data.model.PcControlSettings
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 电脑端控制客户端 v1.06。
 * 局域网直连（禁用系统代理）+ HTTP/1.1 Keep-Alive 连接池（按超时档位缓存 client），避免代理劫持与半开连接超时。
 */
internal object PcControlClient {

    sealed interface Result {
        data class Ok(val body: String) : Result
        data class Failure(val code: String, val message: String) : Result
    }

    private const val MAX_RESPONSE_BYTES = 4L * 1024 * 1024

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    /** 共享 Keep-Alive 连接池：最多 8 条空闲长连接，保活 60 秒。 */
    private val sharedConnectionPool = ConnectionPool(8, 60, TimeUnit.SECONDS)

    /** 按超时秒数缓存 OkHttpClient，避免每请求新建 client 丢失连接复用。 */
    private val clientCache = java.util.concurrent.ConcurrentHashMap<Int, OkHttpClient>()

    /** 幂等只读 pc_act action 白名单：仅这些动作允许陈旧连接重试。 */
    private val IDEMPOTENT_ACT_ACTIONS = setOf("ls", "glob", "read_text", "read_many", "grep", "outline", "which", "bg_status", "log", "pty_list", "pty_read")

    private fun clientFor(seconds: Int): OkHttpClient = clientCache.computeIfAbsent(seconds) {
        AgentHttpClient.client.newBuilder()
            .proxy(Proxy.NO_PROXY) // 局域网直连 PC 必须绕过系统代理
            .connectionPool(sharedConnectionPool)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(seconds.toLong(), TimeUnit.SECONDS)
            .writeTimeout(seconds.toLong(), TimeUnit.SECONDS)
            .callTimeout((seconds + 10).toLong(), TimeUnit.SECONDS)
            .retryOnConnectionFailure(false) // 由 execute 精确控制只读幂等重试
            .build()
    }

    private fun endpoint(settings: PcControlSettings, path: String, extraQuery: String = ""): String {
        val base = settings.normalizedBaseUrl()
        // 令牌只走 Authorization 请求头，绝不进 URL（日志/浏览器历史/代理都会记录 query）。
        return if (extraQuery.isBlank()) "$base$path" else "$base$path?$extraQuery"
    }

    private suspend fun get(
        settings: PcControlSettings,
        path: String,
        query: String = "",
        timeoutOverride: Int? = null,
    ): Result {
        prepare(settings)?.let { return it }
        val request = Request.Builder().url(endpoint(settings, path, query)).get().build()
        return execute(settings, request, timeoutOverride = timeoutOverride, isIdempotentRead = true)
    }

    private suspend fun postJson(
        settings: PcControlSettings,
        path: String,
        jsonBody: String,
        timeoutOverride: Int? = null,
        isIdempotentRead: Boolean = false,
    ): Result {
        prepare(settings)?.let { return it }
        val request = Request.Builder()
            .url(endpoint(settings, path))
            .post(jsonBody.toRequestBody(jsonMedia))
            .build()
        return execute(settings, request, timeoutOverride = timeoutOverride, isIdempotentRead = isIdempotentRead)
    }

    suspend fun ping(settings: PcControlSettings): Result = get(settings, "/ping")

    suspend fun act(settings: PcControlSettings, action: String, argsJson: String): Result =
        postJson(
            settings = settings,
            path = "/act",
            jsonBody = "{\"action\":${org.json.JSONObject.quote(action)},\"args\":${argsJson.ifBlank { "{}" }}}",
            isIdempotentRead = action.trim().lowercase() in IDEMPOTENT_ACT_ACTIONS,
        )

    suspend fun readFile(settings: PcControlSettings, path: String): Result =
        get(settings, "/get", "path=" + java.net.URLEncoder.encode(path, "UTF-8"))

    suspend fun writeFile(settings: PcControlSettings, path: String, bytes: ByteArray): Result {
        prepare(settings)?.let { return it }
        val query = "path=" + java.net.URLEncoder.encode(path, "UTF-8")
        val request = Request.Builder()
            .url(endpoint(settings, "/put", query))
            .post(bytes.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        return execute(settings, request)
    }

    suspend fun execBg(settings: PcControlSettings, cmd: String, cwd: String? = null, shell: String? = null): Result {
        val payload = org.json.JSONObject().put("cmd", cmd).apply {
            if (!cwd.isNullOrBlank()) put("cwd", cwd)
            if (!shell.isNullOrBlank()) put("shell", shell)
        }
        return postJson(settings, "/exec_bg", payload.toString())
    }

    suspend fun bgStatus(settings: PcControlSettings, jobId: String = "", tail: Int = 80): Result {
        val query = buildString {
            if (jobId.isNotBlank()) {
                append("job_id=").append(java.net.URLEncoder.encode(jobId, "UTF-8")).append('&')
            }
            append("tail=").append(tail.coerceIn(1, 400))
        }
        return get(settings, "/bg_status", query)
    }

    suspend fun bgWait(
        settings: PcControlSettings,
        jobId: String,
        timeoutSec: Int = 20,
        tail: Int = 100,
        byteOffset: Int? = null,
    ): Result {
        val payload = org.json.JSONObject()
            .put("job_id", jobId)
            .put("timeout_sec", timeoutSec.coerceIn(5, 55))
            .put("tail_lines", tail.coerceIn(1, 400))
            .apply { if (byteOffset != null) put("byte_offset", byteOffset.coerceAtLeast(0)) }
        return postJson(settings, "/bg_wait", payload.toString(), timeoutOverride = 65)
    }

    suspend fun ptyStart(
        settings: PcControlSettings,
        cmd: String = "",
        cwd: String? = null,
        cols: Int = 120,
        rows: Int = 36,
        shell: String = "powershell",
    ): Result {
        val payload = org.json.JSONObject()
            .put("cmd", cmd)
            .put("cols", cols.coerceIn(20, 400))
            .put("rows", rows.coerceIn(5, 200))
            .put("shell", shell)
            .apply { if (!cwd.isNullOrBlank()) put("cwd", cwd) }
        return postJson(settings, "/pty_start", payload.toString())
    }

    suspend fun ptyWrite(
        settings: PcControlSettings,
        sessionId: String,
        data: String = "",
        enter: Boolean = false,
        ctrlC: Boolean = false,
    ): Result {
        val payload = org.json.JSONObject()
            .put("session_id", sessionId)
            .put("data", data)
            .put("enter", enter)
            .put("ctrl_c", ctrlC)
        return postJson(settings, "/pty_write", payload.toString())
    }

    suspend fun ptyRead(
        settings: PcControlSettings,
        sessionId: String,
        cursor: Int = 0,
        waitSec: Double = 2.0,
        maxChars: Int = 16000,
        stripAnsi: Boolean = true,
    ): Result {
        val query = buildString {
            append("session_id=").append(java.net.URLEncoder.encode(sessionId, "UTF-8"))
            append("&cursor=").append(cursor.coerceAtLeast(0))
            append("&wait_sec=").append(waitSec.coerceIn(0.0, 30.0))
            append("&max_chars=").append(maxChars.coerceIn(500, 64000))
            append("&strip_ansi=").append(if (stripAnsi) "1" else "0")
        }
        return get(settings, "/pty_read", query, timeoutOverride = (waitSec.toInt() + 15).coerceAtLeast(25))
    }

    suspend fun ptyResize(settings: PcControlSettings, sessionId: String, cols: Int = 120, rows: Int = 36): Result {
        val payload = org.json.JSONObject()
            .put("session_id", sessionId)
            .put("cols", cols.coerceIn(20, 400))
            .put("rows", rows.coerceIn(5, 200))
        return postJson(settings, "/pty_resize", payload.toString())
    }

    suspend fun ptyList(settings: PcControlSettings): Result = get(settings, "/pty_list")

    suspend fun ptyKill(settings: PcControlSettings, sessionId: String): Result =
        postJson(settings, "/pty_kill", org.json.JSONObject().put("session_id", sessionId).toString())

    suspend fun logOf(
        settings: PcControlSettings,
        jobId: String = "",
        tail: Int = 120,
        byteOffset: Int? = null,
    ): Result {
        val query = buildString {
            if (jobId.isNotBlank()) append("job_id=").append(java.net.URLEncoder.encode(jobId, "UTF-8"))
            if (isNotEmpty()) append('&')
            append("tail=").append(tail.coerceIn(1, 500))
            if (byteOffset != null) append("&byte_offset=").append(byteOffset.coerceAtLeast(0))
        }
        return get(settings, "/log", query)
    }

    suspend fun kill(
        settings: PcControlSettings,
        pid: Int? = null,
        name: String = "",
        jobId: String = "",
    ): Result {
        val payload = org.json.JSONObject().apply {
            if (pid != null) put("pid", pid)
            if (name.isNotBlank()) put("name", name)
            if (jobId.isNotBlank()) put("job_id", jobId)
        }
        return postJson(settings, "/kill", payload.toString())
    }

    suspend fun shot(
        settings: PcControlSettings,
        maxEdge: Int? = null,
        quality: Int? = null,
        format: String? = null,
    ): Result {
        val payload = org.json.JSONObject().apply {
            if (maxEdge != null) put("max_edge", maxEdge.coerceIn(320, 4096))
            if (quality != null) put("quality", quality.coerceIn(40, 95))
            if (!format.isNullOrBlank()) put("format", format.trim().lowercase())
        }
        return postJson(settings, "/shot", payload.toString(), timeoutOverride = 40)
    }

    suspend fun keys(settings: PcControlSettings, text: String, keysJson: String? = null): Result {
        val payload = org.json.JSONObject().put("text", text).apply {
            if (!keysJson.isNullOrBlank()) {
                runCatching { put("keys", org.json.JSONTokener(keysJson).nextValue()) }
            }
        }
        return postJson(settings, "/keys", payload.toString())
    }

    suspend fun mouse(
        settings: PcControlSettings,
        action: String,
        x: Int? = null,
        y: Int? = null,
        button: String = "left",
        delta: Int = 120,
    ): Result {
        val payload = org.json.JSONObject()
            .put("action", action)
            .put("button", button)
            .put("delta", delta)
            .apply {
                if (x != null) put("x", x)
                if (y != null) put("y", y)
            }
        return postJson(settings, "/mouse", payload.toString())
    }

    private fun prepare(settings: PcControlSettings): Result? {
        if (settings.normalizedBaseUrl().isEmpty()) {
            return Result.Failure(
                "PC_NOT_CONFIGURED",
                "还没填电脑端地址。到「设置 → 电脑端控制」先下载电脑端安装程序（GattaCore-PCAgent-Setup.exe）到电脑安装并启动，" +
                    "再填入窗口里显示的 IP 和访问令牌。",
            )
        }
        return null
    }

    private suspend fun execute(
        settings: PcControlSettings,
        request: Request,
        timeoutOverride: Int? = null,
        isIdempotentRead: Boolean = false,
    ): Result =
        withContext(Dispatchers.IO) {
            val effectiveTimeout = timeoutOverride ?: settings.timeoutSeconds
            // 不再强制 Connection: close —— 默认 HTTP/1.1 Keep-Alive，连接可被后续请求复用。
            val authed = request.newBuilder()
                .header("Authorization", "Bearer " + settings.token.trim())
                .build()
            val client = clientFor(effectiveTimeout)
            val startMs = System.currentTimeMillis()

            fun readResponse(response: okhttp3.Response): Result {
                val body = response.body
                val length = body.contentLength()
                if (length > MAX_RESPONSE_BYTES) {
                    return Result.Failure(
                        "PC_RESPONSE_TOO_LARGE",
                        "电脑端返回内容过大（${length} 字节），超过 4 MB 上限",
                    )
                }
                val text = body.string()
                if (!response.isSuccessful) {
                    val head = text.take(400)
                    return Result.Failure("PC_HTTP_${response.code}", "电脑端返回 HTTP ${response.code}：$head")
                }
                return Result.Ok(text)
            }

            fun timeoutFailure(t: java.net.SocketTimeoutException): Result {
                val elapsedSec = (System.currentTimeMillis() - startMs) / 1000.0
                val detail = t.message?.take(120) ?: "timeout"
                return Result.Failure(
                    "PC_TIMEOUT",
                    "电脑端请求超时（实际耗时 %.1f 秒，上限 %d 秒，详情：%s）。".format(elapsedSec, effectiveTimeout, detail) +
                        "若耗时接近 8 秒通常是连不上该 IP/端口；若为长耗时命令请改用 exec_bg + bg_wait。",
                )
            }

            fun unreachable(io: IOException): Result = Result.Failure(
                "PC_UNREACHABLE",
                "连不上电脑端（${settings.normalizedBaseUrl()}）：${io.javaClass.simpleName}。" +
                    "先看下电脑上的服务窗口还在不在、两台设备是不是同一个局域网，" +
                    "以及 Windows 防火墙有没有放行 8765 端口。",
            )

            try {
                client.newCall(authed).execute().use { readResponse(it) }
            } catch (timeout: java.net.SocketTimeoutException) {
                timeoutFailure(timeout) // 超时绝不重试，避免长任务被重复触发
            } catch (io: IOException) {
                if (!isIdempotentRead) {
                    unreachable(io) // 写操作绝不自动重试，防止重复执行
                } else {
                    // 陈旧连接（EOF/StreamReset/SocketException 等）：清池后强制新连接重试 1 次。
                    sharedConnectionPool.evictAll()
                    val retry = authed.newBuilder().header("Connection", "close").build()
                    try {
                        client.newCall(retry).execute().use { readResponse(it) }
                    } catch (timeout2: java.net.SocketTimeoutException) {
                        timeoutFailure(timeout2)
                    } catch (io2: IOException) {
                        unreachable(io2)
                    }
                }
            }
        }
}
