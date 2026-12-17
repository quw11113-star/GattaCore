package io.gatta.core.ui.model

import io.gatta.core.agent.subagent.SubagentTaskRecord

/** Pure task-center projection; Compose does not own scheduling or database mutations. */
internal data class SubagentTasksUiState(val tasks: List<SubagentTaskUi> = emptyList()) {
    fun task(taskId: String): SubagentTaskUi? = tasks.firstOrNull { it.id == taskId }

    fun unreadCount(conversationKey: String?): Int = tasks.count {
        it.hasUnreadResult && it.conversationKey == conversationKey
    }
}

internal data class SubagentTaskUi(
    val id: String,
    val title: String,
    val subagentType: String = "subagent",
    val status: SubagentTaskStatusUi = SubagentTaskStatusUi.Queued,
    val currentAction: String = "",
    val prompt: String = "",
    val output: String = "",
    val error: String = "",
    val resultRead: Boolean = true,
    /** 任务归属的会话键；对话页胶囊据此收窄计数。 */
    val conversationKey: String = "",
) {
    val hasUnreadResult: Boolean get() = !status.isActive && !resultRead
}

internal fun SubagentTaskRecord.toUi(): SubagentTaskUi = SubagentTaskUi(
    id = id,
    title = title,
    subagentType = subagentType,
    status = when (status) {
        "queued" -> SubagentTaskStatusUi.Queued
        "running" -> SubagentTaskStatusUi.Running
        "completed" -> SubagentTaskStatusUi.Completed
        "failed" -> SubagentTaskStatusUi.Failed
        "timed_out" -> SubagentTaskStatusUi.TimedOut
        "interrupted" -> SubagentTaskStatusUi.Interrupted
        "cancelled" -> SubagentTaskStatusUi.Cancelled
        else -> SubagentTaskStatusUi.Failed
    },
    currentAction = currentAction,
    prompt = prompt,
    output = output,
    error = error,
    resultRead = resultRead,
    conversationKey = parentConversationKey,
)

internal enum class SubagentTaskStatusUi {
    Queued, Running, Completed, Failed, TimedOut, Interrupted, Cancelled;
    val isActive: Boolean get() = this == Queued || this == Running
}

internal enum class SubagentTaskFilter { Active, Results, All }
