package io.gatta.core.agent.handoff

import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentToolSchema
import org.json.JSONArray
import org.json.JSONObject

/**
 * 主动会话交接工具：在上下文腐烂/偏长/多次试错前，产出强结构化交接单并由程序注入 PC 客观现场快照，
 * 随后由 Runtime 切换到全新干净对话继续推进。
 */
internal class SessionHandoffTool(
    private val conversationId: String,
    private val currentDepth: Int,
    private val modeProvider: () -> HandoffMode,
    private val maxAutoDepthProvider: () -> Int,
    private val hasSubstantialProgress: () -> Boolean,
    private val pcSnapshotProvider: () -> String,
    private val capture: SessionHandoffCapture,
) : AgentModelClient.ToolExecutor {

    override fun execute(toolCall: AgentModelClient.ToolCall): AgentModelClient.ToolResult {
        val mode = modeProvider()
        if (mode == HandoffMode.OFF) {
            return error("HANDOFF_DISABLED", "会话自动接力功能已在设置中关闭。")
        }
        val args = runCatching { JSONObject(toolCall.argumentsJson) }.getOrNull()
            ?: return error("INVALID_ARGUMENT", "参数不是有效的 JSON 对象。")

        val title = args.optString("title").trim().take(80)
        val originalGoal = args.optString("original_goal").trim()
        val completedSummary = args.optString("completed_summary").trim()
        val nextSteps = readStringList(args.optJSONArray("next_steps"), maxItems = 12)

        if (originalGoal.isEmpty()) {
            return error("INVALID_ARGUMENT", "original_goal 不能为空，必须完整保留用户原始需求与验收标准。")
        }
        if (nextSteps.isEmpty()) {
            return error("INVALID_ARGUMENT", "next_steps 不能为空，至少写明新会话的第一步具体行动。")
        }
        if (!hasSubstantialProgress()) {
            return error("HANDOFF_NO_PROGRESS", "当前会话尚未产生实质进展，请先推进步骤后再发起交接。")
        }

        val touchedFiles = readStringList(args.optJSONArray("touched_files"), maxItems = 40)
        val pitfalls = readStringList(args.optJSONArray("pitfalls_and_dead_ends"), maxItems = 20)
        val carryBgJobIds = readStringList(args.optJSONArray("carry_bg_job_ids"), maxItems = 20)
        val pcSnapshot = runCatching { pcSnapshotProvider().trim().take(MAX_PC_SNAPSHOT_CHARS) }.getOrDefault("")
        val maxAutoDepth = maxAutoDepthProvider().coerceIn(1, 5)
        val autoStart = (mode == HandoffMode.AUTO) && (currentDepth < maxAutoDepth)

        val brief = SessionHandoffBrief(
            title = title.ifBlank { "接力任务 · 第 ${currentDepth + 1} 棒" },
            originalGoal = originalGoal.take(4000),
            completedSummary = completedSummary.ifBlank { "（见 PC 客观现场快照）" }.take(4000),
            touchedFiles = touchedFiles,
            pitfallsAndDeadEnds = pitfalls,
            nextSteps = nextSteps,
            carryBgJobIds = carryBgJobIds,
            pcSnapshot = pcSnapshot,
            parentConversationId = conversationId,
            handoffDepth = currentDepth,
        )
        val directive = SessionHandoffDirective(
            brief = brief,
            autoStart = autoStart,
            reason = if (currentDepth >= maxAutoDepth) "depth_limit_reached" else "model_handoff",
        )
        if (!capture.record(directive)) {
            return error("HANDOFF_ALREADY_RECORDED", "本轮已发起过交接，无需重复调用。")
        }
        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", true)
                .put("handoff_accepted", true)
                .put("auto_start", autoStart)
                .put("next_depth", currentDepth + 1)
                .put("max_auto_depth", maxAutoDepth)
                .put("has_pc_snapshot", pcSnapshot.isNotBlank())
                .toString(),
        )
    }

    private fun readStringList(array: JSONArray?, maxItems: Int): List<String> {
        if (array == null) return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until minOf(array.length(), maxItems)) {
            val item = array.optString(i).trim()
            if (item.isNotEmpty()) out.add(item.take(400))
        }
        return out
    }

    private fun error(code: String, message: String) = AgentModelClient.ToolResult(
        JSONObject()
            .put("ok", false)
            .put("code", code)
            .put("message", message)
            .toString(),
    )

    companion object {
        const val TOOL_NAME = "handoff_session"
        private const val MAX_PC_SNAPSHOT_CHARS = 2_500

        fun schema(): JSONObject = AgentToolSchema.function(
            name = TOOL_NAME,
            description = "当上下文明显偏长、注意力下降、经历多次错误试错或刚完成一个大阶段时，主动整理结构化交接单并切换到全新的干净会话继续任务。" +
                "程序会自动附加 PC 端实时 git status / diff --stat / bg_status 快照，避免总结遗漏；切换后新会话仍可通过 conversation_history(scope=\"parent\") 按需回查旧细节。" +
                "调用前请先完成当前原子文件编辑，确保没有改一半的半成品。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("title", JSONObject().put("type", "string").put("description", "新会话简洁标题"))
                        .put("original_goal", JSONObject().put("type", "string").put("description", "用户原始目标与验收标准，原封不动继承"))
                        .put("completed_summary", JSONObject().put("type", "string").put("description", "本棒已完成的关键工作与验证结果"))
                        .put(
                            "touched_files",
                            JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                                .put("description", "已修改或关键相关文件路径与符号名"),
                        )
                        .put(
                            "pitfalls_and_dead_ends",
                            JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                                .put("description", "已验证走不通的死胡同与报错原因，防止新会话重踩"),
                        )
                        .put(
                            "next_steps",
                            JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                                .put("description", "新会话上来第一步要执行的具体行动清单"),
                        )
                        .put(
                            "carry_bg_job_ids",
                            JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                                .put("description", "仍在运行的后台任务 job_id 列表"),
                        ),
                )
                .put("required", JSONArray().put("title").put("original_goal").put("completed_summary").put("next_steps")),
        )
    }
}
