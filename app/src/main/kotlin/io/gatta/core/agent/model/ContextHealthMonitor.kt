package io.gatta.core.agent.model

/**
 * 上下文健康度监测器：
 * 在现有的 85% 原地压缩防线之前，提前发现「上下文偏长」或「多次连续试错」，
 * 通过 Prompt-Cache 安全的尾部软提醒引导模型主动调用 handoff_session 切入干净新会话。
 */
internal class ContextHealthMonitor(
    private val enabled: Boolean,
    private val effectiveContextWindow: Int,
    private val clearTokensOverride: Int = 0,
    private val currentDepth: Int = 0,
    private val maxAutoDepth: Int = 3,
    private val cooldownRounds: Int = DEFAULT_COOLDOWN_ROUNDS,
) {
    private var lastHintRound: Int = -cooldownRounds
    private var failureStreak: Int = 0

    fun resolveClearThreshold(): Int {
        val window = effectiveContextWindow.coerceAtLeast(1)
        return if (clearTokensOverride > 0) {
            minOf(clearTokensOverride, (window * 0.70).toInt().coerceAtLeast(16_000))
        } else {
            minOf((window * 0.45).toInt(), 100_000).coerceAtLeast(24_000)
        }
    }

    fun recordBatchOutcome(failedCount: Int, totalCount: Int) {
        if (totalCount <= 0) return
        if (failedCount > 0) {
            failureStreak += 1
        } else {
            failureStreak = 0
        }
    }

    fun evaluateHint(round: Int, estimatedTokens: Int): String? {
        if (!enabled) return null
        if (currentDepth >= maxAutoDepth) return null
        if (round - lastHintRound < cooldownRounds) return null

        val threshold = resolveClearThreshold()
        val reason = when {
            round >= 2 && estimatedTokens >= threshold ->
                "当前估算上下文约 ${estimatedTokens} tokens，已超过清晰区水位（${threshold} tokens）。"
            round >= 12 && failureStreak >= 4 ->
                "当前已进行 $round 轮且连续 $failureStreak 个工具批次出现失败，上下文可能开始混杂噪声。"
            else -> return null
        }
        lastHintRound = round
        return "$reason 建议先收尾当前原子步骤（避免留下改一半的文件），然后调用 handoff_session 整理结构化交接单（含原始目标、已完成项、排除的死胡同和下一步行动），切换到全新的干净会话继续推进。"
    }

    companion object {
        const val DEFAULT_COOLDOWN_ROUNDS = 6
    }
}
