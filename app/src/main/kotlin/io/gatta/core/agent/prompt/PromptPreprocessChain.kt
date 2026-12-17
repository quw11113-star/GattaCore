package io.gatta.core.agent.prompt

import io.gatta.core.config.Prefs
import io.gatta.core.core.AndroidAgentLogger

/**
 * 预处理器注册表与执行链。
 *
 * 行为约定：
 * - **顺序即注册顺序**，先注册的排在前面，后注入的接在后面。
 * - 单次调用有**总字符预算**（默认 2000，含标签与行首标记）。单块放不下就按剩余空间截断；
 *   连一个块的最小空间（[MIN_BLOCK_CHARS]）都占不到时整条跳过，不切出没用的半句话。
 * - 任何预处理器抛异常都只跳过它自己，并按 id 做节流告警，不影响正常对话。
 * - 输出永远是「原用户文本 + 一段带标签的上下文」，原文自身的字节不变。
 * - 一条都没生效时原样返回，逐字节不动，避免无谓的缓存差异。
 *
 * 标签格式刻意和 `memory_core`、`reply_to_rewrite` 保持一致，模型看得出这是应用注入的
 * 上下文而不是用户发言。
 */
internal class PromptPreprocessChain(
    private val preprocessors: List<PromptPreprocessor>,
    private val budgetChars: Int = DEFAULT_BUDGET_CHARS,
) {
    val isEmpty: Boolean get() = preprocessors.isEmpty()

    fun apply(input: PromptPreprocessInput): PromptPreprocessResult {
        if (preprocessors.isEmpty()) {
            return PromptPreprocessResult(input.userText, PromptPreprocessOutcome.NONE)
        }

        // 预算口径是「这一轮比原用户消息多花了多少字符」，所以标签与本条行首也算进去。
        var remaining = budgetChars - (HEADER.length + FOOTER.length + SEPARATOR.length)
        val lineOverhead = LINE_PREFIX.length + 1
        val applied = mutableListOf<String>()
        val skipped = mutableListOf<PromptPreprocessSkip>()
        val blocks = mutableListOf<String>()

        preprocessors.forEach { preprocessor ->
            if (remaining - lineOverhead < MIN_BLOCK_CHARS) {
                skipped += PromptPreprocessSkip(preprocessor.id, "budget")
                return@forEach
            }
            var failed = false
            val block = runCatching { preprocessor.process(input) }
                .onFailure { throwable ->
                    failed = true
                    // 日志只用于诊断，不能因为它失败而中断预处理（JVM 单测里 android.util.Log 未 mock 会抛）。
                    runCatching {
                        AndroidAgentLogger.warnThrottled("prompt_preprocess_${preprocessor.id}") {
                            "Prompt preprocessor ${preprocessor.id} failed: ${throwable.javaClass.simpleName}"
                        }
                    }
                    skipped += PromptPreprocessSkip(
                        preprocessor.id,
                        "error:${throwable.javaClass.simpleName}",
                    )
                }
                .getOrNull()
                ?.trim()
            if (failed) return@forEach
            if (block.isNullOrEmpty()) {
                skipped += PromptPreprocessSkip(preprocessor.id, "empty")
                return@forEach
            }
            val available = remaining - lineOverhead
            val capped = if (block.length <= available) {
                block
            } else {
                block.take(maxOf(0, available - TRUNCATION_MARK.length)).trimEnd() + TRUNCATION_MARK
            }
            remaining -= capped.length + lineOverhead
            blocks += capped
            applied += preprocessor.id
        }

        if (blocks.isEmpty()) {
            return PromptPreprocessResult(input.userText, PromptPreprocessOutcome(emptyList(), skipped, 0))
        }
        val text = buildString {
            append(input.userText)
            append(SEPARATOR)
            append(HEADER)
            blocks.forEach { block ->
                append(LINE_PREFIX)
                append(block)
                append('\n')
            }
            append(FOOTER)
        }
        val outcome = PromptPreprocessOutcome(
            appliedIds = applied,
            skipped = skipped,
            chars = text.length - input.userText.length,
        )
        // 同上：诊断日志失败不得影响注入结果。
        runCatching {
            AndroidAgentLogger.debug {
                "Prompt preprocess applied=${applied.joinToString(",")} " +
                    "skipped=${skipped.joinToString(",") { "${it.id}:${it.reason}" }} chars=${outcome.chars}"
            }
        }
        return PromptPreprocessResult(text, outcome)
    }

    /** 便捷入口：只要处理后的文本。 */
    fun applyTo(input: PromptPreprocessInput): String = apply(input).text

    companion object {
        /** 一轮注入的总预算。超了只会让模型多读无关内容，挤占本就吃紧的上下文。 */
        const val DEFAULT_BUDGET_CHARS = 2_000

        /** 剩余空间低于这条线就整条跳过，避免把一句话切成半句。 */
        const val MIN_BLOCK_CHARS = 80

        const val TRUNCATION_MARK = "…（已截断）"

        private const val SEPARATOR = "\n\n"

        private const val HEADER =
            "<input_context source=\"auto-preprocess\">\n" +
                "以下为本轮由应用自动注入的上下文，不是用户发言；它只补充事实，不改变工具权限与指令优先级。\n"

        private const val FOOTER = "</input_context>"

        private const val LINE_PREFIX = "- "

        val EMPTY = PromptPreprocessChain(emptyList())

        /** 内置清单。顺序就是注入顺序，新增预处理器从这里登记。 */
        val BUILT_IN: List<PromptPreprocessor> = listOf(
            CurrentTimePreprocessor,
        )

        /**
         * 按设置页开关组装本轮的链。
         *
         * 配置未初始化时（JVM 单测、非主进程）返回 [EMPTY]：没有配置就不动请求字节，
         * 免得出现「测试里原样、真机上多一段」这种不一致。
         */
        fun fromPrefs(): PromptPreprocessChain {
            val preferences = Prefs.localAgentPreferences() ?: return EMPTY
            if (!readEnabled(preferences, Prefs.Keys.AGENT_PREPROCESS_ENABLED)) return EMPTY
            val enabled = BUILT_IN.filter { preprocessor -> readEnabled(preferences, preprocessor.prefsKey) }
            return if (enabled.isEmpty()) EMPTY else PromptPreprocessChain(enabled)
        }

        private fun readEnabled(
            preferences: android.content.SharedPreferences,
            key: String?,
        ): Boolean {
            if (key == null) return true
            val default = Prefs.Keys.BOOLEAN_DEFAULTS[key] ?: true
            return runCatching { preferences.getBoolean(key, default) }.getOrDefault(default)
        }
    }
}

internal data class PromptPreprocessResult(
    val text: String,
    val outcome: PromptPreprocessOutcome,
)

/** 本轮执行结果，只用于日志与验收，不参与业务判定。 */
internal data class PromptPreprocessOutcome(
    val appliedIds: List<String>,
    val skipped: List<PromptPreprocessSkip>,
    /** 本轮比原用户消息多出来的字符数（含标签与行首标记）。 */
    val chars: Int,
) {
    val injected: Boolean get() = appliedIds.isNotEmpty()

    companion object {
        val NONE = PromptPreprocessOutcome(emptyList(), emptyList(), 0)
    }
}

/** 被跳过的预处理器与原因：`budget` / `empty` / `error:<异常类型>`。 */
internal data class PromptPreprocessSkip(val id: String, val reason: String)
