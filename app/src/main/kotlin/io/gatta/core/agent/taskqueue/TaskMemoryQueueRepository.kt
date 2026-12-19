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

    // ------------------------------------------------------------------
    // 自主长任务编排扩展（零 DB 迁移，复用 task_plans / task_plan_steps）
    // ------------------------------------------------------------------

    suspend fun activePlanForConversation(conversationKey: String): TaskPlanRecord? = withContext(Dispatchers.IO) {
        if (conversationKey.isBlank()) return@withContext null
        dao.activePlanForConversation(conversationKey.trim())?.let { plan ->
            plan.toRecord(dao.steps(plan.id).map { it.toRecord() })
        }
    }

    fun observeActivePlanForConversation(conversationKey: String): Flow<TaskPlanRecord?> =
        dao.observeActivePlanForConversation(conversationKey.trim())
            .map { plan -> plan?.let { p -> p.toRecord(dao.steps(p.id).map { it.toRecord() }) } }
            .flowOn(Dispatchers.IO)

    suspend fun findStepBySubagentTaskId(subagentTaskId: String): Pair<TaskPlanRecord, TaskStepRecord>? =
        withContext(Dispatchers.IO) {
            if (subagentTaskId.isBlank()) return@withContext null
            val step = dao.stepBySubagentTaskId(subagentTaskId.trim()) ?: return@withContext null
            val plan = dao.plan(step.planId) ?: return@withContext null
            val steps = dao.steps(plan.id).map { it.toRecord() }
            plan.toRecord(steps) to step.toRecord()
        }

    /** 取消同会话旧的未完成计划，创建并立即激活新的自主长任务计划。 */
    suspend fun createAndActivatePlan(
        conversationKey: String,
        title: String,
        goal: String,
        steps: List<TaskStepDraft>,
        contextSummary: String = "",
    ): TaskPlanRecord = withContext(Dispatchers.IO) {
        val key = conversationKey.trim()
        require(key.isNotBlank()) { "conversationKey must not be blank" }
        require(title.isNotBlank() && title.length <= MAX_TITLE_CHARS) { "Invalid plan title" }
        require(goal.isNotBlank() && goal.length <= MAX_GOAL_CHARS) { "Invalid plan goal" }
        require(steps.isNotEmpty() && steps.size <= MAX_STEPS) { "A plan needs 1..$MAX_STEPS steps" }
        val now = clock()
        val planId = idFactory()
        val stepIds = steps.map { draft -> draft.id.trim().ifBlank { idFactory() } }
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
            conversationKey = key,
            title = title.trim(),
            goal = goal.trim(),
            status = TaskPlanStatus.ACTIVE.storedValue,
            contextSummary = contextSummary.take(MAX_CONTEXT_CHARS),
            nextAction = "推进首批就绪步骤",
            createdAt = now,
            updatedAt = now,
        )
        val rows = steps.mapIndexed { index, draft ->
            TaskStepEntity(
                id = stepIds[index],
                planId = planId,
                position = index,
                title = draft.title.trim(),
                completionCriteria = draft.completionCriteria.trim(),
                status = TaskStepStatus.PENDING.storedValue,
                dependsOnJson = draft.dependsOnStepIds.toJson(),
                createdAt = now,
                updatedAt = now,
            )
        }
        database.withTransaction {
            dao.activePlansForConversation(key).forEach { stale ->
                dao.updatePlan(
                    stale.copy(
                        status = TaskPlanStatus.CANCELLED.storedValue,
                        currentStepId = null,
                        nextAction = "已被新计划替换",
                        updatedAt = now,
                    ),
                )
            }
            dao.insertPlan(plan)
            dao.insertSteps(rows)
        }
        plan.toRecord(rows.map { it.toRecord() })
    }

    /** 按步骤 ID 启动（支持多步骤各自绑定子智能体并行执行）。 */
    suspend fun startStep(stepId: String, subagentTaskId: String? = null): TaskStepRecord? =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val step = requireStep(stepId)
                val plan = requirePlan(step.planId)
                if (TaskPlanStatus.fromStored(plan.status) != TaskPlanStatus.ACTIVE) {
                    return@withTransaction null
                }
                val from = TaskStepStatus.fromStored(step.status)
                if (from !in setOf(TaskStepStatus.PENDING, TaskStepStatus.CHANGES_REQUESTED, TaskStepStatus.BLOCKED)) {
                    return@withTransaction null
                }
                val steps = dao.steps(plan.id)
                val completed = steps.filter { it.status == TaskStepStatus.COMPLETED.storedValue }.map { it.id }.toSet()
                if (!step.dependencyIds().all { it in completed }) {
                    return@withTransaction null
                }
                val now = clock()
                val updated = step.copy(
                    status = TaskStepStatus.IN_PROGRESS.storedValue,
                    subagentTaskId = subagentTaskId?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_REFERENCE_CHARS)
                        ?: step.subagentTaskId,
                    acceptanceNote = "",
                    updatedAt = now,
                )
                check(dao.updateStep(updated) == 1)
                dao.updatePlan(
                    plan.copy(
                        currentStepId = plan.currentStepId ?: step.id,
                        nextAction = step.title,
                        updatedAt = now,
                    ),
                )
                updated.toRecord()
            }
        }

    suspend fun linkStepSubagent(stepId: String, subagentTaskId: String): Boolean =
        withContext(Dispatchers.IO) {
            val cleanTaskId = subagentTaskId.trim()
            if (cleanTaskId.isEmpty()) return@withContext false
            database.withTransaction {
                val step = requireStep(stepId)
                val now = clock()
                dao.updateStep(
                    step.copy(
                        subagentTaskId = cleanTaskId.take(MAX_REFERENCE_CHARS),
                        updatedAt = now,
                    ),
                ) == 1
            }
        }

    /** 主智能体验收步骤后自主标记完成；若全部步骤均已完成则自动结束计划。 */
    suspend fun completeStepAutonomously(
        stepId: String,
        summary: String,
        evidenceRef: String = "",
    ): TaskPlanRecord? = withContext(Dispatchers.IO) {
        database.withTransaction {
            val step = requireStep(stepId)
            val plan = requirePlan(step.planId)
            val currentStatus = TaskStepStatus.fromStored(step.status)
            if (currentStatus == TaskStepStatus.CANCELLED) return@withTransaction null
            val now = clock()
            val updatedStep = step.copy(
                status = TaskStepStatus.COMPLETED.storedValue,
                executionSummary = summary.ifBlank { step.executionSummary }.take(MAX_SUMMARY_CHARS),
                evidenceRef = evidenceRef.ifBlank { step.evidenceRef }.take(MAX_REFERENCE_CHARS),
                acceptedBy = ACCEPTED_BY_AGENT,
                acceptedAt = now,
                completedAt = now,
                updatedAt = now,
            )
            check(dao.updateStep(updatedStep) == 1)
            val allSteps = dao.steps(plan.id)
            val allCompleted = allSteps.all { it.id == stepId || it.status == TaskStepStatus.COMPLETED.storedValue }
            val nextInProgress = allSteps.firstOrNull {
                it.id != stepId && it.status == TaskStepStatus.IN_PROGRESS.storedValue
            }?.id
            val updatedPlan = plan.copy(
                status = if (allCompleted) TaskPlanStatus.COMPLETED.storedValue else plan.status,
                currentStepId = nextInProgress,
                nextAction = if (allCompleted) "计划步骤已全部完成" else "等待下一个可执行步骤",
                updatedAt = now,
                completedAt = if (allCompleted) now else plan.completedAt,
            )
            dao.updatePlan(updatedPlan)
            updatedPlan.toRecord(allSteps.map { if (it.id == stepId) updatedStep.toRecord() else it.toRecord() })
        }
    }

    suspend fun markStepBlocked(stepId: String, reason: String): TaskPlanRecord? =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val step = requireStep(stepId)
                val plan = requirePlan(step.planId)
                val currentStatus = TaskStepStatus.fromStored(step.status)
                if (currentStatus == TaskStepStatus.COMPLETED || currentStatus == TaskStepStatus.CANCELLED) {
                    return@withTransaction null
                }
                val now = clock()
                val updatedStep = step.copy(
                    status = TaskStepStatus.BLOCKED.storedValue,
                    acceptanceNote = reason.take(MAX_NOTE_CHARS),
                    updatedAt = now,
                )
                check(dao.updateStep(updatedStep) == 1)
                val allSteps = dao.steps(plan.id)
                val nextInProgress = allSteps.firstOrNull {
                    it.id != stepId && it.status == TaskStepStatus.IN_PROGRESS.storedValue
                }?.id
                val updatedPlan = plan.copy(
                    currentStepId = nextInProgress,
                    nextAction = "步骤阻塞：${step.title}",
                    updatedAt = now,
                )
                dao.updatePlan(updatedPlan)
                updatedPlan.toRecord(allSteps.map { if (it.id == stepId) updatedStep.toRecord() else it.toRecord() })
            }
        }

    suspend fun completePlan(planId: String, summary: String = ""): Boolean =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val plan = requirePlan(planId)
                val status = TaskPlanStatus.fromStored(plan.status)
                if (status == TaskPlanStatus.COMPLETED || status == TaskPlanStatus.CANCELLED) {
                    return@withTransaction false
                }
                val now = clock()
                dao.updatePlan(
                    plan.copy(
                        status = TaskPlanStatus.COMPLETED.storedValue,
                        contextSummary = if (summary.isNotBlank()) summary.take(MAX_CONTEXT_CHARS) else plan.contextSummary,
                        currentStepId = null,
                        nextAction = "计划已完成",
                        updatedAt = now,
                        completedAt = now,
                    ),
                ) == 1
            }
        }

    suspend fun cancelPlan(planId: String, reason: String = "已取消"): Boolean =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val plan = requirePlan(planId)
                val status = TaskPlanStatus.fromStored(plan.status)
                if (status == TaskPlanStatus.COMPLETED || status == TaskPlanStatus.CANCELLED) {
                    return@withTransaction false
                }
                val now = clock()
                dao.updatePlan(
                    plan.copy(
                        status = TaskPlanStatus.CANCELLED.storedValue,
                        currentStepId = null,
                        nextAction = reason.take(MAX_ACTION_CHARS),
                        updatedAt = now,
                    ),
                ) == 1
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
        private const val ACCEPTED_BY_AGENT = "agent"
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
