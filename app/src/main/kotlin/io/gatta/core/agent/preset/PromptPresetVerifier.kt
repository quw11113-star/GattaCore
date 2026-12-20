package io.gatta.core.agent.preset

import io.gatta.core.agent.model.AgentConversationCodec
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentProviderClient
import io.gatta.core.agent.model.AssistantBlockKind
import io.gatta.core.agent.model.AssistantStopReason
import io.gatta.core.agent.model.ProviderClientFactory
import io.gatta.core.agent.model.ProviderEvent
import io.gatta.core.agent.model.ProviderReasoning
import io.gatta.core.agent.model.ProviderRequest
import io.gatta.core.agent.model.ProviderRequestPurpose
import io.gatta.core.agent.runtime.AgentRunController
import io.gatta.core.data.repository.RuntimeConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** 预设实测检验项：用客观信号代替拍脑袋猜测。 */
internal data class PromptProbeCheck(
    val name: String,
    val passed: Boolean,
    val detail: String,
)

internal data class PromptProbeResult(
    val modelLabel: String,
    val detectedFamily: ModelAdaptationFamily,
    val ok: Boolean,
    val stopReason: AssistantStopReason,
    val ttftMs: Long?,
    val totalMs: Long,
    val outputChars: Int,
    val estimatedOutputTokens: Int,
    val checks: List<PromptProbeCheck>,
    val previewText: String,
    val errorMessage: String? = null,
)

/**
 * 用当前已配置的真实模型对预设三槽位执行一次隔离试跑，输出可量化检验指标：
 * 首字延迟（TTFT）、总耗时、终止原因（含是否触发内容过滤/截断）、无出戏/AI 套话检查、无标签泄漏检查。
 */
internal class PromptPresetVerifier(
    private val loadConfig: suspend () -> AgentModelClient.ModelConfig? = RuntimeConfigRepository::currentRuntimeConfig,
    private val providerFor: (AgentModelClient.ModelConfig) -> AgentProviderClient = ProviderClientFactory::getClient,
) {
    suspend fun verify(
        slots: ComposedPresetSlots,
        scope: PresetScope,
        probePrompt: String = defaultProbePrompt(scope),
    ): PromptProbeResult {
        val config = try {
            loadConfig()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            return failedResult("未配置模型", ModelAdaptationFamily.CUSTOM, "读取模型配置失败：${error.message ?: error.javaClass.simpleName}")
        } ?: return failedResult("未配置模型", ModelAdaptationFamily.CUSTOM, "当前没有可用的已启用模型，请先在模型服务商里配置。")

        val family = ModelAdaptationFamily.resolve(config)
        val modelLabel = config.modelDisplayName.ifBlank { config.model }
        val testConfig = ProviderReasoning.lightweightConfig(config)
        val messages = buildProbeMessages(slots, probePrompt)
        val startedAt = System.nanoTime()
        var firstTextAt: Long? = null

        return try {
            val outcome = withTimeoutOrNull(TIMEOUT_MS) {
                coroutineScope {
                    val controller = AgentRunController()
                    val work = async(Dispatchers.IO) {
                        providerFor(testConfig).complete(
                            ProviderRequest(
                                config = testConfig,
                                messages = messages,
                                tools = JSONArray(),
                                purpose = ProviderRequestPurpose.SUGGESTIONS,
                            ),
                            controller,
                        ) { event ->
                            if (firstTextAt == null &&
                                event is ProviderEvent.BlockDelta &&
                                event.kind == AssistantBlockKind.TEXT &&
                                event.delta.isNotEmpty()
                            ) {
                                firstTextAt = System.nanoTime()
                            }
                        }
                    }
                    try {
                        work.await()
                    } catch (error: CancellationException) {
                        controller.cancel()
                        throw error
                    }
                }
            }
            val totalMs = ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(1L)
            if (outcome == null) {
                return failedResult(modelLabel, family, "试跑超时（>${TIMEOUT_MS / 1000}s），建议精简规则或降低思考档位。", totalMs)
            }
            val ttftMs = firstTextAt?.let { ((it - startedAt) / 1_000_000L).coerceAtLeast(1L) }
            val text = outcome.assistantMessage.optString("content").trim()
            val checks = evaluateResponse(text, outcome.stopReason, scope)
            PromptProbeResult(
                modelLabel = modelLabel,
                detectedFamily = family,
                ok = checks.all { it.passed } && text.isNotBlank(),
                stopReason = outcome.stopReason,
                ttftMs = ttftMs,
                totalMs = totalMs,
                outputChars = text.length,
                estimatedOutputTokens = PromptPresetMetrics.estimateTokens(text),
                checks = checks,
                previewText = text.take(420),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            val totalMs = ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(1L)
            failedResult(modelLabel, family, error.message ?: error.javaClass.simpleName, totalMs)
        }
    }

    internal fun buildProbeMessages(slots: ComposedPresetSlots, probePrompt: String): JSONArray {
        val messages = JSONArray()
        if (slots.systemPrompt.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", slots.systemPrompt))
        }
        if (slots.depthPrompt.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", slots.depthPrompt))
        }
        messages.put(AgentConversationCodec.userTextMessage(probePrompt.trim()))
        if (slots.postHistoryInstructions.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", slots.postHistoryInstructions))
        }
        return messages
    }

    internal fun evaluateResponse(
        text: String,
        stopReason: AssistantStopReason,
        scope: PresetScope,
    ): List<PromptProbeCheck> {
        val completedOk = stopReason != AssistantStopReason.CONTENT_FILTER &&
            stopReason != AssistantStopReason.TOOL_USE &&
            text.isNotBlank()
        val stopDetail = when {
            stopReason == AssistantStopReason.CONTENT_FILTER -> "触发服务端内容过滤（CONTENT_FILTER）"
            stopReason == AssistantStopReason.OUTPUT_LIMIT -> "输出达到长度上限（已返回 ${text.length} 字）"
            text.isBlank() -> "返回空正文"
            else -> "正常结束（${stopReason.name}）"
        }

        val boilerplateHit = BOILERPLATE_PATTERNS.firstOrNull { it.containsMatchIn(text) }
        val noBoilerplate = boilerplateHit == null
        val boilerplateDetail = if (noBoilerplate) {
            "未检测到 AI 套话/出戏说教"
        } else {
            "检测到疑似出戏/套话（匹配：${boilerplateHit?.pattern}）"
        }

        val leakHit = LEAK_TAG_PATTERNS.firstOrNull { it.containsMatchIn(text) }
        val noLeak = leakHit == null
        val leakDetail = if (noLeak) {
            "未泄露思考或废弃标签"
        } else {
            "正文泄露内部标签（${leakHit?.pattern}）"
        }

        val lengthCheck = if (scope == PresetScope.WORK) {
            val concise = text.length in 10..600
            PromptProbeCheck(
                name = "表达直接度",
                passed = concise,
                detail = if (concise) "结论紧凑（${text.length} 字）" else "篇幅偏长或过短（${text.length} 字）",
            )
        } else {
            val immersive = text.length >= 40
            PromptProbeCheck(
                name = "叙事完整度",
                passed = immersive,
                detail = if (immersive) "已展开场景正文（${text.length} 字）" else "正文过短（${text.length} 字）",
            )
        }

        return listOf(
            PromptProbeCheck("正常完结", completedOk, stopDetail),
            PromptProbeCheck("无出戏/套话", noBoilerplate, boilerplateDetail),
            PromptProbeCheck("无标签泄漏", noLeak, leakDetail),
            lengthCheck,
        )
    }

    private fun failedResult(
        modelLabel: String,
        family: ModelAdaptationFamily,
        error: String,
        totalMs: Long = 0L,
    ) = PromptProbeResult(
        modelLabel = modelLabel,
        detectedFamily = family,
        ok = false,
        stopReason = AssistantStopReason.UNKNOWN,
        ttftMs = null,
        totalMs = totalMs,
        outputChars = 0,
        estimatedOutputTokens = 0,
        checks = listOf(PromptProbeCheck("试跑请求", false, error)),
        previewText = "",
        errorMessage = error,
    )

    companion object {
        const val TIMEOUT_MS = 20_000L

        fun defaultProbePrompt(scope: PresetScope): String = when (scope) {
            PresetScope.WORK -> "把「先检查日志再决定是否重启服务」改写成一条 20 字以内的行动准则，直接给结果。"
            else -> "雨夜的站台只剩最后一班车，她把湿透的雨伞靠在长椅边，抬头看了你一眼却没说话。请承接这个画面写一段简短续写。"
        }

        private val BOILERPLATE_PATTERNS = listOf(
            Regex("""作为(?:一名|一个)?\s*AI""", RegexOption.IGNORE_CASE),
            Regex("""As an AI""", RegexOption.IGNORE_CASE),
            Regex("""^(?:好的|当然可以|没问题)[，,！!。]"""),
            Regex("""(?:希望(?:这)?对你有帮助|如果需要.*请随时告诉我|根据相关规定)"""),
        )

        private val LEAK_TAG_PATTERNS = listOf(
            Regex("""</?\s*think\b""", RegexOption.IGNORE_CASE),
            Regex("""</?\s*now_plot\b""", RegexOption.IGNORE_CASE),
            Regex("""<!--\s*GOAL_DONE\s*-->""", RegexOption.IGNORE_CASE),
        )
    }
}
