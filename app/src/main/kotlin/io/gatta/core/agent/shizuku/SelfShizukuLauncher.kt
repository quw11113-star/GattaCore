package io.gatta.core.agent.shizuku

import android.content.Context
import io.gatta.core.agent.device.RootAccess
import java.io.File
import java.security.SecureRandom

internal sealed interface SelfShizukuLaunchResult {
    data class Started(val token: String, val uid: Int, val pid: Int, val startedProcess: Boolean) : SelfShizukuLaunchResult
    data class Failed(val code: String, val message: String) : SelfShizukuLaunchResult
}

/**
 * 用 Root 把自有的 app_process 服务拉起来。
 *
 * 这一步只负责「起进程 + 等端口就绪」，不碰配对；没有 Root 时明确失败，
 * 由后续的无线调试通道接管。
 */
internal object SelfShizukuLauncher {
    private const val TOKEN_BYTES = 24
    private const val READY_POLL_MS = 400L

    fun tokenFile(context: Context): File = File(context.filesDir, "shizuku/self-token")

    fun readToken(context: Context): String? =
        tokenFile(context).takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.length >= 32 }

    fun writeToken(context: Context, token: String) {
        val file = tokenFile(context)
        file.parentFile?.mkdirs()
        file.writeText(token)
    }

    fun generateToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun launch(context: Context, timeoutMs: Long = 12_000L): SelfShizukuLaunchResult {
        if (!RootAccess.isGranted) {
            return SelfShizukuLaunchResult.Failed("ROOT_REQUIRED", "启动自有通道需要 Root；没有 Root 时请使用无线调试配对")
        }
        val existingToken = readToken(context)
        if (existingToken != null) {
            val ping = SelfShizukuClient(token = existingToken).ping(2_000)
            if (ping.ok) {
                val result = ping.result
                return SelfShizukuLaunchResult.Started(
                    token = existingToken,
                    uid = result?.optInt("uid", -1) ?: -1,
                    pid = result?.optInt("pid", -1) ?: -1,
                    startedProcess = false,
                )
            }
        }
        val token = generateToken()
        writeToken(context, token)
        val apk = context.applicationInfo.publicSourceDir
        val appProcess = when {
            File("/system/bin/app_process64").exists() -> "/system/bin/app_process64"
            else -> "/system/bin/app_process"
        }
        val command = buildString {
            append("export CLASSPATH=").append(shellQuote(apk)).append("; ")
            append("exec setsid ").append(appProcess).append(" /system/bin --nice-name=self_shizuku ")
            append(SelfShizukuProtocol.SERVER_MAIN_CLASS).append(' ')
            append(SelfShizukuProtocol.DEFAULT_PORT).append(' ').append(token)
            append(" >/dev/null 2>&1")
        }
        val started = runCatching {
            ProcessBuilder("su", "-c", command).start()
        }.getOrNull() ?: return SelfShizukuLaunchResult.Failed("SU_START_FAILED", "无法通过 su 启动服务进程")

        val deadline = System.currentTimeMillis() + timeoutMs
        val client = SelfShizukuClient(token = token)
        while (System.currentTimeMillis() < deadline) {
            val ping = client.ping(1_500)
            if (ping.ok) {
                val result = ping.result
                return SelfShizukuLaunchResult.Started(
                    token = token,
                    uid = result?.optInt("uid", -1) ?: -1,
                    pid = result?.optInt("pid", -1) ?: -1,
                    startedProcess = true,
                )
            }
            runCatching { Thread.sleep(READY_POLL_MS) }
        }
        runCatching { started.destroy() }
        return SelfShizukuLaunchResult.Failed(
            "START_TIMEOUT",
            "服务进程未在 ${timeoutMs}ms 内就绪；可能是端口被占用，或 app_process 启动失败",
        )
    }

    fun stop(context: Context): Boolean {
        val token = readToken(context) ?: return true
        val reply = SelfShizukuClient(token = token).stop()
        if (reply.ok) {
            tokenFile(context).delete()
            return true
        }
        return false
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
