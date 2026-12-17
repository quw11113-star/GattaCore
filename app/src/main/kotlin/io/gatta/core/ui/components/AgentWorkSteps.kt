package io.gatta.core.ui.components

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.runtime.Immutable
import io.gatta.core.ui.model.AgentChatMessageUi
import io.gatta.core.ui.model.ThinkingMessageUi
import io.gatta.core.ui.model.ToolActivityMessageUi
import io.gatta.core.ui.model.ToolActivityStatusUi

/** 工作过程卡片内的一个时间线节点：单条消息，或连续调用同一工具形成的分组。 */
@Immutable
internal sealed interface AgentWorkStep {
    val key: String

    data class Single(val message: AgentChatMessageUi) : AgentWorkStep {
        override val key: String = message.id
    }

    data class ToolGroup(
        val toolName: String,
        val calls: List<ToolActivityMessageUi>,
    ) : AgentWorkStep {
        override val key: String = "group-${calls.first().id}"
        val running: Boolean get() = calls.any { it.status == ToolActivityStatusUi.Running }
        val failedCount: Int get() = calls.count { it.status == ToolActivityStatusUi.Failed }
    }
}

/**
 * Agent 常连续读取多个文件或多次观察屏幕；同名工具连续出现时合并为一个节点，
 * 时间线只保留“做了什么”的层级，细节按需展开。浏览器条目携带实时预览，保持独立。
 */
internal fun List<AgentChatMessageUi>.toWorkSteps(): List<AgentWorkStep> = buildList {
    val run = mutableListOf<ToolActivityMessageUi>()

    fun flushRun() {
        when (run.size) {
            0 -> Unit
            1 -> add(AgentWorkStep.Single(run.single()))
            else -> add(AgentWorkStep.ToolGroup(toolName = run.first().toolName, calls = run.toList()))
        }
        run.clear()
    }

    this@toWorkSteps.forEach { message ->
        val groupable = message is ToolActivityMessageUi && message.toolName !in UNGROUPED_TOOLS
        if (groupable && run.isNotEmpty() && run.first().toolName != (message as ToolActivityMessageUi).toolName) {
            flushRun()
        }
        if (groupable) {
            run += message as ToolActivityMessageUi
        } else {
            flushRun()
            add(AgentWorkStep.Single(message))
        }
    }
    flushRun()
}

private val UNGROUPED_TOOLS = setOf("browser_use", "subagent")

/** 折叠后的工作过程摘要所需计数。 */
internal data class AgentWorkSummary(
    val thinkingCount: Int,
    val toolCount: Int,
    val failedCount: Int,
)

internal fun List<AgentChatMessageUi>.workSummary(): AgentWorkSummary = AgentWorkSummary(
    thinkingCount = count { it is ThinkingMessageUi },
    toolCount = count { it is ToolActivityMessageUi },
    failedCount = count { it is ToolActivityMessageUi && it.status == ToolActivityStatusUi.Failed },
)

/**
 * 折叠行下方的一行结果。成功的常态结果（如“完成”）不占行；终端输出取最后一行，
 * 因为命令的结论通常在末尾；失败去掉重复的“失败”前缀与日志用的 code= 尾巴。
 */
internal fun ToolActivityMessageUi.outcomeLine(): String? {
    val summary = resultSummary?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val lines = summary.lines().map(String::trim).filter(String::isNotEmpty)
    val head = lines.firstOrNull() ?: return null
    return when (status) {
        ToolActivityStatusUi.Running -> null
        ToolActivityStatusUi.Failed, ToolActivityStatusUi.Unknown -> {
            val detail = lines.drop(1).lastOrNull { it != TRUNCATION_MARK }
            head.stripAnyPrefix(failurePrefixes())
                .substringBefore(FAILURE_CODE_SEPARATOR)
                .takeIf { it.isNotBlank() && it !in failureLabels() }
                ?: detail
        }
        ToolActivityStatusUi.Success -> {
            val output = lines.drop(1).lastOrNull { it != TRUNCATION_MARK }
            when {
                output != null -> output
                head in trivialSuccessLabels() -> null
                else -> head.stripAnyPrefix(successPrefixes()).takeIf { it.isNotBlank() }
            }
        }
    }
}

// 与 Runtime 侧结果摘要的固定格式及多语言资源对应；动态读取并过滤空串，避免无 Context 单测或语言切换时退化。
private const val FAILURE_CODE_SEPARATOR = " · code="
private const val TRUNCATION_MARK = "…"

private val CANONICAL_FAILURE_LABELS = setOf("失败", "Failed")
private val CANONICAL_FAILURE_PREFIXES = listOf("失败 · ", "Failed · ")
private val CANONICAL_SUCCESS_PREFIXES = listOf("完成 · ", "Done · ")
private val CANONICAL_TRIVIAL_SUCCESS = setOf("完成", "执行完成", "Done", "Execution finished")

private fun localizedOrNull(resId: Int): String? =
    AppStrings.get(resId).takeIf { it.isNotEmpty() }

private fun failureLabels(): Set<String> = buildSet {
    addAll(CANONICAL_FAILURE_LABELS)
    localizedOrNull(R.string.aws_000)?.let(::add)
}

private fun failurePrefixes(): List<String> = buildList {
    localizedOrNull(R.string.aws_001)?.let(::add)
    addAll(CANONICAL_FAILURE_PREFIXES)
}

private fun successPrefixes(): List<String> = buildList {
    localizedOrNull(R.string.aws_002)?.let(::add)
    addAll(CANONICAL_SUCCESS_PREFIXES)
}

private fun trivialSuccessLabels(): Set<String> = buildSet {
    addAll(CANONICAL_TRIVIAL_SUCCESS)
    localizedOrNull(R.string.aws_003)?.let(::add)
    localizedOrNull(R.string.aws_004)?.let(::add)
}

private fun String.stripAnyPrefix(prefixes: List<String>): String {
    for (prefix in prefixes) {
        if (prefix.isNotEmpty() && startsWith(prefix)) {
            return removePrefix(prefix)
        }
    }
    return this
}
