package io.gatta.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Durable independent subagent task; deliberately has no FK to conversations so ending/deleting a parent chat cannot cascade-cancel it. */
@Entity(
    tableName = "subagent_tasks",
    indices = [
        Index(value = ["parent_conversation_key", "created_at"]),
        Index(value = ["status", "created_at"]),
        Index(value = ["status", "completion_order"]),
    ],
)
internal data class SubagentTaskEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "parent_conversation_key") val parentConversationKey: String,
    @ColumnInfo(name = "parent_run_id") val parentRunId: String = "",
    @ColumnInfo(name = "parent_tool_call_id") val parentToolCallId: String = "",
    @ColumnInfo(name = "subagent_type") val subagentType: String,
    val title: String,
    val status: String = STATUS_QUEUED,
    val prompt: String,
    @ColumnInfo(name = "custom_role") val customRole: String = "",
    @ColumnInfo(name = "custom_tools_json") val customToolsJson: String = "[]",
    @ColumnInfo(name = "current_action") val currentAction: String = "排队中",
    val output: String = "",
    val error: String = "",
    /** Serialized child transcript used only for an explicit manual resume; never treated as live execution state. */
    @ColumnInfo(name = "resume_history_json") val resumeHistoryJson: String = "[]",
    @ColumnInfo(name = "result_read") val resultRead: Boolean = false,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "started_at") val startedAt: Long? = null,
    @ColumnInfo(name = "completed_at") val completedAt: Long? = null,
    @ColumnInfo(name = "completion_order") val completionOrder: Long = 0,
    @ColumnInfo(name = "deadline_at") val deadlineAt: Long? = null,
    @ColumnInfo(name = "read_at") val readAt: Long? = null,
) {
    companion object {
        const val STATUS_QUEUED = "queued"
        const val STATUS_RUNNING = "running"
        const val STATUS_COMPLETED = "completed"
        const val STATUS_FAILED = "failed"
        const val STATUS_TIMED_OUT = "timed_out"
        const val STATUS_INTERRUPTED = "interrupted"
        const val STATUS_CANCELLED = "cancelled"

        val TERMINAL_STATUSES = listOf(
            STATUS_COMPLETED, STATUS_FAILED, STATUS_TIMED_OUT, STATUS_INTERRUPTED, STATUS_CANCELLED,
        )
    }
}
