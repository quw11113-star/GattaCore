package io.gatta.core.hook

import android.content.Context
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.core.AndroidAgentLogger
import org.json.JSONObject

/**
 * 进程内的脚本运行时。
 *
 * 设计前提是**零成本旁路**：没装脚本、脚本全关、或者根本没初始化过，
 * 每个 hook 点都只是读一个空列表然后原样返回。调模型、执行工具的主路径
 * 不应该为了「以后可能用到」而变慢。
 */
internal object HookScriptRuntime {

    private val engine = HookScriptEngine()

    @Volatile
    private var scripts: List<HookScript> = emptyList()

    /** App 启动时调用一次；失败就是没有脚本，不影响任何主流程。 */
    fun install(context: Context) {
        scripts = runCatching { HookScriptStore.list(context.applicationContext) }
            .onFailure { AndroidAgentLogger.warn("hook scripts load failed: ${it.javaClass.simpleName}") }
            .getOrDefault(emptyList())
    }

    fun reload(context: Context) = install(context)

    fun scripts(): List<HookScript> = scripts

    fun hasEnabled(point: HookPoint): Boolean = scripts.any { it.enabled && it.point == point }

    /**
     * 在指定位置跑一遍脚本。
     *
     * 任何异常都吞掉并原样返回：hook 是旁路，不能成为新的故障源。
     */
    fun apply(point: HookPoint, payload: JSONObject): HookScriptEngine.Outcome {
        if (!hasEnabled(point)) return HookScriptEngine.Outcome(payload)
        return runCatching { engine.apply(point, payload, scripts) }
            .onFailure { AndroidAgentLogger.warn("hook apply failed: ${it.javaClass.simpleName}") }
            .getOrDefault(HookScriptEngine.Outcome(payload))
    }

    /** 界面自检用：不论是否启用都跑一遍，让人先看清会改成什么样。 */
    fun preview(point: HookPoint, payload: JSONObject): HookScriptEngine.Outcome =
        runCatching { engine.apply(point, payload, scripts) }
            .getOrDefault(HookScriptEngine.Outcome(payload))
}

/**
 * 工具调用的接线层。
 *
 * 只接「调用前」这一个点：参数是纯数据，改坏了最多是一次失败的调用，看得见、退得回。
 * 「调用后」改写结果风险高得多——结果结构一旦被改乱，模型会把错误当成事实记住，
 * 所以那个点先留接口，不接进主路径。
 */
internal object HookToolBridge {

    data class Decision(
        val argumentsJson: String,
        /** 非 null 表示被脚本阻断，内容是要回给模型的理由。 */
        val blocked: String? = null,
    )

    fun beforeExecution(call: AgentModelClient.ToolCall): Decision {
        if (!HookScriptRuntime.hasEnabled(HookPoint.TOOL_ARGUMENTS)) return Decision(call.argumentsJson)
        val args = runCatching {
            JSONObject(call.argumentsJson.ifBlank { "{}" })
        }.getOrNull() ?: return Decision(call.argumentsJson)
        val payload = JSONObject()
            .put("name", call.name)
            .put("id", call.id)
            .put("arguments", args)
        val outcome = HookScriptRuntime.apply(HookPoint.TOOL_ARGUMENTS, payload)
        outcome.blocked?.let { return Decision(call.argumentsJson, it) }
        if (!outcome.changed) return Decision(call.argumentsJson)
        val rewritten = outcome.payload.optJSONObject("arguments") ?: return Decision(call.argumentsJson)
        return Decision(rewritten.toString())
    }
}
