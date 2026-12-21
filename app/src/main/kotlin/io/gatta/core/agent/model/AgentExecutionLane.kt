package io.gatta.core.agent.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * 双速执行通道分类：
 * - [FAST]：轻任务极速通道，裁剪重型编排工具 Schema、跳过冗余规划与审查开销，追求最低首字与单轮延迟。
 * - [STANDARD]：常规多步任务通道，保留完整工具集与运行期护栏。
 * - [DEEP_ASYNC]：重型异步与大型代码库重构通道，不以耗时为第一目标，优先保证蓝图、分波次隔离与三道质量门控。
 */
internal enum class ExecutionLane {
    FAST,
    STANDARD,
    DEEP_ASYNC,
}

internal data class LaneDecision(
    val lane: ExecutionLane,
    val reason: String,
    val slimTools: Boolean,
    val skipHeavyGuards: Boolean,
)

internal object AgentExecutionLaneRouter {
    /** Fast Lane 保留的高频轻量工具白名单：覆盖快速问答、单点查改、联网与按需解锁。 */
    private val FAST_LANE_TOOL_ALLOWLIST = setOf(
        "read_file",
        "stat_file",
        "list_directory",
        "glob_files",
        "grep_files",
        "repo_map",
        "edit_file",
        "write_file",
        "web_search",
        "fetch_url",
        "ask_user_question",
        "list_tool_groups",
        "use_tool_group",
        "get_current_context",
        "device_status",
        AgentToolResultPages.NAME,
    )

    private val DEEP_ASYNC_KEYWORDS = listOf(
        "重构",
        "refactor",
        "全仓",
        "整个项目",
        "大型代码库",
        "重型代码库",
        "架构升级",
        "架构改造",
        "迁移",
        "migrate",
        "全面排查",
        "异步任务",
        "后台跑",
        "后台帮我",
        "worktree",
        "multi-file",
        "cross-module",
        "跨模块",
    )

    private val STANDARD_KEYWORDS = listOf(
        "排查",
        "调试",
        "debug",
        "修复",
        "fix",
        "实现",
        "开发",
        "新增功能",
        "写测试",
        "单元测试",
        "优化",
        "部署",
        "脚本",
        "拆成",
        "分步",
    )

    const val FAST_MAX_ROUNDS = 4
    const val FAST_MAX_EDITED_FILES = 2
    const val FAST_MAX_TOOL_CALLS = 6
    const val DEEP_ESCALATION_ROUNDS = 10
    const val DEEP_ESCALATION_EDITED_FILES = 5

    fun classify(
        userPrompt: String,
        hasActiveLongTask: Boolean = false,
        hasImages: Boolean = false,
        isSubagent: Boolean = false,
    ): LaneDecision {
        if (hasActiveLongTask) {
            return LaneDecision(
                lane = ExecutionLane.DEEP_ASYNC,
                reason = "active_long_task",
                slimTools = false,
                skipHeavyGuards = false,
            )
        }
        val normalized = userPrompt.trim().lowercase()
        if (DEEP_ASYNC_KEYWORDS.any { it in normalized }) {
            return LaneDecision(
                lane = ExecutionLane.DEEP_ASYNC,
                reason = "deep_refactor_intent",
                slimTools = false,
                skipHeavyGuards = false,
            )
        }
        if (isSubagent || hasImages || normalized.length > 280 || normalized.count { it == '\n' } >= 4) {
            return LaneDecision(
                lane = ExecutionLane.STANDARD,
                reason = "multi_step_or_rich_input",
                slimTools = false,
                skipHeavyGuards = false,
            )
        }
        if (STANDARD_KEYWORDS.any { it in normalized }) {
            return LaneDecision(
                lane = ExecutionLane.STANDARD,
                reason = "standard_dev_intent",
                slimTools = false,
                skipHeavyGuards = false,
            )
        }
        return LaneDecision(
            lane = ExecutionLane.FAST,
            reason = "lightweight_query",
            slimTools = true,
            skipHeavyGuards = true,
        )
    }

    /**
     * 运行期无损升舱：Fast Lane 跑着跑着发现复杂度超标时自动升到 STANDARD / DEEP_ASYNC，
     * 只增不减，避免轻任务背重甲，同时防止复杂任务被轻通道限死。
     */
    fun shouldEscalate(
        current: ExecutionLane,
        completedRounds: Int,
        editedFilesCount: Int,
        toolCallsCount: Int,
    ): ExecutionLane = when (current) {
        ExecutionLane.FAST -> when {
            editedFilesCount >= DEEP_ESCALATION_EDITED_FILES || completedRounds >= DEEP_ESCALATION_ROUNDS ->
                ExecutionLane.DEEP_ASYNC
            completedRounds >= FAST_MAX_ROUNDS ||
                editedFilesCount >= FAST_MAX_EDITED_FILES ||
                toolCallsCount >= FAST_MAX_TOOL_CALLS ->
                ExecutionLane.STANDARD
            else -> ExecutionLane.FAST
        }
        ExecutionLane.STANDARD -> when {
            editedFilesCount >= DEEP_ESCALATION_EDITED_FILES || completedRounds >= DEEP_ESCALATION_ROUNDS ->
                ExecutionLane.DEEP_ASYNC
            else -> ExecutionLane.STANDARD
        }
        ExecutionLane.DEEP_ASYNC -> ExecutionLane.DEEP_ASYNC
    }

    /** 为 Fast Lane 裁剪重型编排与非高频工具 Schema，显著降低首轮输入 Token 与 TTFT。 */
    fun filterToolsForFastLane(allTools: JSONArray): JSONArray {
        val slimmed = JSONArray()
        for (index in 0 until allTools.length()) {
            val item = allTools.optJSONObject(index) ?: continue
            val name = item.optJSONObject("function")?.optString("name").orEmpty()
            if (name in FAST_LANE_TOOL_ALLOWLIST) {
                slimmed.put(item)
            }
        }
        return if (slimmed.length() > 0) slimmed else allTools
    }
}
