package io.gatta.core.data.model

import kotlinx.serialization.Serializable

/**
 * 单个 Subagent Profile 的模型覆盖设置。
 *
 * 两个字段都为空表示"该 Profile 完全走全局默认"。
 */
@Serializable
internal data class SubagentProfileModel(
    val modelId: String? = null,
    val reasoningEffort: String? = null,
) {
    val resolvedReasoningEffort: ReasoningEffort?
        get() = ReasoningEffort.fromWireValue(reasoningEffort)

    val isEmpty: Boolean
        get() = modelId.isNullOrBlank() && reasoningEffort.isNullOrBlank()
}

/**
 * Subagent 模型与思考配置。
 *
 * 三层解析，前一层为空就往下一层落：
 *   1. [perProfile] 里该 Profile 自己的设置
 *   2. 本对象顶层的 [modelId] / [reasoningEffort]（全局默认）
 *   3. 主 Agent 当前生效的模型
 *
 * [modelId] 为空表示跟随主 Agent；指定具体 Model.id 且对应服务商与模型仍启用时优先生效。
 *
 * `perProfile` 的键是 Profile 名（小写，如 `explore` / `coder` / `plan` / 自定义名）。
 * 加这个字段时旧数据只有 modelId + reasoningEffort，
 * kotlinx.serialization 会用默认空 map 补齐，无需迁移。
 */
@Serializable
internal data class SubagentSettings(
    val modelId: String? = null,
    val reasoningEffort: String? = null,
    val perProfile: Map<String, SubagentProfileModel> = emptyMap(),
) {
    val resolvedReasoningEffort: ReasoningEffort?
        get() = ReasoningEffort.fromWireValue(reasoningEffort)

    /** 取某个 Profile 自己的设置；没有就返回空对象。 */
    fun overrideFor(profileName: String?): SubagentProfileModel? {
        val key = profileName?.trim()?.lowercase().orEmpty()
        if (key.isEmpty()) return null
        return perProfile[key]?.takeUnless { it.isEmpty }
    }

    /**
     * 实际生效的模型 id：Profile 自己指定 > 全局默认 > null（跟随主 Agent）。
     */
    fun modelIdFor(profileName: String?): String? =
        overrideFor(profileName)?.modelId?.takeIf { it.isNotBlank() }
            ?: modelId?.takeIf { it.isNotBlank() }

    /**
     * 实际生效的思考强度：Profile 自己指定 > 全局默认 > null（跟随模型）。
     */
    fun reasoningEffortFor(profileName: String?): ReasoningEffort? =
        overrideFor(profileName)?.resolvedReasoningEffort ?: resolvedReasoningEffort

    /** 写回某个 Profile 的设置；传空对象等于删掉这条。 */
    fun withProfileOverride(
        profileName: String,
        override: SubagentProfileModel,
    ): SubagentSettings {
        val key = profileName.trim().lowercase()
        if (key.isEmpty()) return this
        val next = perProfile.toMutableMap()
        if (override.isEmpty) next.remove(key) else next[key] = override
        return copy(perProfile = next)
    }
}
