package io.gatta.core.agent.model

import io.gatta.core.agent.runtime.AgentEvent
import io.gatta.core.agent.runtime.AgentRunController
import io.gatta.core.data.model.ProviderTypes
import org.json.JSONArray

/** 管理可替换的模型上下文；持久快照先提交，运行 transcript 始终追加。 */
internal class AgentContextSession(
    private val config: AgentModelClient.ModelConfig,
    private val messages: JSONArray,
    private val systemCount: Int,
    private val operationId: String,
    private val provider: AgentProviderClient,
    private val runController: AgentRunController,
    private val sensitiveIds: () -> Set<String>,
    private val onEvent: (AgentEvent) -> Unit,
    private val onContextSnapshot: (AgentContextSnapshot) -> Unit,
    private val transcriptSize: () -> Int = { 0 },
    private val roleplay: Boolean = false,
    private val pinnedState: PinnedWorkingState? = null,
) {
    private val contextWindow = config.knownContextWindow
    /** 该模型实测溢出过的体积；没有记录时为 null，表示没有额外约束。 */
    @Volatile
    private var learnedCeiling: Int? = AgentContextWindowLearner.ceilingFor(config)
    /**
     * 服务端未声明窗口时的保守回退值。
     *
     * 窗口未知不等于可以无限增长：旧实现遇到 null 直接关闭自动压缩，
     * 结果上下文能涨到超窗仍不触发。回退值只用于触发阈值判断，
     * 不影响请求参数，也不会让模型拒绝本来合法的请求。
     */
    private val trustedContextWindow: Int = contextWindow?.let { declared ->
        // 模型目录会给识别不出的模型填一个很大的默认窗口，中转站也不会纠正；
        // 实测这类端点往往在六七十万就开始拒绝。声明达到 1M 的 OpenAI 兼容端点
        // 先按保守上限触发，真正的上限交给 learnedCeiling 在第一次溢出后校准。
        if (declared >= UNVERIFIED_LARGE_WINDOW &&
            config.providerType == ProviderTypes.OPENAI_COMPATIBLE
        ) {
            UNVERIFIED_LARGE_WINDOW_CAP
        } else {
            declared
        }
    } ?: FALLBACK_CONTEXT_WINDOW
    val effectiveContextWindow: Int
        get() = minOf(trustedContextWindow, learnedCeiling ?: Int.MAX_VALUE)
    private var inputTokens: Int? = null
    private var compacted = false
    private var lastOverflowCompactedLength = -1
    private var consumedSupplementCount = 0
    private var consumedUserTurns = (systemCount until messages.length()).sumOf {
        val message = messages.getJSONObject(it)
        message.optInt("_gatta_compacted_users") + if (message.optString("role") == "user") 1 else 0
    }
    private var committedSnapshot: AgentContextSnapshot? = null

    fun snapshot(): AgentContextSnapshot? = committedSnapshot

    fun observeInputTokens(tokens: Int?) {
        inputTokens = tokens?.takeIf { it >= 0 }
    }

    /**
     * 服务端明确拒绝了本次请求的体积。
     *
     * 声明窗口不可信时，这是唯一能拿到的实测上限：记下来，同模型下次
     * 在溢出前就压缩，而不是再撞一次 400 把整段历史报废。
     */
    fun recordOverflow(schemaTokens: Int = 0) {
        val observed = AgentContextBudget.estimate(messages, systemCount)
        if (observed > 0) {
            val reserve = AgentContextBudget.providerReserve(config.providerInputReserveTokens, trustedContextWindow)
            val totalObserved = AgentContextBudget.sum(observed, schemaTokens, reserve)
            learnedCeiling = learnedCeiling?.let { minOf(it, totalObserved) } ?: totalObserved
            AgentContextWindowLearner.record(config, observed)
        }
    }

    fun userAppended() {
        consumedUserTurns++
        consumedSupplementCount++
    }

    private fun publishSnapshot(candidate: JSONArray = messages) {
        if (!compacted) return
        val snapshot = createSnapshot(candidate)
        onContextSnapshot(snapshot)
        committedSnapshot = snapshot
    }

    private fun createSnapshot(candidate: JSONArray): AgentContextSnapshot {
        val history = durableHistory(candidate)
        return AgentContextSnapshot(
            operationId = operationId,
            messages = history,
            coveredUserTurns = history.sumOf { it.compactedUserTurns },
            consumedUserTurns = consumedUserTurns,
            consumedSupplementCount = consumedSupplementCount,
            consumedTranscriptMessages = transcriptSize(),
        )
    }

    /** 自动压缩遇到软失败后，体积涨过这个值才再试，避免每一轮都重复尝试。 */
    private var autoRetryAbove = 0

    fun compact(force: Boolean = false, final: Boolean = false, schemaTokens: Int = 0, requestMessages: JSONArray = messages): Boolean {
        // usage 只代表服务端记账口径；本地估算兜住中转站漏报的缓存与工具结果。
        val reserve = AgentContextBudget.providerReserve(config.providerInputReserveTokens, effectiveContextWindow)
        // 上一轮服务端 usage 已可能含 schema 与注入，不叠加，避免重复计算。
        val before = AgentContextBudget.requestEstimate(requestMessages, schemaTokens, reserve, inputTokens)
        if (SignedToolContext.hasPendingResponse(messages)) {
            if (force) {
                throw SignedToolContext.compactionFailure(messages)
            }
            return false
        }
        if (!force && (!config.autoCompactionEnabled ||
                (final && lastOverflowCompactedLength >= 0 && messages.length() <= lastOverflowCompactedLength + 1) ||
                before < effectiveContextWindow * TRIGGER_RATIO ||
                before < autoRetryAbove)
        ) {
            try {
                publishSnapshot()
            } catch (failure: Exception) {
                runController.throwIfCancelled()
                if (!final) throw failure
                committedSnapshot = createSnapshot(messages)
                onEvent(AgentEvent.ContextCompaction(operationId, "failed", before,
                    reasonCode = "CONTEXT_CHECKPOINT_FAILED"))
            }
            return false
        }
        val fixedCost = AgentContextBudget.sum(
            AgentContextBudget.estimate(requestMessages) - AgentContextBudget.estimate(messages, systemCount),
            schemaTokens, reserve,
        ).coerceAtLeast(0)
        val historyWindow = (effectiveContextWindow - fixedCost).coerceAtLeast(1)
        val mode = if (force) AgentContextCompactor.Mode.MANUAL else AgentContextCompactor.Mode.AUTO
        val done = runCompaction(before, mode, historyWindow, force, final, swallowAll = false)
        if (!done && !force) autoRetryAbove = AgentContextBudget.sum(before, before / 10)
        return done
    }

    /**
     * 服务端已明确拒绝本次体积：本地压缩一次，成功返回 true，调用方可重发。
     * 任何失败都只返回 false，由调用方抛出原始的溢出错误；不改动 messages 与快照。
     */
    fun compactAfterOverflow(): Boolean {
        if (SignedToolContext.hasPendingResponse(messages)) return false
        val before = AgentContextBudget.estimate(messages, systemCount)
        // 真实上限一定低于当前体积：以当前体积为窗口收紧，而不是相信可能偏大的声明窗口。
        val window = minOf(effectiveContextWindow, before).coerceAtLeast(1)
        val done = runCompaction(before, AgentContextCompactor.Mode.OVERFLOW, window,
            force = false, final = false, swallowAll = true)
        if (done) lastOverflowCompactedLength = messages.length()
        return done
    }

    private fun runCompaction(
        before: Int,
        mode: AgentContextCompactor.Mode,
        window: Int,
        force: Boolean,
        final: Boolean,
        swallowAll: Boolean,
    ): Boolean {
        val operation = java.util.UUID.randomUUID().toString()
        onEvent(AgentEvent.ContextCompaction(operation, AgentEvent.ContextCompaction.PHASE_STARTED, before))
        try {
            val compactor = AgentContextCompactor(config, provider, runController, roleplay = roleplay)
            val candidate = compactor.compact(
                messages, systemCount, sensitiveIds(), contextWindow = window, mode = mode,
                pinnedState = pinnedState,
            )
            runController.throwIfCancelled()
            val wasCompacted = compacted
            compacted = true
            try {
                publishSnapshot(candidate)
            } catch (failure: Exception) {
                compacted = wasCompacted
                throw failure
            }
            while (messages.length() > 0) messages.remove(messages.length() - 1)
            for (index in 0 until candidate.length()) messages.put(candidate.getJSONObject(index))
            inputTokens = null
            autoRetryAbove = 0
            onEvent(AgentEvent.ContextCompaction(operation, AgentEvent.ContextCompaction.PHASE_COMPLETED, before,
                tokensAfter = AgentContextBudget.estimate(messages, systemCount),
                reasonCode = if (compactor.refinedByModel) "MODEL_REFINED" else "LOCAL_DIGEST"))
            return true
        } catch (failure: Exception) {
            runController.throwIfCancelled()
            onEvent(AgentEvent.ContextCompaction(operation, "failed", before,
                reasonCode = (failure as? AgentModelFailure)?.code ?: "CONTEXT_SUMMARY_FAILED"))
            if (swallowAll) return false
            // 手动压缩必须让用户看到失败；自动压缩只在“无法继续压缩”这类软失败上放行，
            // 请求照常发出，真超窗时再由溢出补救接手。
            val soft = failure is AgentModelFailure && failure.code in SOFT_FAILURES
            if (force || (!final && !soft)) throw failure
            // 已完成的回答仍成功交付；完整快照随终态 outbox 保存，不依赖先前检查点写入成功。
            if (final) committedSnapshot = createSnapshot(messages)
            return false
        }
    }

    private fun durableHistory(source: JSONArray): List<AgentModelClient.ConversationMessage> {
        val durable = JSONArray()
        for (index in systemCount until source.length()) {
            val message = source.getJSONObject(index)
            if (!message.optBoolean("_gatta_observation")) durable.put(message)
        }
        return AgentConversationCodec.transcript(durable, 0, sensitiveIds())
    }

    private companion object {
        const val TRIGGER_RATIO = 0.85

        /** 不影响继续对话的压缩失败：自动压缩遇到时放行，不中断本轮请求。 */
        val SOFT_FAILURES = setOf(
            "CONTEXT_NOT_COMPACTABLE", "CONTEXT_NO_REDUCTION", "CONTEXT_SUMMARY_INVALID",
        )
        /**
         * 窗口未知时的回退值。
         *
         * 取 200K 而不是 1M：宁可早一点压缩，也不要放任上下文涨到超窗后
         * 手动压缩必然失败，那一次请求本身就按真实体积计费。
         */
        const val FALLBACK_CONTEXT_WINDOW = 200_000

        /** 达到这个量级的声明窗口视为目录猜测值，不再直接采信。 */
        const val UNVERIFIED_LARGE_WINDOW = 1_000_000

        /**
         * 未验证的大窗口先按此值触发压缩。
         *
         * 取 600K 是因为实测该端点在 646K 前后开始拒绝：留出余量后仍能在溢出前
         * 压缩，又不会把正常长会话压得过早。溢出一次后由学习值接管。
         */
        const val UNVERIFIED_LARGE_WINDOW_CAP = 600_000
    }
}
