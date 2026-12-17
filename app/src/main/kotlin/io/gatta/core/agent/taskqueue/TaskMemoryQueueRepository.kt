package io.gatta.core.agent.taskqueue

import android.content.Context
import androidx.room.withTransaction
import io.gatta.core.data.db.GattaDatabase
import io.gatta.core.data.db.TaskMemoryQueueDao
import io.gatta.core.data.db.TaskPlanEntity
import io.gatta.core.data.db.TaskStepEntity
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Framework-only plan queue. It neither schedules subagents nor marks execution as user-approved.
 * Every multi-row transition is transactional so a restart cannot leave half a step transition behind.
 */
internal class TaskMemoryQueueRepository(
    private val database: GattaDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
) {
    private val dao: TaskMemoryQueueDao = database.taskMemoryQueueDao()

    fun observePlans(): Flow<List<TaskPlanRecord>> = dao.observePlans()
        .map { plans -> plans.map { it.toRecord() } }
        .flowOn(Dispatchers.IO)

    fun observePlan(planId: String): Flow<TaskPlanRecord?> = combine(
        dao.observePlan(planId),
        dao.observeSteps(planId),
    ) { plan, steps -> plan?.toRecord(steps.map { it.toRecord() }) }.flowOn(Dispatchers.IO)

    suspend fun queue(): List<TaskPlanRecord> = withContext(Dispatchers.IO) {
        dao.plans().map { plan -> plan.toRecord(dao.steps(plan.id).map { it.toRecord() }) }
    }

    suspend fun plan(planId: String): TaskPlanRecord? = withContext(Dispatchers.IO) {
        dao.plan(planId)?.let { plan -> plan.toRecord(dao.steps(planId).map { it.toRecord() }) }
    }

    suspend fun createPlan(
        conversationKey: String,
        title: String,
        goal: String,
        steps: List<TaskStepDraft>,
        contextSummary: String = "",
    ): TaskPlanRecord = withContext(Dispatchers.IO) {
        require(conversationKey.isNotBlank()) { "conversationKey must not be blank" }
        require(title.isNotBlank() && title.length <= MAX_TITLE_CHARS) { "Invalid plan title" }
        require(goal.isNotBlank() && goal.length <= MAX_GOAL_CHARS) { "Invalid plan goal" }
        require(steps.isNotEmpty() && steps.size <= MAX_STEPS) { "A plan needs 1..$MAX_STEPS steps" }
        val now = clock()
        val planId = idFactory()
        val stepIds = steps.map { draft -> draft.id.ifBlank { idFactory() } }
        require(stepIds.distinct().size == stepIds.size) { "Step IDs must be unique" }
        val knownIds = stepIds.toSet()
        steps.forEachIndexed { index, draft ->
            require(draft.title.isNotBlank() && draft.title.length <= MAX_TITLE_CHARS) { "Invalid step title" }
            require(draft.completionCriteria.isNotBlank()) { "Completion criteria must not be blank" }
            require(draft.completionCriteria.length <= MAX_CRITERIA_CHARS) { "Completion criteria too long" }
            require(draft.dependsOnStepIds.all { it in knownIds && it != stepIds[index] }) {
                "Step dependencies must reference another step in the same plan"
            }
            require(draft.dependsOnStepIds.distinct().size == draft.dependsOnStepIds.size) {
                "Duplicate step dependency"
            }
        }
        validateAcyclic(stepIds, steps.map { it.dependsOnStepIds })
        val plan = TaskPlanEntity(
            id = planId,
            conversationKey = conversationKey.trim(),
            title = title.trim(),
            goal = goal.trim(),
            status = TaskPlanStatus.DRAFT.storedValue,
            contextSummary = contextSummary.take(MAX_CONTEXT_CHARS),
            nextAction = "等待计划启动",
            createdAt = now,
            updatedAt = now,
        )
        val rows = steps.mapIndexed { index, draft ->
            TaskStepEntity(
                id = stepIds[index], planId = planId, position = index,
                title = draft.title.trim(), completionCriteria = draft.completionCriteria.trim(),
                status = TaskStepStatus.PENDING.storedValue,
                dependsOnJson = draft.dependsOnStepIds.toJson(), createdAt = now, updatedAt = now,
            )
        }
        database.withTransaction {
            dao.insertPlan(plan)
            dao.insertSteps(rows)
        }
        plan.toRecord(rows.map { it.toRecord() })
    }

    suspend fun activatePlan(planId: String): Boolean = withContext(Dispatchers.IO) {
        database.withTransaction {
            val plan = requirePlan(planId)
            if (TaskPlanStatus.fromStored(plan.status) != TaskPlanStatus.DRAFT) return@withTransaction false
            require(dao.steps(planId).isNotEmpty()) { "Cannot activate an empty plan" }
            dao.updatePlan(plan.copy(
                status = TaskPlanStatus.ACTIVE.storedValue,
                nextAction = "等待第一个可执行步骤",
                updatedAt = clock(),
            )) == 1
        }
    }

    suspend fun updateContext(planId: String, contextSummary: String, nextAction: String): Boolean =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val plan = requirePlan(planId)
                val status = TaskPlanStatus.fromStored(plan.status)
                if (status == TaskPlanStatus.COMPLETED || status == TaskPlanStatus.CANCELLED) {
                    return@withTransaction false
                }
                dao.updatePlan(plan.copy(
                    contextSummary = contextSummary.take(MAX_CONTEXT_CHARS),
                    nextAction = nextAction.take(MAX_ACTION_CHARS), updatedAt = clock(),
                )) == 1
            }
        }

    /** Selects the first dependency-ready step. Linking a subagent ID does not schedule or execute it. */
    suspend fun startNextStep(planId: String, subagentTaskId: String? = null): TaskStepRecord? =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val plan = requirePlan(planId)
                if (TaskPlanStatus.fromStored(plan.status) != TaskPlanStatus.ACTIVE || plan.currentStepId != null) {
                    return@withTransaction null
                }
                val steps = dao.steps(planId)
                val completed = steps.filter { it.status == TaskStepStatus.COMPLETED.storedValue }.map { it.id }.toSet()
                val step = steps.firstOrNull { candidate ->
                    candidate.status in setOf(
                        TaskStepStatus.PENDING.storedValue, TaskStepStatus.CHANGES_REQUESTED.storedValue,
                    ) && candidate.dependencyIds().all { it in completed }
                } ?: return@withTransaction null
                val from = TaskStepStatus.fromStored(step.status)
                TaskStepStateMachine.requireTransition(from, TaskStepStatus.IN_PROGRESS)
                val now = clock()
                val updated = step.copy(
                    status = TaskStepStatus.IN_PROGRESS.storedValue,
                    subagentTaskId = subagentTaskId?.take(MAX_REFERENCE_CHARS),
                    acceptanceNote = "", updatedAt = now,
                )
                check(dao.updateStep(updated) == 1)
                check(dao.updatePlan(plan.copy(
                    currentStepId = step.id, nextAction = step.title, updatedAt = now,
                )) == 1)
                updated.toRecord()
            }
        }

    /** Records executor output only. The step remains unaccepted until acceptStep is explicitly called. */
    suspend fun markExecuted(stepId: String, summary: String, evidenceRef: String = ""): Boolean =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val step = requireStep(stepId)
                val plan = requirePlan(step.planId)
                if (plan.currentStepId != stepId) return@withTransaction false
                TaskStepStateMachine.requireTransition(
                    TaskStepStatus.fromStored(step.status), TaskStepStatus.AWAITING_ACCEPTANCE,
                )
                val now = clock()
                check(dao.updateStep(step.copy(
                    status = TaskStepStatus.AWAITING_ACCEPTANCE.storedValue,
                    executionSummary = summary.take(MAX_SUMMARY_CHARS),
                    evidenceRef = evidenceRef.take(MAX_REFERENCE_CHARS), updatedAt = now,
                )) == 1)
                dao.updatePlan(plan.copy(nextAction = "等待用户验收：${step.title}", updatedAt = now)) == 1
            }
        }

    /** The only path to a completed step; intended to be called by an explicit user acceptance action. */
    suspend fun acceptStep(stepId: String, acceptanceNote: String = ""): Boolean = withContext(Dispatchers.IO) {
        database.withTransaction {
            val step = requireStep(stepId)
            val plan = requirePlan(step.planId)
            if (plan.currentStepId != stepId) return@withTransaction false
            TaskStepStateMachine.requireTransition(
                TaskStepStatus.fromStored(step.status), TaskStepStatus.COMPLETED,
            )
            val now = clock()
            check(dao.updateStep(step.copy(
                status = TaskStepStatus.COMPLETED.storedValue,
                acceptanceNote = acceptanceNote.take(MAX_NOTE_CHARS),
                acceptedBy = ACCEPTED_BY_USER, acceptedAt = now, completedAt = now, updatedAt = now,
            )) == 1)
            val allAccepted = dao.steps(plan.id).all { it.id == stepId || it.status == TaskStepStatus.COMPLETED.storedValue }
            dao.updatePlan(plan.copy(
                status = if (allAccepted) TaskPlanStatus.COMPLETED.storedValue else plan.status,
                currentStepId = null,
                nextAction = if (allAccepted) "计划已全部验收" else "等待下一个可执行步骤",
                updatedAt = now, completedAt = if (allAccepted) now else plan.completedAt,
            )) == 1
        }
    }

    suspend fun requestChanges(stepId: String, note: String): Boolean = withContext(Dispatchers.IO) {
        require(note.isNotBlank()) { "Change request must explain what to revise" }
        database.withTransaction {
            val step = requireStep(stepId)
            val plan = requirePlan(step.planId)
            if (plan.currentStepId != stepId) return@withTransaction false
            TaskStepStateMachine.requireTransition(
                TaskStepStatus.fromStored(step.status), TaskStepStatus.CHANGES_REQUESTED,
            )
            val now = clock()
            check(dao.updateStep(step.copy(
                status = TaskStepStatus.CHANGES_REQUESTED.storedValue,
                acceptanceNote = note.take(MAX_NOTE_CHARS), acceptedBy = null, acceptedAt = null,
                updatedAt = now,
            )) == 1)
            dao.updatePlan(plan.copy(
                currentStepId = null, nextAction = "按验收意见修改：${step.title}", updatedAt = now,
            )) == 1
        }
    }

    private suspend fun requirePlan(planId: String): TaskPlanEntity =
        requireNotNull(dao.plan(planId)) { "Unknown plan: $planId" }

    private suspend fun requireStep(stepId: String): TaskStepEntity =
        requireNotNull(dao.step(stepId)) { "Unknown plan step: $stepId" }

    private fun validateAcyclic(ids: List<String>, dependencies: List<List<String>>) {
        val visiting = mutableSetOf<String>()
        val visited = mutableSetOf<String>()
        val byId = ids.zip(dependencies).toMap()
        fun visit(id: String) {
            if (id in visited) return
            require(visiting.add(id)) { "Step dependencies must not contain cycles" }
            byId.getValue(id).forEach(::visit)
            visiting.remove(id)
            visited.add(id)
        }
        ids.forEach(::visit)
    }

    private fun TaskPlanEntity.toRecord(steps: List<TaskStepRecord> = emptyList()) = TaskPlanRecord(
        id = id, conversationKey = conversationKey, title = title, goal = goal,
        status = TaskPlanStatus.fromStored(status), contextSummary = contextSummary,
        currentStepId = currentStepId, nextAction = nextAction, revision = revision,
        createdAt = createdAt, updatedAt = updatedAt, completedAt = completedAt, steps = steps,
    )

    private fun TaskStepEntity.toRecord() = TaskStepRecord(
        id = id, planId = planId, position = position, title = title,
        completionCriteria = completionCriteria, status = TaskStepStatus.fromStored(status),
        dependsOnStepIds = dependencyIds(), subagentTaskId = subagentTaskId,
        executionSummary = executionSummary, evidenceRef = evidenceRef,
        acceptanceNote = acceptanceNote, acceptedBy = acceptedBy, acceptedAt = acceptedAt,
        createdAt = createdAt, updatedAt = updatedAt, completedAt = completedAt,
    )

    private fun TaskStepEntity.dependencyIds(): List<String> {
        val json = JSONArray(dependsOnJson)
        return List(json.length()) { index -> json.getString(index) }
    }

    private fun List<String>.toJson(): String = JSONArray(this).toString()

    companion object {
        private const val ACCEPTED_BY_USER = "user"
        private const val MAX_STEPS = 100
        private const val MAX_TITLE_CHARS = 240
        private const val MAX_GOAL_CHARS = 8_000
        private const val MAX_CONTEXT_CHARS = 32_000
        private const val MAX_ACTION_CHARS = 1_000
        private const val MAX_CRITERIA_CHARS = 4_000
        private const val MAX_SUMMARY_CHARS = 32_000
        private const val MAX_REFERENCE_CHARS = 2_000
        private const val MAX_NOTE_CHARS = 4_000

        fun from(context: Context): TaskMemoryQueueRepository =
            TaskMemoryQueueRepository(GattaDatabase.get(context.applicationContext))
    }
}
