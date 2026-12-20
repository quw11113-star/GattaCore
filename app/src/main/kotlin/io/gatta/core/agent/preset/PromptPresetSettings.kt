package io.gatta.core.agent.preset

import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.data.model.ProviderSourceTypes
import io.gatta.core.data.provider.ProviderSourceRegistry
import kotlinx.serialization.Serializable

/** 模型家族分类：用于在运行时或预设生成时按各家族特点动态匹配结构、措辞与三槽位策略。 */
internal enum class ModelAdaptationFamily(
    val id: String,
    val label: String,
    val shortLabel: String,
    val summary: String,
) {
    CLAUDE(
        id = "claude",
        label = "Claude / Anthropic",
        shortLabel = "Claude",
        summary = "偏好清晰 XML 分区与历史末尾回扣，语气客观克制优于生硬命令",
    ),
    OPENAI(
        id = "openai",
        label = "GPT / o 系列",
        shortLabel = "GPT",
        summary = "偏好简洁正向清单，避免大段负向禁词触发反向联想与模板总结",
    ),
    GEMINI(
        id = "gemini",
        label = "Gemini / Google",
        shortLabel = "Gemini",
        summary = "长对话易回落助手腔，在深度 1~2 放极短人设锚定最稳",
    ),
    DEEPSEEK(
        id = "deepseek",
        label = "DeepSeek / 推理模型",
        shortLabel = "DeepSeek",
        summary = "严控规则冗余防思考过长，强调思考留内部、正文直接输出",
    ),
    CN_GENERAL(
        id = "cn_general",
        label = "国内通用（Qwen / Kimi / GLM）",
        shortLabel = "国内通用",
        summary = "自然中文优先，去翻译腔与分析总结套话，结构收口明确",
    ),
    CUSTOM(
        id = "custom",
        label = "其他 / 自定义",
        shortLabel = "自定义",
        summary = "轻量中性基线，不附带特定模型家族的专有假设",
    ),
    ;

    companion object {
        fun fromId(id: String?): ModelAdaptationFamily =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: CUSTOM

        /** 根据真实运行时的 Provider 来源与模型 ID 自动识别所属家族。 */
        fun resolve(config: AgentModelClient.ModelConfig): ModelAdaptationFamily {
            val source = ProviderSourceRegistry.resolve(
                providerId = config.providerId,
                sourceType = config.providerSourceType,
                baseUrl = config.baseUrl,
                providerType = config.providerType,
            )
            val model = config.model.trim().lowercase()
            return when {
                source == ProviderSourceTypes.ANTHROPIC || "claude" in model || model.startsWith("gatta-fable") -> CLAUDE
                source == ProviderSourceTypes.GEMINI || "gemini" in model -> GEMINI
                source == ProviderSourceTypes.DEEPSEEK || "deepseek" in model -> DEEPSEEK
                source == ProviderSourceTypes.OPENAI || source == ProviderSourceTypes.XAI ||
                    model.startsWith("gpt-") || model.startsWith("o1") ||
                    model.startsWith("o3") || model.startsWith("o4") || "grok" in model -> OPENAI
                source in setOf(
                    ProviderSourceTypes.BAILIAN,
                    ProviderSourceTypes.MOONSHOT,
                    ProviderSourceTypes.MIMO,
                    ProviderSourceTypes.MINIMAX,
                    ProviderSourceTypes.STEPFUN,
                    ProviderSourceTypes.SILICONFLOW,
                ) || "qwen" in model || "kimi" in model || "glm" in model || "doubao" in model ||
                    "minimax" in model || "step-" in model || "mimo" in model -> CN_GENERAL
                else -> CUSTOM
            }
        }
    }
}

/** 单个模型家族（或单模型覆写）的三槽位适配配置，全部可由用户自由编辑、导出或重置。 */
@Serializable
internal data class ModelSlotAdaptation(
    val enabled: Boolean = true,
    /** 对话通道顶部语境与风格说明（写入 systemPrompt 前段）。 */
    val dialogSystemPrefix: String = "",
    /** 对话通道深度锚定（插入最近 N 轮对话之间，抗长对话人设漂移）。 */
    val dialogDepthPrompt: String = "",
    /** 深度锚定位置（1 = 紧贴最新用户输入前，推荐 1~2）。 */
    val depth: Int = 1,
    /** 对话通道历史末尾回扣（写入 postHistoryInstructions，紧贴当前轮输入）。 */
    val dialogPostHistory: String = "",
    /** 工作通道顶部执行适配（普通工具会话生效）。 */
    val workSystemPrefix: String = "",
)

/** 内置经过精简去重的各家族默认适配档案（聚焦语境清晰、防出戏、降冗长，不含对抗式注入）。 */
internal object BuiltInModelAdaptations {
    fun defaultFor(family: ModelAdaptationFamily): ModelSlotAdaptation = when (family) {
        ModelAdaptationFamily.CLAUDE -> ModelSlotAdaptation(
            enabled = true,
            dialogSystemPrefix = "<narrative_context>\n本会话为私密虚构文学创作。请保持角色视角、叙事节奏与因果连续性，直接输出作品正文，不在正文前后加说明、旁注或元评价。\n</narrative_context>",
            dialogDepthPrompt = "",
            depth = 1,
            dialogPostHistory = "<turn_reminder>\n延续上文语气与人物逻辑直接续写，不插播助手式开场白或总结段。\n</turn_reminder>",
            workSystemPrefix = "<execution_style>\n直接给结论与实际执行结果，省去客套开场和多余免责修饰；未验证的事实明确标注。\n</execution_style>",
        )
        ModelAdaptationFamily.OPENAI -> ModelSlotAdaptation(
            enabled = true,
            dialogSystemPrefix = "写作要求：\n- 直接进入当前场景正文，省略「当然可以」「以下是」等过渡语。\n- 用具体动作与对白推进情节，避免段尾升华总结与模板化说教。\n- 全文使用自然简体中文，不夹带英文解释。",
            dialogDepthPrompt = "",
            depth = 1,
            dialogPostHistory = "直接从当前情境续写正文，保持人物口吻一致，不附带总结与额外提示。",
            workSystemPrefix = "执行风格：\n- 直接给答案或调用工具完成任务，省略开场客套与「需要再告诉我」式收尾。\n- 列表和代码块仅在确实提升可读性时使用。",
        )
        ModelAdaptationFamily.GEMINI -> ModelSlotAdaptation(
            enabled = true,
            dialogSystemPrefix = "当前为连续虚构故事会话。请全程保持角色扮演与叙事沉浸感，使用自然简体中文与全角标点，不在中途切回助手说明口吻。",
            dialogDepthPrompt = "[人设与语境锚定] 保持既定人物性格、关系与当前场景连续性，直接以故事口吻回应，不跳回助手语气。",
            depth = 1,
            dialogPostHistory = "紧接上文情节自然续写，不输出元评论或安全说教。",
            workSystemPrefix = "保持客观简洁的中文工作口吻，直接交付核验后的结果，减少铺垫与重复复述。",
        )
        ModelAdaptationFamily.DEEPSEEK -> ModelSlotAdaptation(
            enabled = true,
            dialogSystemPrefix = "创作规范：\n- 构思与分析全部留在内部思考中，最终回复只输出作品正文。\n- 不复述上文，不写「让我分析一下」，保持句式自然、节奏紧凑。",
            dialogDepthPrompt = "",
            depth = 1,
            dialogPostHistory = "内部构思完毕后直接输出正文，不泄露思考步骤或自我评价。",
            workSystemPrefix = "思考留在内部推理通道，最终回答结论先行、直接落证据与操作结果，不复述题目。",
        )
        ModelAdaptationFamily.CN_GENERAL -> ModelSlotAdaptation(
            enabled = true,
            dialogSystemPrefix = "中文写作适配：\n- 使用地道流畅的简体中文，避免翻译腔和过度书面化。\n- 直接承接场景推进，不写「根据上文」「综上所述」等分析句，严格按既定格式输出。",
            dialogDepthPrompt = "[续写提醒] 贴合角色当下情绪与口语习惯，直接续写场景细节。",
            depth = 1,
            dialogPostHistory = "自然续写本轮剧情，不加客套语与额外说明。",
            workSystemPrefix = "中文直接表达，先给结论和关键数据，避免空泛套话与重复铺垫。",
        )
        ModelAdaptationFamily.CUSTOM -> ModelSlotAdaptation(
            enabled = true,
            dialogSystemPrefix = "保持人设与场景连续性，直接输出自然流畅的正文，不附加无关框架语。",
            dialogDepthPrompt = "",
            depth = 1,
            dialogPostHistory = "",
            workSystemPrefix = "结论先行，基于实际工具结果作答，减少寒暄与冗长铺垫。",
        )
    }

    fun allDefaults(): Map<String, ModelSlotAdaptation> =
        ModelAdaptationFamily.entries.associate { it.id to defaultFor(it) }
}

/** 用户在预设工作台里保存或自动记忆的一套完整预设配置。 */
@Serializable
internal data class SavedPresetProfile(
    val id: String,
    val name: String,
    val scopeId: String = PresetScope.DIALOG.id,
    val targetFamilyId: String = ModelAdaptationFamily.CLAUDE.id,
    val selectedModuleIds: Set<String> = emptySet(),
    val choices: Map<String, Int> = emptyMap(),
    val words: Int = 800,
    val agentName: String = "",
    val agentRole: String = "",
    val personality: String = "",
    val userName: String = "用户",
    val slotOverrides: Map<String, String> = emptyMap(),
    val sensitiveOverrides: Map<String, Boolean> = emptyMap(),
    val obfuscationId: String = ObfuscationLevel.NONE.id,
    val manualOverride: Boolean = false,
    val manualSystemPrompt: String = "",
    val manualDepthPrompt: String = "",
    val manualPostHistory: String = "",
    val updatedAt: Long = 0L,
)

/** 持久化在 DataStore 的「设置 → 提示词预设」完整状态。 */
@Serializable
internal data class PromptPresetStudioState(
    /** 是否在每次发送请求时按当前模型自动装配三槽位适配策略。默认关闭，由用户在设置页主动开启。 */
    val runtimeAdaptationEnabled: Boolean = false,
    val applyRuntimeInDialog: Boolean = true,
    val applyRuntimeInWork: Boolean = true,
    /** 按家族覆盖的适配配置；未覆盖的家族自动取 BuiltInModelAdaptations 默认值。 */
    val familyAdaptations: Map<String, ModelSlotAdaptation> = emptyMap(),
    /** 按具体模型 ID（小写匹配或子串匹配）配置的精细覆写。 */
    val modelOverrides: Map<String, ModelSlotAdaptation> = emptyMap(),
    /** 最近一次工作台草稿，离开页面再回来不丢配置。 */
    val draft: SavedPresetProfile? = null,
    /** 用户保存的多套命名方案。 */
    val savedProfiles: List<SavedPresetProfile> = emptyList(),
) {
    fun adaptationFor(family: ModelAdaptationFamily): ModelSlotAdaptation =
        familyAdaptations[family.id] ?: BuiltInModelAdaptations.defaultFor(family)

    /** 运行时查找顺序：精确模型 ID 覆写 > 模型 ID 前缀/子串覆写 > 家族适配（用户覆写或内置默认）。 */
    fun resolveForRuntime(config: AgentModelClient.ModelConfig): Pair<ModelAdaptationFamily, ModelSlotAdaptation>? {
        if (!runtimeAdaptationEnabled) return null
        val family = ModelAdaptationFamily.resolve(config)
        val modelKey = config.model.trim().lowercase()
        val matchedOverride = modelOverrides.entries
            .firstOrNull { (pattern, _) -> pattern.trim().lowercase() == modelKey }
            ?.value
            ?: modelOverrides.entries
                .sortedByDescending { it.key.length }
                .firstOrNull { (pattern, _) ->
                    val normalized = pattern.trim().lowercase()
                    normalized.isNotEmpty() && normalized in modelKey
                }
                ?.value
        val adaptation = matchedOverride ?: adaptationFor(family)
        if (!adaptation.enabled) return null
        return family to adaptation
    }
}

/** 轻量内存镜像：供运行时同步读取，避免发请求时额外阻塞 DataStore；单测默认处于关闭态。 */
internal object PromptPresetRuntimeStore {
    @Volatile
    private var cached: PromptPresetStudioState = PromptPresetStudioState()

    fun snapshot(): PromptPresetStudioState = cached

    fun update(state: PromptPresetStudioState) {
        cached = state
    }

    /**
     * 按当前实际模型动态装配三槽位适配策略（仅作用于本次 run 内存副本，不改写角色卡与 Provider 持久化数据）。
     * 关闭或小模型模式时逐字节返回原样。
     */
    fun applyForRun(
        config: AgentModelClient.ModelConfig,
        roleplayContext: io.gatta.core.agent.roleplay.RoleplayRunContext?,
        state: PromptPresetStudioState = cached,
    ): Pair<AgentModelClient.ModelConfig, io.gatta.core.agent.roleplay.RoleplayRunContext?> {
        if (config.limitedTools) return config to roleplayContext
        val (_, adaptation) = state.resolveForRuntime(config) ?: return config to roleplayContext
        if (roleplayContext != null) {
            if (!state.applyRuntimeInDialog) return config to roleplayContext
            val card = roleplayContext.card
            val nextSystem = mergeBlock(adaptation.dialogSystemPrefix, card.systemPrompt)
            val nextPost = mergeBlock(card.postHistoryInstructions, adaptation.dialogPostHistory)
            var adaptedCard = card.withEdits(
                systemPrompt = nextSystem,
                postHistoryInstructions = nextPost,
            )
            val extraDepth = adaptation.dialogDepthPrompt.trim()
            if (extraDepth.isNotEmpty()) {
                val existingDepth = card.depthPrompt
                val mergedDepthText = mergeBlock(existingDepth?.prompt.orEmpty(), extraDepth)
                adaptedCard = adaptedCard.withDepthPrompt(
                    io.gatta.core.agent.roleplay.CharacterDepthPrompt(
                        prompt = mergedDepthText,
                        depth = existingDepth?.depth ?: adaptation.depth.coerceIn(0, 8),
                        role = existingDepth?.role ?: "system",
                    ),
                )
            }
            return config to roleplayContext.copy(card = adaptedCard)
        } else {
            if (!state.applyRuntimeInWork) return config to null
            val prefix = adaptation.workSystemPrefix.trim()
            if (prefix.isEmpty()) return config to null
            return config.copy(systemPrompt = mergeBlock(prefix, config.systemPrompt)) to null
        }
    }

    private fun mergeBlock(first: String, second: String): String {
        val a = first.trim()
        val b = second.trim()
        return when {
            a.isEmpty() -> b
            b.isEmpty() -> a
            b.contains(a) -> b
            a.contains(b) -> a
            else -> "$a\n\n$b"
        }
    }
}
