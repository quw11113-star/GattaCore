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
                    "向用户弹出追问卡片，收集继续任务所需的选择。调用后本次工具会一直等待，" +
                        "直到用户点提交或跳过所有，再把答案原样返回给你，对话不会中断。" +
                        "问题数与每题的选项数都没有上限，需要几题、每题几个选项由你自己决定；" +
                        "不要为了凑数而拆分，也不要一次问超出当前任务范围的内容。" +
                        "每个问题要有明确的题干；options 是可点选的候选，留空则该题只接受文字输入；" +
                        "hint 用于补充说明选法。用户提交的结果会按题返回所选项与补充文字，" +
                        "如果某题被跳过，会明确标注「跳过」，此时按你自己给出的默认假设继续，不要重复追问。",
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
