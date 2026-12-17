package io.gatta.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** A durable, user-facing plan. It intentionally outlives any individual model run. */
@Entity(
    tableName = "task_plans",
    indices = [
        Index(value = ["conversation_key", "updated_at"]),
        Index(value = ["status", "updated_at"]),
    ],
)
internal data class TaskPlanEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "conversation_key") val conversationKey: String,
    val title: String,
    val goal: String,
    val status: String,
    @ColumnInfo(name = "context_summary") val contextSummary: String = "",
    @ColumnInfo(name = "current_step_id") val currentStepId: String? = null,
    @ColumnInfo(name = "next_action") val nextAction: String = "",
    val revision: Long = 1,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "completed_at") val completedAt: Long? = null,
)

/** Steps are ordered for presentation; dependencies, not position alone, decide eligibility. */
@Entity(
    tableName = "task_plan_steps",
    foreignKeys = [
        ForeignKey(
            entity = TaskPlanEntity::class,
            parentColumns = ["id"],
            childColumns = ["plan_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["plan_id", "position"], unique = true),
        Index(value = ["plan_id", "status"]),
        Index(value = ["subagent_task_id"]),
    ],
)
internal data class TaskStepEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "plan_id") val planId: String,
    val position: Int,
    val title: String,
    @ColumnInfo(name = "completion_criteria") val completionCriteria: String,
    val status: String,
    @ColumnInfo(name = "depends_on_json") val dependsOnJson: String = "[]",
    @ColumnInfo(name = "subagent_task_id") val subagentTaskId: String? = null,
    @ColumnInfo(name = "execution_summary") val executionSummary: String = "",
    @ColumnInfo(name = "evidence_ref") val evidenceRef: String = "",
    @ColumnInfo(name = "acceptance_note") val acceptanceNote: String = "",
    @ColumnInfo(name = "accepted_by") val acceptedBy: String? = null,
    @ColumnInfo(name = "accepted_at") val acceptedAt: Long? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "completed_at") val completedAt: Long? = null,
)
