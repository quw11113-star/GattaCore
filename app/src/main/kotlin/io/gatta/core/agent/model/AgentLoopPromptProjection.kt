package io.gatta.core.agent.model

import io.gatta.core.agent.runtime.AgentEvent
import org.json.JSONArray
import org.json.JSONObject

/**
 * `AgentLoop` 的纯消息投影与事件映射辅助函数，避免主循环文件过度膨胀。
 */
internal object AgentLoopPromptProjection {

    /**
     * 把动态运行期提醒附着到最后一条非敏感工具回执的副本中，避免改写顶层 system prompt 击穿缓存。
     * 若当前消息尾端没有可安全附着的 JSON 工具回执，返回 null 由调用方回退到 system 提示。
     */
    fun injectRuntimeHintOnTrailingToolResult(
        source: JSONArray,
        systemCount: Int,
        sensitiveToolCallIds: Set<String>,
        hint: String,
    ): JSONArray? {
        var targetIndex = -1
        for (index in source.length() - 1 downTo systemCount) {
            val item = source.optJSONObject(index) ?: continue
            val role = item.optString("role")
            if (role == "tool") {
                val callId = item.optString("tool_call_id")
                if (callId !in sensitiveToolCallIds) {
                    targetIndex = index
                    break
                }
            } else if (!item.optBoolean("_gatta_observation")) {
                break
            }
        }
        if (targetIndex < 0) return null
        val target = source.optJSONObject(targetIndex) ?: return null
        val rawContent = target.opt("content") as? String ?: return null
        val parsed = runCatching { JSONObject(rawContent) }.getOrNull() ?: return null
        parsed.put("_gatta_runtime_hint", hint)
        return JSONArray().also { copy ->
            for (index in 0 until source.length()) {
                if (index == targetIndex) {
                    copy.put(JSONObject(target.toString()).put("content", parsed.toString()))
                } else {
                    copy.put(source.get(index))
                }
            }
        }
    }

    /** 小模型模式：剥离全部 system 消息，只保留 user / assistant 历史。 */
    fun stripSystemMessagesForLimitedTools(raw: JSONArray): JSONArray {
        val kept = JSONArray()
        var stripped = 0
        for (index in 0 until raw.length()) {
            val item = raw.optJSONObject(index) ?: continue
            if (item.optString("role") == "system") {
                stripped++
            } else {
                kept.put(item)
            }
        }
        if (stripped > 0) {
            android.util.Log.d("Gatta", "limited_tools: 剥掉 $stripped 条 system 消息")
        }
        return kept
    }

    fun prependSystemHint(baseProjected: JSONArray, systemHint: String): JSONArray =
        JSONArray().also { copy ->
            var inserted = false
            for (index in 0 until baseProjected.length()) {
                val message = baseProjected.get(index)
                if (!inserted && (message as? JSONObject)?.optString("role") != "system") {
                    copy.put(AgentRuntimeHint.message(systemHint))
                    inserted = true
                }
                copy.put(message)
            }
            if (!inserted) copy.put(AgentRuntimeHint.message(systemHint))
        }
}

internal fun ProviderEvent.toAgentEvent(round: Int): AgentEvent? =
    when (this) {
        ProviderEvent.RequestStarted -> AgentEvent.ProviderRequestStarted(round)
        is ProviderEvent.ResponseHeaders -> AgentEvent.ProviderResponseStarted(round, httpCode)
        is ProviderEvent.BlockStart -> AgentEvent.AssistantBlockStart(
            round = round,
            kind = kind.toRuntimeKind(),
            index = index,
            blockId = blockId,
            name = name,
        )
        is ProviderEvent.BlockDelta -> AgentEvent.AssistantBlockDelta(
            round = round,
            kind = kind.toRuntimeKind(),
            index = index,
            deltaChars = delta.length,
            delta = delta,
        )
        is ProviderEvent.BlockEnd -> AgentEvent.AssistantBlockEnd(
            round = round,
            kind = kind.toRuntimeKind(),
            index = index,
            blockId = blockId,
            name = name,
            contentChars = content.length,
            replacementContent = content.takeIf { replaceContent },
        )
        is ProviderEvent.Usage -> AgentEvent.UsageReceived(round = round, usage = usage)
        is ProviderEvent.HostedToolStarted -> AgentEvent.HostedToolStarted(
            round = round,
            toolCallId = id,
            name = name,
        )
        is ProviderEvent.HostedToolFinished -> AgentEvent.HostedToolFinished(
            round = round,
            toolCallId = id,
            name = name,
            success = success,
        )
        is ProviderEvent.SearchSuggestions -> AgentEvent.SearchSuggestions(round, index, html)
        is ProviderEvent.Completed -> null
    }

private fun AssistantBlockKind.toRuntimeKind(): AgentEvent.AssistantBlockKind =
    when (this) {
        AssistantBlockKind.TEXT -> AgentEvent.AssistantBlockKind.TEXT
        AssistantBlockKind.THINKING -> AgentEvent.AssistantBlockKind.THINKING
        AssistantBlockKind.TOOL_CALL -> AgentEvent.AssistantBlockKind.TOOL_CALL
    }
