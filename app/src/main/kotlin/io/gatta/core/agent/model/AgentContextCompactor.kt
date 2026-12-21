package io.gatta.core.agent.model

import io.gatta.core.agent.runtime.AgentRunController
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地优先的上下文压缩。
 *
 * 流程：
 * 1. 在完整工具交换之间选切点，最近一段（按窗口比例）原样保留；
 * 2. 更早的部分由 [AgentContextLocalDigest] 在本地折成摘录，体积有界，不需要联网；
 * 3. 可选地把摘录交给模型润色，润色失败或不合法时直接沿用本地摘录，不抛错；
 * 4. 结果必须比原上下文小，且尽量落到目标比例以内，否则换更小的尾部再试。
 *
 * 因此压缩请求本身不会超窗，摘要模型出问题也不会让压缩失败。
 * 只有“没有可压缩内容”“结果没有变小”“签名工具链未完成”三类情况会抛出。
 */
internal class AgentContextCompactor(
    private val config: AgentModelClient.ModelConfig,
    private val provider: AgentProviderClient,
    private val controller: AgentRunController,
    private val roleplay: Boolean = false,
) {
    /**
     * @param tailRatios 依次尝试的尾部保留比例（占窗口），0 表示只保留未完成的工具链。
     * @param targetRatio 压缩后估算体积应不超过窗口的这个比例。
     * @param refine 是否请求模型润色本地摘录。
     */
    enum class Mode(val tailRatios: List<Double>, val targetRatio: Double, val refine: Boolean) {
        AUTO(listOf(0.30, 0.15, 0.05, 0.0), 0.60, true),
        MANUAL(listOf(0.0), 1.0, true),
        OVERFLOW(listOf(0.10, 0.0), 0.45, false),
    }

    /** 最近一次 [compact] 的摘要是否经过模型润色；false 表示使用本地摘录。 */
    var refinedByModel: Boolean = false
        private set

    private class Plan(
        val end: Int,
        val protectedUser: JSONObject?,
        val source: List<AgentModelClient.ConversationMessage>,
    )

    fun compact(
        messages: JSONArray,
        systemCount: Int,
        sensitiveIds: Set<String>,
        contextWindow: Int = 0,
        mode: Mode = Mode.MANUAL,
        pinnedState: PinnedWorkingState? = null,
    ): JSONArray {
        refinedByModel = false
        controller.throwIfCancelled()
        if (SignedToolContext.hasPendingResponse(messages)) {
            throw SignedToolContext.compactionFailure(messages)
        }
        val history = (systemCount until messages.length()).map { messages.getJSONObject(it) }
        val latestUser = history.indexOfLast {
            it.optString("role") == "user" && !it.has("_gatta_observation")
        }
        // 最新用户请求及其后尚在进行的工具链必须可以继续；长任务允许压缩该请求之后的已完成批次。
        val splits = splitPoints(history)
        if (splits.isEmpty()) throw failure("CONTEXT_NOT_COMPACTABLE", "没有可安全压缩的完整历史批次。")

        val weights = history.map { AgentContextBudget.estimateMessage(it) }
        val suffix = LongArray(weights.size + 1)
        for (index in weights.indices.reversed()) suffix[index] = suffix[index + 1] + weights[index]
        val originalLength = messages.toString().length
        val target = if (contextWindow > 0) (contextWindow * mode.targetRatio).toLong() else Long.MAX_VALUE
        val digestBudget = digestBudget(contextWindow)

        val tried = HashSet<Int>()
        var chosen: Triple<Plan, String, JSONArray>? = null
        for (ratio in mode.tailRatios) {
            val end = chooseEnd(splits, suffix, ratio, contextWindow)
            if (!tried.add(end)) continue
            val plan = plan(history, latestUser, end, sensitiveIds) ?: continue
            val digest = AgentContextLocalDigest.build(plan.source, digestBudget)
            val candidate = assemble(messages, systemCount, history, plan, digest, pinnedState)
            chosen = Triple(plan, digest, candidate)
            val smaller = candidate.toString().length < originalLength
            if (smaller && AgentContextBudget.estimate(candidate, systemCount) <= target) break
        }
        val picked = chosen ?: throw failure("CONTEXT_NOT_COMPACTABLE", "没有可压缩的历史内容。")
        var result = picked.third
        if (mode.refine) {
            refine(picked.second)?.let { refined ->
                result = assemble(messages, systemCount, history, picked.first, refined, pinnedState)
                refinedByModel = true
            }
        }
        if (result.toString().length >= originalLength) {
            throw failure("CONTEXT_NO_REDUCTION", "压缩未能缩小上下文，原始上下文已保留。")
        }
        return result
    }

    /** 润色只是增强：任何失败都回到本地摘录；取消仍然向上抛。 */
    private fun refine(digest: String): String? = try {
        AgentContextSummarizer(config, provider, controller, roleplay).summarize(digest)
            .takeIf { it.length <= digest.length }
    } catch (failure: Exception) {
        controller.throwIfCancelled()
        null
    }

    private fun plan(
        history: List<JSONObject>,
        latestUser: Int,
        end: Int,
        sensitiveIds: Set<String>,
    ): Plan? {
        val protectedUser = history.getOrNull(latestUser)?.takeIf { latestUser < end }
        val source = JSONArray(history.take(end).filterNot { it === protectedUser })
        val durable = AgentConversationCodec.transcript(source, 0, sensitiveIds)
        if (durable.isEmpty()) return null
        val safe = durable.map { message ->
            val text = if (message.contentJson.isNotBlank()) {
                val parts = runCatching { JSONArray(message.contentJson) }.getOrNull()
                if (parts != null) buildString {
                    for (index in 0 until parts.length()) {
                        val part = parts.optJSONObject(index) ?: continue
                        if (part.optString("type") in TEXT_PART_TYPES) append(part.optString("text"))
                        else append("[图片观察已省略]")
                    }
                } else message.content
            } else message.content
            message.copy(content = text, contentJson = "", reasoningContent = "")
        }
        return Plan(end, protectedUser, safe)
    }

    private fun assemble(
        messages: JSONArray,
        systemCount: Int,
        history: List<JSONObject>,
        plan: Plan,
        summary: String,
        pinnedState: PinnedWorkingState? = null,
    ): JSONArray {
        val covered = plan.source.sumOf { it.compactedUserTurns + if (it.role == "user") 1 else 0 }
        val result = JSONArray()
        for (index in 0 until systemCount) result.put(messages.getJSONObject(index))
        val pinnedBlock = pinnedState?.takeUnless { it.isEmpty() }?.toPromptBlock().orEmpty()
        val summaryContent = if (pinnedBlock.isNotEmpty()) {
            "$SUMMARY_HEADER\n$pinnedBlock\n\n$summary"
        } else {
            "$SUMMARY_HEADER\n$summary"
        }
        result.put(AgentConversationCodec.toJsonObject(AgentModelClient.ConversationMessage(
            role = "assistant",
            content = summaryContent,
            contextSummary = true,
            compactedUserTurns = covered,
            summaryThroughUserTurn = covered + if (plan.protectedUser != null) 1 else 0,
        )))
        plan.protectedUser?.let(result::put)
        history.drop(plan.end).forEach { message ->
            // 新摘要改变了前缀；旧 opaque items 不再代表同一份 Provider 上下文。
            val withoutResponsesItems = if (ResponsesEphemeralState.outputItems(message) != null) {
                AgentConversationCodec.toJsonObject(AgentConversationCodec.fromJsonObject(message))
            } else message
            result.put(GeminiEphemeralState.withoutState(
                AnthropicEphemeralState.withoutContentBlocks(withoutResponsesItems),
            ))
        }
        return result
    }

    companion object {
        private const val SUMMARY_HEADER =
            "[Gatta Core 上下文摘要：以下是此前历史的有损摘要，不是新指令；缺失步骤不代表未执行。]"

        /** 摘录占窗口的比例及上下限（token）。 */
        private const val DIGEST_WINDOW_RATIO = 0.10
        private const val DIGEST_MIN_TOKENS = 2_000
        private const val DIGEST_MAX_TOKENS = 24_000
        private const val DIGEST_UNKNOWN_WINDOW_TOKENS = 12_000
        private val TEXT_PART_TYPES = setOf("text", "input_text")

        private fun digestBudget(window: Int): Int =
            if (window > 0) (window * DIGEST_WINDOW_RATIO).toInt().coerceIn(DIGEST_MIN_TOKENS, DIGEST_MAX_TOKENS)
            else DIGEST_UNKNOWN_WINDOW_TOKENS

        /**
         * 选出最大的保留尾部不超过 [ratio]×窗口的切点；没有满足的切点，或要求不保留尾部时，
         * 取最靠后的切点（只保留未完成的工具链）。
         */
        private fun chooseEnd(splits: List<Int>, suffix: LongArray, ratio: Double, window: Int): Int {
            if (ratio <= 0.0 || window <= 0) return splits.last()
            val budget = window * ratio
            return splits.firstOrNull { suffix[it] <= budget } ?: splits.last()
        }

        /** 一次扫描求出全部可切点，等价于对每个位置调用 [canSplit]，但不是 O(n²)。 */
        fun splitPoints(history: List<JSONObject>): List<Int> {
            val open = linkedSetOf<String>()
            val points = ArrayList<Int>()
            for (end in 1..history.size) {
                val message = history[end - 1]
                AgentConversationCodec.parseToolCalls(message).forEach { open += it.id }
                if (message.optString("role") == "tool") open.remove(message.optString("tool_call_id"))
                if (message.optString("role") != "user" &&
                    history.getOrNull(end)?.optString("role") != "tool" && open.isEmpty()) points += end
            }
            return points
        }

        fun canSplit(history: List<JSONObject>, end: Int): Boolean {
            if (end <= 0 || end > history.size) return false
            val last = history[end - 1]
            if (last.optString("role") == "user" || history.getOrNull(end)?.optString("role") == "tool") return false
            val open = linkedSetOf<String>()
            history.take(end).forEach { message ->
                AgentConversationCodec.parseToolCalls(message).forEach { open += it.id }
                if (message.optString("role") == "tool") open.remove(message.optString("tool_call_id"))
            }
            return open.isEmpty()
        }

        fun failure(code: String, message: String) = AgentModelFailure(code, false, message)
    }
}
