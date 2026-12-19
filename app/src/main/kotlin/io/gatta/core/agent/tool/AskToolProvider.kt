package io.gatta.core.agent.tool

import io.gatta.core.agent.ask.AskOption
import io.gatta.core.agent.ask.AskQuestion
import io.gatta.core.agent.ask.AskUserQuestionHub
import io.gatta.core.agent.model.AgentModelClient.ToolResult
import io.gatta.core.agent.runtime.AgentRunController
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

internal object AskToolProvider : AgentToolProvider {
    override val slot = ToolCatalogSlot.ASK
    override val requirements = appToolRequirements(AgentAskToolCatalog.ASK_USER_QUESTION)

    override fun declare(tools: JSONArray, options: ToolProviderOptions) = AgentAskToolCatalog.appendTo(tools)

    override fun bind(environment: ToolProviderEnvironment): BoundToolProvider =
        BoundToolProvider { _, args -> ToolResult(askUserQuestion(args, environment.runController)) }

    /**
     * 追问：把问题交给界面卡片，挂起等待用户操作后再把答案返回给模型。
     *
     * 这里用 runBlocking 是让工具调用保持同步语义——AgentLoop 的工具执行本身就在
     * runBlocking(Dispatchers.IO) 里，挂起期间不占用主线程，对话也不会断。
     */
    private fun askUserQuestion(
        args: JSONObject,
        runController: AgentRunController? = null,
    ): String {
        runController?.throwIfCancelled()
        val raw = args.optJSONArray("questions")
            ?: return providerError("INVALID_ARGUMENT", "questions 必须是数组")
        if (raw.length() == 0) {
            return providerError("INVALID_ARGUMENT", "questions 不能为空")
        }
        val questions = (0 until raw.length()).mapNotNull { index ->
            val item = raw.optJSONObject(index) ?: return@mapNotNull null
            val title = item.optString("title").trim()
            if (title.isBlank()) return@mapNotNull null
            val optionArray = item.optJSONArray("options")
            val options = if (optionArray == null) {
                emptyList()
            } else {
                (0 until optionArray.length()).mapNotNull { optionIndex ->
                    val label = optionArray.optString(optionIndex).trim()
                    if (label.isBlank()) null else AskOption(index = optionIndex + 1, label = label)
                }
            }
            AskQuestion(
                title = title,
                hint = item.optString("hint").trim(),
                options = options,
                multiSelect = item.optBoolean("multiSelect", false),
            )
        }
        if (questions.isEmpty()) {
            return providerError("INVALID_ARGUMENT", "没有可用的题干")
        }
        val requestId = AskUserQuestionHub.nextRequestId()
        val cancelBinding = runController?.register { AskUserQuestionHub.cancel(requestId) }
        val answers = try {
            if (runController != null) {
                runController.measureInteractiveWait {
                    runBlocking { AskUserQuestionHub.openAndAwait(requestId, questions) }
                }
            } else {
                runBlocking { AskUserQuestionHub.openAndAwait(requestId, questions) }
            }
        } finally {
            cancelBinding?.close()
        }
        // 必须在处理结果前再验一次取消，避免把被中止的空答案误当成「用户跳过全部问题」。
        runController?.throwIfCancelled()
        val body = JSONObject()
            .put("ok", true)
            .put("skipped_all", answers.isEmpty())
            .put(
                "answers",
                JSONArray().also { array ->
                    answers.forEach { answer ->
                        array.put(
                            JSONObject()
                                .put("question", answer.title)
                                .put("selected", JSONArray(answer.selectedLabels))
                                .put("note", answer.note),
                        )
                    }
                },
            )
        if (answers.isEmpty()) {
            body.put("message", "用户跳过了全部问题，请按你自己给出的默认假设继续，不要再追问。")
        }
        return body.toString()
    }

}
