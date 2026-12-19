package io.gatta.core.agent.subagent

import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentToolSchema
import org.json.JSONArray
import org.json.JSONObject

/**
 * 子智能体专属的「向主智能体请示」工具。
 *
 * 子智能体严禁直接向终端用户弹卡片；遇到需求歧义、路径/方案拍板或缺少前置确认时，
 * 通过本工具把结构化问题上报给主智能体，由主智能体自行裁决或转弹 `ask_user_question` 问用户。
 */
internal object SubagentAskParentTool {
    const val TOOL_NAME = "ask_parent"

    fun schema(): JSONObject = AgentToolSchema.function(
        name = TOOL_NAME,
        description = "Escalate a blocking question, ambiguity, or decision request to the parent (main) agent instead of guessing or asking the end user directly. After calling this tool, stop making further tool calls, write a brief status summary, and end your turn so the parent agent can answer and resume you.",
        parameters = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject()
                    .put(
                        "question",
                        JSONObject()
                            .put("type", "string")
                            .put("minLength", 1)
                            .put("maxLength", 2_000)
                            .put("description", "Clear, specific question or decision needed from the parent agent."),
                    )
                    .put(
                        "context",
                        JSONObject()
                            .put("type", "string")
                            .put("maxLength", 4_000)
                            .put("description", "Relevant facts already discovered and current progress."),
                    )
                    .put(
                        "options",
                        JSONObject()
                            .put("type", "array")
                            .put("description", "Optional candidate choices/approaches for the parent agent or user to pick from.")
                            .put("items", JSONObject().put("type", "string")),
                    )
                    .put(
                        "urgency",
                        JSONObject()
                            .put("type", "string")
                            .put("enum", JSONArray(listOf(SubagentParentQuestion.URGENCY_NORMAL, SubagentParentQuestion.URGENCY_BLOCKING)))
                            .put("description", "Whether current work cannot proceed without an answer (blocking) or is advisory (normal)."),
                    ),
            )
            .put("required", JSONArray().put("question"))
            .put("additionalProperties", false),
    )

    fun parseQuestion(argumentsJson: String): SubagentParentQuestion? {
        val args = runCatching { JSONObject(argumentsJson.ifBlank { "{}" }) }.getOrNull() ?: return null
        return SubagentParentQuestion.fromJson(args)
    }

    fun execute(
        argumentsJson: String,
        recorder: SubagentQuestionRecorder,
    ): AgentModelClient.ToolResult {
        val parsed = parseQuestion(argumentsJson)
            ?: return AgentModelClient.ToolResult(
                content = JSONObject()
                    .put("ok", false)
                    .put("code", "INVALID_ARGUMENTS")
                    .put("message", "ask_parent 需要提供非空的 question 字段。")
                    .toString(),
            )
        recorder.record(parsed)
        return AgentModelClient.ToolResult(
            content = JSONObject()
                .put("ok", true)
                .put("recorded", true)
                .put("question", parsed.question)
                .put("urgency", parsed.urgency)
                .put(
                    "message",
                    "请示已登记给主智能体。请立即停止后续工具调用，用简短文字说明已完成进度与阻塞点并结束本轮，等待主智能体回复后通过 resume 续跑。",
                )
                .toString(),
        )
    }
}
