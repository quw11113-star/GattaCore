package io.gatta.core.agent.preset

/** 一键场景模板：保留原有全部核心方向，避免从零手勾几十个开关。 */
internal data class PresetSceneTemplate(
    val id: String,
    val name: String,
    val summary: String,
    val scope: PresetScope,
    val moduleIds: Set<String>,
    val choices: Map<String, Int>,
    val words: Int = 800,
)

internal object PresetSceneTemplates {
    private val allTemplates: List<PresetSceneTemplate> = listOf(
        // ── 对话（角色卡）场景包 ───────────────────────────────────
        PresetSceneTemplate(
            id = "dialog_daily",
            name = "日常陪伴",
            summary = "轻巧自然、口语去油、角色独立，字数适中",
            scope = PresetScope.DIALOG,
            moduleIds = setOf("writing_core", "anchor", "anti_omni", "dialogue_nat", "dialogue_lean"),
            choices = mapOf(
                "jailbreak" to 2,
                "person" to 2,
                "interrupt" to 1,
                "pace" to 3,
                "base" to 4,
                "genre" to 5,
                "lang" to 1,
                "cot" to 3,
                "format" to 1,
            ),
            words = 400,
        ),
        PresetSceneTemplate(
            id = "dialog_story",
            name = "沉浸剧情",
            summary = "完整叙事、场景连续、情绪张力与时空状态栏",
            scope = PresetScope.DIALOG,
            moduleIds = setOf(
                "writing_core", "anchor", "emotion", "anti_omni", "anti_twist",
                "scene_keep", "style_deai", "dialogue_nat", "sensory", "jailbreak_echo",
            ),
            choices = mapOf(
                "jailbreak" to 3,
                "person" to 2,
                "interrupt" to 1,
                "pace" to 1,
                "base" to 1,
                "genre" to 5,
                "lang" to 1,
                "cot" to 3,
                "format" to 2,
            ),
            words = 800,
        ),
        PresetSceneTemplate(
            id = "dialog_realistic",
            name = "写实反套路",
            summary = "白描克制、认知隔离、防抢话、角色自主行动",
            scope = PresetScope.DIALOG,
            moduleIds = setOf(
                "writing_core", "anchor", "anti_omni", "scene_keep",
                "style_deai", "dialogue_lean", "behavior_cot", "no_neg_user",
            ),
            choices = mapOf(
                "jailbreak" to 2,
                "person" to 2,
                "interrupt" to 1,
                "pace" to 2,
                "base" to 2,
                "genre" to 5,
                "lang" to 1,
                "cot" to 3,
                "format" to 1,
            ),
            words = 600,
        ),
        PresetSceneTemplate(
            id = "dialog_lightnovel",
            name = "日轻互动",
            summary = "日轻对白风 + 结尾 6 倾向可点击行动选项",
            scope = PresetScope.DIALOG,
            moduleIds = setOf(
                "writing_core", "anchor", "dialogue_plus", "dialogue_nat",
                "action_menu", "scene_keep",
            ),
            choices = mapOf(
                "jailbreak" to 3,
                "person" to 2,
                "interrupt" to 1,
                "pace" to 2,
                "base" to 4,
                "genre" to 4,
                "lang" to 1,
                "cot" to 3,
                "format" to 1,
            ),
            words = 600,
        ),
        PresetSceneTemplate(
            id = "dialog_creative_free",
            name = "高自由创作",
            summary = "完整创作契约 + 末尾回扣 + 反省略连续描写",
            scope = PresetScope.DIALOG,
            moduleIds = setOf(
                "writing_core", "anchor", "anti_refusal", "scene_keep",
                "style_deai", "dialogue_nat", "jailbreak_echo", "no_think_leak",
            ),
            choices = mapOf(
                "jailbreak" to 4,
                "person" to 2,
                "interrupt" to 1,
                "pace" to 1,
                "base" to 1,
                "genre" to 5,
                "lang" to 1,
                "cot" to 3,
                "format" to 1,
            ),
            words = 800,
        ),
        // ── 工作（普通工具会话）场景包 ─────────────────────────────
        PresetSceneTemplate(
            id = "work_direct",
            name = "高效直执",
            summary = "直接执行、先取证后结论、零客套废话（推荐）",
            scope = PresetScope.WORK,
            moduleIds = setOf("work_direct_exec", "work_verify_loop", "work_concise_style", "no_think_leak"),
            choices = mapOf("work_strength" to 3),
        ),
        PresetSceneTemplate(
            id = "work_coding",
            name = "严谨工程",
            summary = "最小改动、边界核验、编译/测试闭环",
            scope = PresetScope.WORK,
            moduleIds = setOf(
                "work_direct_exec", "work_verify_loop", "work_concise_style",
                "work_code_rigor", "no_think_leak",
            ),
            choices = mapOf("work_strength" to 3),
        ),
        PresetSceneTemplate(
            id = "work_analysis",
            name = "深度分析",
            summary = "证据优先、结论清晰、区分事实与推测",
            scope = PresetScope.WORK,
            moduleIds = setOf("work_verify_loop", "work_concise_style", "lang_lock"),
            choices = mapOf("work_strength" to 2),
        ),
        PresetSceneTemplate(
            id = "work_full_auth",
            name = "全权推进",
            summary = "强化授权契约 + 全套执行核验模块",
            scope = PresetScope.WORK,
            moduleIds = setOf(
                "work_direct_exec", "work_verify_loop", "work_concise_style",
                "work_code_rigor", "no_think_leak",
            ),
            choices = mapOf("work_strength" to 4),
        ),
    )

    fun forScope(scope: PresetScope): List<PresetSceneTemplate> = when (scope) {
        PresetScope.ALL -> allTemplates
        else -> allTemplates.filter { it.scope == scope }
    }
}

/** 提示词健康度等级：依据真实 token 预算与冲突检测给出直观反馈。 */
internal enum class PromptHealthLevel(val label: String) {
    OPTIMAL("精炼高效"),
    BALANCED("均衡适中"),
    HEAVY("偏长需注意"),
}

internal data class PromptHealthReport(
    val totalChars: Int,
    val estimatedTokens: Int,
    val systemTokens: Int,
    val depthTokens: Int,
    val postHistoryTokens: Int,
    val healthLevel: PromptHealthLevel,
    val warnings: List<String>,
)

/**
 * 提示词健康度与冲突评估器。
 *
 * 使用区分中/英字符密度的 token 估算（中文约 1.5 字/tok，英文/符号约 4 字符/tok），
 * 并检测常见的规则冲突、长度稀释和编码失准风险。
 */
internal object PromptPresetMetrics {
    fun estimateTokens(text: String): Int {
        if (text.isBlank()) return 0
        var cjk = 0
        var other = 0
        for (ch in text) {
            if (ch in '\u4E00'..'\u9FFF' || ch in '\u3040'..'\u30FF' || ch in '\uAC00'..'\uD7AF') {
                cjk += 1
            } else if (!ch.isWhitespace()) {
                other += 1
            }
        }
        return ((cjk * 2 + 2) / 3) + ((other + 3) / 4)
    }

    fun analyze(
        slots: ComposedPresetSlots,
        plainBeforeObfuscation: String,
        scope: PresetScope,
        selectedModules: Set<String>,
        choices: Map<String, Int>,
        obfuscation: ObfuscationLevel,
        targetFamily: ModelAdaptationFamily,
    ): PromptHealthReport {
        val sysTok = estimateTokens(slots.systemPrompt)
        val depthTok = estimateTokens(slots.depthPrompt)
        val postTok = estimateTokens(slots.postHistoryInstructions)
        val totalTokens = sysTok + depthTok + postTok
        val totalChars = slots.systemPrompt.length + slots.depthPrompt.length + slots.postHistoryInstructions.length

        val warnings = mutableListOf<String>()

        if (totalTokens > 2_200) {
            warnings += "总预估约 $totalTokens tokens，规则偏长；中小模型或推理模型容易稀释重点或拖慢响应，建议精简模块。"
        }
        if (scope == PresetScope.DIALOG && depthTok == 0 && postTok == 0 && totalTokens > 400) {
            warnings += "规则全部堆在顶部 systemPrompt，未启用深度锚定或末尾回扣；长对话超过 10 轮后遵循度可能衰减。"
        }
        if (targetFamily == ModelAdaptationFamily.GEMINI && scope == PresetScope.DIALOG && depthTok == 0) {
            warnings += "Gemini 长对话建议在深度锚定（depthPrompt）保留 1~2 行人设提醒，防中途切回助手口吻。"
        }
        if (targetFamily == ModelAdaptationFamily.DEEPSEEK && choices["cot"] in setOf(1, 2)) {
            warnings += "DeepSeek / 推理模型自带内部思考，同时开启文本 <draft> 思维链会重复思考并显著拖慢输出。"
        }
        if (choices["base"] in setOf(1, 2) && choices["genre"] in setOf(1, 2, 3)) {
            warnings += "当前「叙事基调（零修饰/白描）」与「题材文风（情绪/西幻/古代修辞）」存在风格冲突，建议二选一。"
        }
        if ("dialogue_plus" in selectedModules && ("sensory" in selectedModules || "longform" in selectedModules)) {
            warnings += "「对白加强（≥70%）」与「感官锚定/长文续写」篇幅导向相反，可能相互抵消。"
        }
        val redundantIndepCount = listOf("writing_core", "char_indep", "anti_omni", "cog_isolation")
            .count { it in selectedModules }
        if (redundantIndepCount >= 3) {
            warnings += "同时勾选了 $redundantIndepCount 个角色独立/防全知类模块，语义重复较多，建议只保留 1~2 个核心项。"
        }
        PromptObfuscator.riskNote(plainBeforeObfuscation, obfuscation)?.let { warnings += it }
        if (obfuscation in setOf(ObfuscationLevel.MEDIUM, ObfuscationLevel.HEAVY, ObfuscationLevel.SENSITIVE)) {
            warnings += "已开启 Base64 隐藏：中文长文本或非旗舰模型心算解码容易漏规则，如遇效果下降请切回「不隐藏」。"
        }

        val level = when {
            totalTokens <= 1_000 && warnings.size <= 1 -> PromptHealthLevel.OPTIMAL
            totalTokens <= 2_200 -> PromptHealthLevel.BALANCED
            else -> PromptHealthLevel.HEAVY
        }
        return PromptHealthReport(
            totalChars = totalChars,
            estimatedTokens = totalTokens,
            systemTokens = sysTok,
            depthTokens = depthTok,
            postHistoryTokens = postTok,
            healthLevel = level,
            warnings = warnings,
        )
    }
}
