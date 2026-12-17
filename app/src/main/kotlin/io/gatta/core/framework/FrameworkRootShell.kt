package io.gatta.core.framework

import io.gatta.core.agent.device.BoundedRootCommandExecutor
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.probe.ProbeRuntime
import io.gatta.core.probe.ProbeTargets

/**
 * 管理层唯一的 Root 出口。
 *
 * 只执行本包内写死的脚本；任何来自界面的值（模块 id）进入脚本前，
 * 必须先通过各 Provider 自己的白名单校验。这里不做二次过滤，
 * 是为了让「谁负责校验」只有一个答案。
 *
 * rootAvailable 恒为 true：是否授权交给 su 本身判断，
 * 被拒绝时执行器会返回 ROOT_REQUIRED，这里转成可读的提示。
 */
internal object FrameworkRootShell {

    fun run(
        script: String,
        timeoutMillis: Long = 10_000L,
        maxOutputBytes: Int = 512 * 1024,
    ): BoundedRootCommandExecutor.Result = ProbeRuntime.run(
        target = ProbeTargets.frameworkRootShell,
        args = { mapOf("脚本长度" to script.length, "超时" to timeoutMillis) },
    ) {
        BoundedRootCommandExecutor(AndroidAgentLogger, rootAvailable = { true }).use { executor ->
            executor.execute(script, timeoutMillis = timeoutMillis, maxOutputBytes = maxOutputBytes)
        }
    }

    /** 把失败结果转成给人看的一句话。 */
    fun describeFailure(result: BoundedRootCommandExecutor.Result): String = when {
        result.errorCode == "ROOT_REQUIRED" -> "没有 Root 授权，请在 Magisk 中允许本应用"
        result.errorCode == "ROOT_UNAVAILABLE" -> "无法启动 su"
        result.timedOut -> "Root 命令超时"
        result.errorCode.isNotBlank() -> "Root 命令失败（${result.errorCode}）"
        else -> "Root 命令退出码 ${result.exitCode}：${result.stderr.trim().take(160)}"
    }

    /** 单引号转义，供本包内拼接已校验过的值使用。 */
    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
