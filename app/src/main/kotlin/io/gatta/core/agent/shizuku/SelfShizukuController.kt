package io.gatta.core.agent.shizuku

import android.content.Context
import io.gatta.core.agent.device.RootAccess
import java.io.File

internal sealed interface SelfShizukuStatus {
    data object Idle : SelfShizukuStatus
    data object Starting : SelfShizukuStatus
    data class Running(val uid: Int, val pid: Int, val token: String) : SelfShizukuStatus
    data class Failed(val code: String, val message: String) : SelfShizukuStatus
}

/** 自有通道的编排层：探测、启动、停止、执行，统一维护最近一次状态。 */
internal object SelfShizukuController {
    private const val ENABLED_MARKER = "shizuku/enabled"

    @Volatile
    private var last: SelfShizukuStatus = SelfShizukuStatus.Idle

    /** 独立开关，默认关闭；关闭时不参与任何权限合成。 */
    @Volatile
    private var enabledState: Boolean = false

    @Volatile
    private var cachedUid: Int = -1

    fun status(): SelfShizukuStatus = last

    val rootAvailable: Boolean get() = RootAccess.isGranted

    fun enabled(): Boolean = enabledState

    fun refreshEnabled(context: Context) {
        enabledState = File(context.filesDir, ENABLED_MARKER).isFile
    }

    fun setEnabled(context: Context, value: Boolean) {
        val marker = File(context.filesDir, ENABLED_MARKER)
        if (value) {
            marker.parentFile?.mkdirs()
            marker.writeText(System.currentTimeMillis().toString())
        } else {
            marker.delete()
            cachedUid = -1
        }
        enabledState = value
    }

    /** 通道当前身份：开关关闭或通道未运行时返回 -1，供权限合成使用。 */
    fun currentUid(): Int = if (enabledState) cachedUid else -1

    /** 只读探测：用已保存的令牌打一次 ping，不改动任何进程。 */
    fun probe(context: Context): SelfShizukuStatus {
        refreshEnabled(context)
        val token = SelfShizukuLauncher.readToken(context) ?: run {
            last = SelfShizukuStatus.Idle
            cachedUid = -1
            return last
        }
        val reply = SelfShizukuClient(token = token).ping(2_000)
        last = if (reply.ok) {
            val result = reply.result
            cachedUid = result?.optInt("uid", -1) ?: -1
            SelfShizukuStatus.Running(
                uid = cachedUid,
                pid = result?.optInt("pid", -1) ?: -1,
                token = token,
            )
        } else {
            cachedUid = -1
            SelfShizukuStatus.Idle
        }
        return last
    }

    fun start(context: Context): SelfShizukuStatus {
        last = SelfShizukuStatus.Starting
        last = when (val result = SelfShizukuLauncher.launch(context)) {
            is SelfShizukuLaunchResult.Started -> {
                cachedUid = result.uid
                SelfShizukuStatus.Running(result.uid, result.pid, result.token)
            }
            is SelfShizukuLaunchResult.Failed -> {
                cachedUid = -1
                SelfShizukuStatus.Failed(result.code, result.message)
            }
        }
        return last
    }

    fun stop(context: Context): Boolean {
        val stopped = SelfShizukuLauncher.stop(context)
        if (stopped) {
            last = SelfShizukuStatus.Idle
            cachedUid = -1
        }
        return stopped
    }

    /** 通道就绪时以服务身份执行一条命令；未就绪返回 null，由调用方决定如何降级。 */
    fun exec(context: Context, command: String, timeoutMs: Long = SelfShizukuProtocol.DEFAULT_TIMEOUT_MS): SelfShizukuReply? {
        val token = when (val current = probe(context)) {
            is SelfShizukuStatus.Running -> current.token
            else -> return null
        }
        return SelfShizukuClient(token = token).exec(command, timeoutMs)
    }
}
