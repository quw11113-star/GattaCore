package io.gatta.core.agent.model

import io.gatta.core.config.Prefs

/**
 * 记录每个模型实测到的上下文上限。
 *
 * 模型目录里的窗口值可能来自静态猜测（例如给一批未知模型统一写 1M），
 * 中转站又不会主动纠正，于是「声明的窗口」可以远大于「实际能收的体积」，
 * 压缩阈值永远达不到，会话一路涨到服务端拒绝为止。
 *
 * 一次真实的 CONTEXT_OVERFLOW 是唯一可信的证据：记下当时的体积，同模型
 * 下次按它提前压缩。只下调不上调，用户仍可在模型设置里手动改窗口。
 */
internal object AgentContextWindowLearner {

    /** 已学习的上限；从未溢出过时返回 null，表示没有额外约束。 */
    fun ceilingFor(config: AgentModelClient.ModelConfig): Int? {
        val preferences = Prefs.localAgentPreferences() ?: return null
        return runCatching { preferences.getInt(key(config), 0) }
            .getOrDefault(0)
            .takeIf { it > 0 }
    }

    /** 记录一次溢出。同一模型多次溢出取更小的值。 */
    fun record(config: AgentModelClient.ModelConfig, observedTokens: Int) {
        if (observedTokens <= 0) return
        val preferences = Prefs.localAgentPreferences() ?: return
        val storageKey = key(config)
        val previous = runCatching { preferences.getInt(storageKey, 0) }.getOrDefault(0)
        val ceiling = if (previous > 0) minOf(previous, observedTokens) else observedTokens
        runCatching { preferences.edit().putInt(storageKey, ceiling).apply() }
    }

    private fun key(config: AgentModelClient.ModelConfig): String =
        KEY_PREFIX + Integer.toHexString("${config.providerId}\u0000${config.model}".hashCode())

    private const val KEY_PREFIX = "agent_context_ceiling_"
}
