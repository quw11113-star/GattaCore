package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentToolSchema

import org.json.JSONArray
import org.json.JSONObject

/** 向用户弹出追问卡片的工具 schema。 */
internal object AgentAskToolCatalog {
    const val ASK_USER_QUESTION = "ask_user_question"

    val names: Set<String> = setOf(ASK_USER_QUESTION)

    fun appendTo(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = ASK_USER_QUESTION,
                description =
                    "向用户弹出结构化追问卡片，收集继续任务所需的选择或澄清。" +
                        "当用户意图含糊、范围/偏好/验收标准未定、有多个高成本路线需要拍板，或子智能体请示(`ask_parent`)需要用户做决定时，" +
                        "优先调用本工具一次性弹出卡片澄清，不要闷头猜测试错，也不要仅靠长段纯文本反问。" +
                        "调用后本次工具会挂起等待用户提交或跳过所有（期间不消耗单轮预算），再把答案原样返回给你，对话不会中断。" +
                        "问题数与每题的选项数都没有上限，优先给出清晰候选项并将推荐项放第一位；options 留空则该题只接受文字输入；" +
                        "hint 用于补充说明选法。如果某题被跳过，会明确标注「跳过」，此时按你自己给出的默认假设继续，不要重复追问。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject().put(
                            "questions",
                            JSONObject()
                                .put("type", "array")
                                .put(
                                    "description",
                                    "要问的问题列表，按展示顺序排列。没有条数上限。",
                                )
                                .put(
                                    "items",
                                    JSONObject()
                                        .put("type", "object")
                                        .put(
                                            "properties",
                                            JSONObject()
                                                .put(
                                                    "title",
                                                    JSONObject()
                                                        .put("type", "string")
                                                        .put("description", "题干，一句话说清要用户定什么。"),
                                                )
                                                .put(
                                                    "hint",
                                                    JSONObject()
                                                        .put("type", "string")
                                                        .put("description", "可选的补充说明，显示在题干下方。"),
                                                )
                                                .put(
                                                    "options",
                                                    JSONObject()
                                                        .put("type", "array")
                                                        .put("description", "可点选的候选项；留空表示只接受文字输入。无条数上限。")
                                                        .put(
                                                            "items",
                                                            JSONObject().put("type", "string"),
                                                        ),
                                                )
                                                .put(
                                                    "multiSelect",
                                                    JSONObject()
                                                        .put("type", "boolean")
                                                        .put("description", "该题是否允许多选，默认单选。"),
                                                ),
                                        )
                                        .put("required", JSONArray().put("title")),
                                ),
                        ),
                    )
                    .put("required", JSONArray().put("questions")),
            ),
        )
    }
}
