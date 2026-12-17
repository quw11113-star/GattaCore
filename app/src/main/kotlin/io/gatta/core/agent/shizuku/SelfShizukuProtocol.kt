package io.gatta.core.agent.shizuku

import org.json.JSONObject

/** 自有 shell 通道：App 与 app_process 服务之间的行协议。 */
internal object SelfShizukuProtocol {
    const val DEFAULT_PORT = 18901
    const val DEFAULT_TIMEOUT_MS = 30_000L
    const val MAX_LINE_CHARS = 2 * 1024 * 1024

    const val METHOD_PING = "ping"
    const val METHOD_EXEC = "exec"
    const val METHOD_STOP = "stop"

    const val CODE_AUTH_FAILED = "AUTH_FAILED"
    const val CODE_BAD_REQUEST = "BAD_REQUEST"
    const val CODE_EXEC_FAILED = "EXEC_FAILED"

    const val SERVER_MAIN_CLASS = "io.gatta.core.agent.shizuku.SelfShizukuServer"

    fun ok(id: String, payload: JSONObject): String =
        JSONObject().put("id", id).put("ok", true).put("result", payload).toString()

    fun error(id: String, code: String, message: String): String =
        JSONObject().put("id", id).put("ok", false)
            .put("code", code).put("message", message.take(300)).toString()
}
