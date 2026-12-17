package io.gatta.core.agent.tool

import io.gatta.core.agent.device.RootAccess
import io.gatta.core.agent.device.BoundedRootCommandExecutor
import io.gatta.core.agent.model.AgentModelClient
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

internal class PrivilegeDegradeDrill(
    private val execute: (AgentModelClient.ToolCall) -> AgentModelClient.ToolResult,
) {
    /**
     * 降级演练：在「假装没有 root」的语义下，真实执行一组代表性工具，
     * 看它们是干净拒绝、自动降成 user 身份、还是直接崩。
     *
     * 为什么需要这个：`RootAccess.withSimulatedUnavailable` 把全进程的
     * `isGranted` 强制成 false，因此 `AgentToolRequirements.rootDenied`、
     * `identityFor(environment, rootAvailable)`、`BoundedRootCommandExecutor`
     * 这些分叉点全都会走到无 root 分支——这是真机有 root 时
     * 唯一能触发 `SHELL` / `NONE` 执行路径的办法。
     *
     * 安全：只跑只读或幂等的工具（echo、列目录、读文本、查一个设置），
     * 不写文件、不改系统设置、不动分区。结束后自动恢复。
     */
    fun run(): String {
        if (!drillGuard.compareAndSet(false, true)) {
            return providerError("DRILL_RUNNING", "降级演练正在进行，请勿重复调用")
        }
        try {
            return io.gatta.core.agent.device.RootAccess.withSimulatedUnavailable {
                val probes = listOf(
                    "terminal" to """{"action":"exec","command":"echo drill-probe"}""",
                    "terminal" to """{"action":"exec","command":"id -u","identity":"root"}""",
                    "read_file" to """{"path":"/storage/emulated/0/Download/README.md"}""",
                    "list_directory" to """{"path":"/storage/emulated/0/Download","limit":5}""",
                    "get_setting" to """{"namespace":"system","key":"screen_brightness"}""",
                    "top_memory_apps" to """{"limit":3}""",
                )
                val results = JSONArray()
                probes.forEach { (name, argsJson) ->
                    val started = System.currentTimeMillis()
                    val content = runCatching {
                        execute(
                            AgentModelClient.ToolCall(
                                id = "drill-$name",
                                name = name,
                                argumentsJson = argsJson,
                            ),
                        ).content
                    }.getOrElse { throwable ->
                        JSONObject()
                            .put("ok", false)
                            .put("code", "DRILL_THREW")
                            .put("message", throwable.javaClass.simpleName + ": " + (throwable.message ?: ""))
                            .toString()
                    }
                    val parsed = runCatching { JSONObject(content) }.getOrNull()
                    results.put(
                        JSONObject()
                            .put("tool", name)
                            .put("ok", parsed?.optBoolean("ok") ?: false)
                            .put("code", parsed?.optString("code").orEmpty())
                            .put("elapsed_ms", System.currentTimeMillis() - started)
                            .put("excerpt", content.take(240)),
                    )
                }
                JSONObject()
                    .put("ok", true)
                    .put("simulated_tier", "none")
                    .put("note", "本次执行期间 RootAccess.isGranted 被强制为 false；结束后已自动恢复。")
                    .put("results", results)
                    .toString()
            }
        } finally {
            drillGuard.set(false)
        }
    }

    private val drillGuard = java.util.concurrent.atomic.AtomicBoolean(false)

}
