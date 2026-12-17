package io.gatta.core.agent.taskqueue

/** Persistence-independent contracts for the plan queue. No UI or scheduler depends on this layer yet. */
internal enum class TaskPlanStatus(val storedValue: String) {
    DRAFT("draft"),
    ACTIVE("active"),
    COMPLETED("completed"),
    CANCELLED("cancelled");

    companion object {
        fun fromStored(value: String): TaskPlanStatus =
            entries.firstOrNull { it.storedValue == value } ?: error("Unknown plan status: $value")
    }
}

internal enum class TaskStepStatus(val storedValue: String) {
    PENDING("pending"),
    IN_PROGRESS("in_progress"),
    AWAITING_ACCEPTANCE("awaiting_acceptance"),
    COMPLETED("completed"),
    CHANGES_REQUESTED("changes_requested"),
    BLOCKED("blocked"),
    CANCELLED("cancelled");

    companion object {
        fun fromStored(value: String): TaskStepStatus =
            entries.firstOrNull { it.storedValue == value } ?: error("Unknown step status: $value")
    }
}

internal object TaskStepStateMachine {
    private val transitions = mapOf(
        TaskStepStatus.PENDING to setOf(
            TaskStepStatus.IN_PROGRESS, TaskStepStatus.BLOCKED, TaskStepStatus.CANCELLED,
        ),
        TaskStepStatus.IN_PROGRESS to setOf(
            TaskStepStatus.AWAITING_ACCEPTANCE, TaskStepStatus.BLOCKED, TaskStepStatus.CANCELLED,
        ),
        TaskStepStatus.AWAITING_ACCEPTANCE to setOf(
            TaskStepStatus.COMPLETED, TaskStepStatus.CHANGES_REQUESTED, TaskStepStatus.CANCELLED,
        ),
        TaskStepStatus.CHANGES_REQUESTED to setOf(
            TaskStepStatus.IN_PROGRESS, TaskStepStatus.BLOCKED, TaskStepStatus.CANCELLED,
        ),
        TaskStepStatus.BLOCKED to setOf(
            TaskStepStatus.PENDING, TaskStepStatus.CHANGES_REQUESTED, TaskStepStatus.CANCELLED,
        ),
        TaskStepStatus.COMPLETED to emptySet(),
        TaskStepStatus.CANCELLED to emptySet(),
    )

    fun requireTransition(from: TaskStepStatus, to: TaskStepStatus) {
        require(to in transitions.getValue(from)) { "Illegal task step transition: ${from.storedValue} -> ${to.storedValue}" }
    }
}

internal data class TaskStepDraft(
    val id: String = "",
    val title: String,
    val completionCriteria: String,
    val dependsOnStepIds: List<String> = emptyList(),
)

internal data class TaskPlanRecord(
    val id: String,
    val conversationKey: String,
    val title: String,
    val goal: String,
    val status: TaskPlanStatus,
    val contextSummary: String,
    val currentStepId: String?,
    val nextAction: String,
    val revision: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val completedAt: Long?,
    val steps: List<TaskStepRecord> = emptyList(),
)

internal data class TaskStepRecord(
    val id: String,
    val planId: String,
    val position: Int,
    val title: String,
    val completionCriteria: String,
    val status: TaskStepStatus,
    val dependsOnStepIds: List<String>,
    val subagentTaskId: String?,
    val executionSummary: String,
    val evidenceRef: String,
    val acceptanceNote: String,
    val acceptedBy: String?,
    val acceptedAt: Long?,
    val createdAt: Long,
    val updatedAt: Long,
    val completedAt: Long?,
)
