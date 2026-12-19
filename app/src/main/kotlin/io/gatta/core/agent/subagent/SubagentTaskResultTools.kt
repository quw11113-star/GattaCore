package io.gatta.core.agent.subagent

import android.content.Context
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentToolSchema
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Parent-agent tools for discovering and consuming durable detached-subagent results. */
internal object SubagentTaskResultTools {
    const val LIST_NAME = "subagent_tasks"
    const val READ_NAME = "subagent_task_result"
    val names = setOf(LIST_NAME, READ_NAME)

    fun appendSchemas(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = LIST_NAME,
                description = "List recent asynchronous subagent tasks for the current conversation, including queued/running status, produced file counts/paths, and unread terminal results. A result counts as read only after this agent reads it with `subagent_task_result`; listing never marks anything read. If any listed task has a terminal status and `result_read=false`, read it and report it to the user instead of waiting for them to ask.",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", JSONObject().put(
                        "limit",
                        JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 50)
                            .put("description", "Maximum recent tasks to return; defaults to 20."),
                    ))
                    .put("additionalProperties", false),
            ),
        )
        tools.put(
            AgentToolSchema.function(
                name = READ_NAME,
                description = "Read one asynchronous subagent task belonging to the current conversation. Returns its status, output/error, progress, and runtime-verified `files` produced (with path, tool, environment, identity, size_bytes). Reading a terminal result marks it as read for retention cleanup; inspect key files with matching environment/identity before delivering to the user.",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", JSONObject().put(
                        "task_id",
                        JSONObject().put("type", "string").put("minLength", 1).put("maxLength", 64)
                            .put("description", "Task ID returned by subagent or subagent_tasks."),
                    ))
                    .put("required", JSONArray().put("task_id"))
                    .put("additionalProperties", false),
            ),
        )
    }

    fun execute(
        context: Context,
        conversationKey: String,
        toolCall: AgentModelClient.ToolCall,
    ): AgentModelClient.ToolResult = execute(
        conversationKey = conversationKey,
        toolCall = toolCall,
        repository = SubagentTaskRuntime.repository(context),
    )

    internal fun execute(
        conversationKey: String,
        toolCall: AgentModelClient.ToolCall,
        repository: SubagentTaskRepository,
    ): AgentModelClient.ToolResult {
        if (conversationKey.isBlank()) return failure("CONVERSATION_UNAVAILABLE", "当前运行没有可用的会话身份，不能读取子任务结果")
        val args = runCatching { JSONObject(toolCall.argumentsJson.ifBlank { "{}" }) }.getOrNull()
            ?: return failure("INVALID_ARGUMENTS", "工具参数必须是合法的 JSON object")
        return runCatching {
            when (toolCall.name) {
                LIST_NAME -> {
                    val requestedLimit = args.optInt("limit", 20).coerceIn(1, 50)
                    val tasks = runBlocking { repository.recentForConversation(conversationKey, requestedLimit) }
                    val items = JSONArray()
                    tasks.forEach { task ->
                        val delivery = SubagentDelivery.split(task.output)
                        items.put(
                            JSONObject()
                                .put("task_id", task.id)
                                .put("subagent_type", task.subagentType)
                                .put("title", task.title)
                                .put("status", task.status)
                                .put("current_action", task.currentAction)
                                .put("has_result", task.status in TERMINAL_STATUSES)
                                .put("has_output", task.output.isNotBlank())
                                .put("file_count", delivery.files.size)
                                .put("files", JSONArray(delivery.files.take(5).map { it.path }))
                                .put("needs_parent_reply", delivery.parentQuestion != null)
                                .apply {
                                    delivery.parentQuestion?.let { put("parent_question", it.toJson()) }
                                }
                                .put("result_read", task.resultRead)
                                .put("created_at", task.createdAt)
                                .put("updated_at", task.updatedAt)
                                .put("completed_at", task.completedAt ?: JSONObject.NULL),
                        )
                    }
                    AgentModelClient.ToolResult(
                        content = JSONObject()
                            .put("ok", true)
                            .put("conversation_scoped", true)
                            .put("count", items.length())
                            .put("tasks", items)
                            .toString(),
                    )
                }
                READ_NAME -> {
                    val taskId = args.optString("task_id").trim()
                    if (taskId.isEmpty() || taskId.length > 64) {
                        return failure("INVALID_ARGUMENTS", "task_id 必须是 1–64 字符")
                    }
                    val task = runBlocking { repository.readResultForConversation(conversationKey, taskId) }
                        ?: return failure("SUBAGENT_TASK_NOT_FOUND", "当前会话中没有此子任务")
                    val delivery = SubagentDelivery.split(task.output)
                    AgentModelClient.ToolResult(
                        content = JSONObject()
                            .put("ok", true)
                            .put("task_id", task.id)
                            .put("subagent_type", task.subagentType)
                            .put("title", task.title)
                            .put("status", task.status)
                            .put("current_action", task.currentAction)
                            .put("output", task.output)
                            .put("files", SubagentDelivery.filesJson(delivery.files))
                            .put("file_count", delivery.files.size)
                            .put("needs_parent_reply", delivery.parentQuestion != null)
                            .apply {
                                delivery.parentQuestion?.let { put("parent_question", it.toJson()) }
                            }
                            .put("error", task.error)
                            .put("result_read", task.resultRead)
                            .put("created_at", task.createdAt)
                            .put("started_at", task.startedAt ?: JSONObject.NULL)
                            .put("completed_at", task.completedAt ?: JSONObject.NULL)
                            .toString(),
                    )
                }
                else -> failure("UNKNOWN_TOOL", "未知的异步子任务读取工具")
            }
        }.getOrElse { failure("SUBAGENT_TASK_READ_FAILED", it.message ?: "读取子任务失败") }
    }

    private fun failure(code: String, message: String) = AgentModelClient.ToolResult(
        content = JSONObject().put("ok", false).put("code", code).put("message", message).toString(),
    )

    private val TERMINAL_STATUSES = setOf("completed", "failed", "timed_out", "interrupted", "cancelled")
}
