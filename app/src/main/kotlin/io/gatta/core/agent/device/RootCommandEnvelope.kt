package io.gatta.core.agent.device

import java.util.UUID

/** 在固定命令执行前确认身份，避免把命令自身的非零退出误判为授权撤销。 */
internal class RootCommandEnvelope(
    command: String,
    /**
     * 期望的执行者 uid。
     *
     * root 通道是 0；Shizuku 通道是 2000（shell）。
     * 不能写死 0——Shizuku 借的是 shell 身份，
     * 硬判 uid 0 会让每条命令都 77 退出，看起来像「授权被撤销」。
     */
    private val expectedUid: Int = 0,
    token: String = UUID.randomUUID().toString(),
) {
    private val marker = "GATTA_ROOT_GRANTED_$token\n"
    val markerBytes: Int get() = marker.length
    val script: String = "[ \"\$(id -u)\" = $expectedUid ] || exit 77; " +
        "printf '%s\\n' ${quote(marker.trimEnd())} >&2; " +
        "exec /system/bin/sh -c ${quote(command)}"

    fun inspect(stderr: String): Output {
        val index = stderr.indexOf(marker)
        return if (index < 0) Output(granted = false, stderr = stderr) else {
            Output(granted = true, stderr = stderr.removeRange(index, index + marker.length))
        }
    }

    data class Output(val granted: Boolean, val stderr: String) {
        fun denied(completed: Boolean): Boolean = completed && !granted
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
