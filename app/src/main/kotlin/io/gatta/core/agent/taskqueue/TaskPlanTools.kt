package io.gatta.core.agent.taskqueue

import android.content.Context
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentToolSchema
import io.gatta.core.agent.subagent.SubagentTaskRecord
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** 主智能体管理持久化长任务计划（task_plans / task_plan_steps）的工具与上下文快照构建器。 */
internal object TaskPlanTools {
    const val TOOL_NAME = "task_plan"
    const val SNAPSHOT_HEADER = "[长任务计划快照 · 系统状态同步]"
    val names = setOf(TOOL_NAME)

    fun appendSchemas(tools: JSONArray) {
        tools.put(schema())
    }

    fun schema(): JSONObject {
        val stepSchema = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject()
                    .put("id", JSONObject().put("type", "string").put("description", "可选自定义步骤 ID（便于 depends_on 引用），留空自动生成。"))
                    .put("title", JSONObject().put("type", "string").put("description", "简短步骤标题。"))
                    .put("completion_criteria", JSONObject().put("type", "string").put("description", "该步骤的明确验收标准。"))
                    .put(
                        "depends_on",
                        JSONObject()
                            .put("type", "array")
                            .put("items", JSONObject().put("type", "string"))
                            .put("description", "可选前置依赖步骤 ID 列表。"),
                    ),
            )
            .put("required", JSONArray().put("title").put("completion_criteria"))

        return AgentToolSchema.function(
            name = TOOL_NAME,
            description =
                "创建并持久化当前会话的长任务结构化计划（支持步骤 DAG 依赖与子智能体 task_id 绑定），跨轮次和上下文压缩保持进度不丢失。" +
                    "遇到包含 3 个以上阶段或需要多个子智能体协作的复杂长任务时，先用 action=\"create\" 建表再按依赖并行/分步推进，" +
                    "派发子智能体后用 start_step/link_subagent 绑定 task_id，验收后用 complete_step 标记完成。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "action",
                            JSONObject()
                                .put("type", "string")
                                .put(
                                    "enum",
                                    JSONArray(
                                        listOf(
                                            "create",
                                            "status",
                                            "start_step",
                                            "link_subagent",
                                            "complete_step",
                                            "block_step",
                                            "update_context",
                                            "finish",
                                            "cancel",
                                        ),
                                    ),
                                )
                                .put("description", "操作类型。"),
                        )
                        .put("title", JSONObject().put("type", "string").put("description", "计划标题（create 必填）。"))
                        .put("goal", JSONObject().put("type", "string").put("description", "总体目标与最终交付标准（create 必填）。"))
                        .put("steps", JSONObject().put("type", "array").put("items", stepSchema).put("description", "步骤列表（create 必填）。"))
                        .put("step_id", JSONObject().put("type", "string").put("description", "目标步骤 ID。"))
                        .put("subagent_task_id", JSONObject().put("type", "string").put("description", "关联的后台子智能体 task_id。"))
                        .put("summary", JSONObject().put("type", "string").put("description", "步骤执行结果或总体总结。"))
                        .put("evidence_ref", JSONObject().put("type", "string").put("description", "关键产出路径或验证依据。"))
                        .put("reason", JSONObject().put("type", "string").put("description", "阻塞或取消原因。"))
                        .put("context_summary", JSONObject().put("type", "string").put("description", "压缩上下文后仍需保留的全局摘要。"))
                        .put("next_action", JSONObject().put("type", "string").put("description", "下一步行动说明。")),
                )
                .put("required", JSONArray().put("action"))
                .put("additionalProperties", false),
        )
    }

    fun execute(
        context: Context,
        conversationKey: String,
        call: AgentModelClient.ToolCall,
    ): AgentModelClient.ToolResult = execute(
        conversationKey = conversationKey,
        call = call,
        repository = TaskMemoryQueueRepository.from(context),
    )

    internal fun execute(
        conversationKey: String,
        call: AgentModelClient.ToolCall,
        repository: TaskMemoryQueueRepository,
    ): AgentModelClient.ToolResult {
        if (conversationKey.isBlank()) {
            return failure("CONVERSATION_UNAVAILABLE", "当前运行没有可用的会话身份，无法操作任务计划")
        }
        val args = runCatching { JSONObject(call.argumentsJson.ifBlank { "{}" }) }.getOrNull()
            ?: return failure("INVALID_ARGUMENTS", "task_plan 参数必须是合法的 JSON 对象")
        val action = args.optString("action").trim().lowercase()
        if (action.isEmpty()) return failure("INVALID_ARGUMENTS", "缺少 action 参数")

        return runCatching {
            when (action) {
                "create" -> handleCreate(conversationKey, args, repository)
                "status" -> handleStatus(conversationKey, repository)
                "start_step" -> handleStartStep(conversationKey, args, repository)
                "link_subagent" -> handleLinkSubagent(conversationKey, args, repository)
                "complete_step" -> handleCompleteStep(conversationKey, args, repository)
                "block_step" -> handleBlockStep(conversationKey, args, repository)
                "update_context" -> handleUpdateContext(conversationKey, args, repository)
                "finish" -> handleFinish(conversationKey, args, repository)
                "cancel" -> handleCancel(conversationKey, args, repository)
                else -> failure("UNKNOWN_ACTION", "未知的 task_plan action：$action")
            }
        }.getOrElse { error ->
            failure("TASK_PLAN_ERROR", error.message ?: error.javaClass.simpleName)
        }
    }

    private fun handleCreate(
        conversationKey: String,
        args: JSONObject,
        repository: TaskMemoryQueueRepository,
    ): AgentModelClient.ToolResult {
        val title = args.optString("title").trim()
        val goal = args.optString("goal").trim()
        val stepsArr = args.optJSONArray("steps")
            ?: return failure("INVALID_ARGUMENTS", "create 需要提供非空的 steps 数组")
        val drafts = buildList {
            for (i in 0 until stepsArr.length()) {
                val obj = stepsArr.optJSONObject(i) ?: continue
                val stepTitle = obj.optString("title").trim()
                val criteria = obj.optString("completion_criteria").trim()
                val customId = obj.optString("id").trim()
                val depsArr = obj.optJSONArray("depends_on")
                val deps = if (depsArr == null) emptyList() else {
                    (0 until depsArr.length()).mapNotNull { idx ->
                        depsArr.optString(idx)?.trim()?.takeIf(String::isNotEmpty)
                    }
                }
                if (stepTitle.isNotEmpty() && criteria.isNotEmpty()) {
                    add(
                        TaskStepDraft(
                            id = customId,
                            title = stepTitle,
                            completionCriteria = criteria,
                            dependsOnStepIds = deps,
                        ),
                    )
                }
            }
        }
        if (title.isEmpty() || goal.isEmpty() || drafts.isEmpty()) {
            return failure("INVALID_ARGUMENTS", "create 需要提供有效的 title、goal 和 steps")
        }
        val contextSummary = args.optString("context_summary").trim()
        val created = runBlocking {
            repository.createAndActivatePlan(
                conversationKey = conversationKey,
                title = title,
                goal = goal,
                steps = drafts,
                contextSummary = contextSummary,
            )
        }
        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", true)
                .put("action", "create")
                .put("plan", planToJson(created))
                .toString(),
        )
    }

    private fun handleStatus(
        conversationKey: String,
        repository: TaskMemoryQueueRepository,
    ): AgentModelClient.ToolResult {
        val plan = runBlocking { repository.activePlanForConversation(conversationKey) }
            ?: return AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", true)
                    .put("action", "status")
                    .put("has_active_plan", false)
                    .toString(),
            )
        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", true)
                .put("action", "status")
                .put("has_active_plan", true)
                .put("plan", planToJson(plan))
                .toString(),
        )
    }

    private fun handleStartStep(
        conversationKey: String,
        args: JSONObject,
        repository: TaskMemoryQueueRepository,
    ): AgentModelClient.ToolResult {
        val stepId = args.optString("step_id").trim()
        if (stepId.isEmpty()) return failure("INVALID_ARGUMENTS", "start_step 需要提供 step_id")
        val subagentTaskId = args.optString("subagent_task_id").trim().takeIf { it.isNotEmpty() }
        val activePlan = runBlocking { repository.activePlanForConversation(conversationKey) }
            ?: return failure("NO_ACTIVE_PLAN", "当前会话没有活跃的任务计划")
        if (activePlan.steps.none { it.id == stepId }) {
            return failure("STEP_NOT_FOUND", "当前计划中不存在步骤 $stepId")
        }
        val started = runBlocking { repository.startStep(stepId, subagentTaskId) }
            ?: return failure("STEP_NOT_READY", "步骤 $stepId 当前无法启动（可能前置依赖未完成或状态不允许）")
        val updated = runBlocking { repository.plan(activePlan.id) } ?: activePlan
        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", true)
                .put("action", "start_step")
                .put("started_step_id", started.id)
                .put("plan", planToJson(updated))
                .toString(),
        )
    }

    private fun handleLinkSubagent(
        conversationKey: String,
        args: JSONObject,
        repository: TaskMemoryQueueRepository,
    ): AgentModelClient.ToolResult {
        val stepId = args.optString("step_id").trim()
        val taskId = args.optString("subagent_task_id").trim()
        if (stepId.isEmpty() || taskId.isEmpty()) {
            return failure("INVALID_ARGUMENTS", "link_subagent 需要提供 step_id 与 subagent_task_id")
        }
        val activePlan = runBlocking { repository.activePlanForConversation(conversationKey) }
            ?: return failure("NO_ACTIVE_PLAN", "当前会话没有活跃的任务计划")
        if (activePlan.steps.none { it.id == stepId }) {
            return failure("STEP_NOT_FOUND", "当前计划中不存在步骤 $stepId")
        }
        val linked = runBlocking { repository.linkStepSubagent(stepId, taskId) }
        if (!linked) return failure("LINK_FAILED", "无法关联子智能体任务 $taskId")
        val updated = runBlocking { repository.plan(activePlan.id) } ?: activePlan
        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", true)
                .put("action", "link_subagent")
                .put("step_id", stepId)
                .put("subagent_task_id", taskId)
                .put("plan", planToJson(updated))
                .toString(),
        )
    }

    private fun handleCompleteStep(
        conversationKey: String,
        args: JSONObject,
        repository: TaskMemoryQueueRepository,
    ): AgentModelClient.ToolResult {
        val stepId = args.optString("step_id").trim()
        if (stepId.isEmpty()) return failure("INVALID_ARGUMENTS", "complete_step 需要提供 step_id")
        val summary = args.optString("summary").trim()
        val evidenceRef = args.optString("evidence_ref").trim()
        val activePlan = runBlocking { repository.activePlanForConversation(conversationKey) }
            ?: return failure("NO_ACTIVE_PLAN", "当前会话没有活跃的任务计划")
        if (activePlan.steps.none { it.id == stepId }) {
            return failure("STEP_NOT_FOUND", "当前计划中不存在步骤 $stepId")
        }
        val updated = runBlocking { repository.completeStepAutonomously(stepId, summary, evidenceRef) }
            ?: return failure("STEP_COMPLETE_FAILED", "无法完成步骤 $stepId")
        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", true)
                .put("action", "complete_step")
                .put("completed_step_id", stepId)
                .put("plan_completed", updated.status == TaskPlanStatus.COMPLETED)
                .put("plan", planToJson(updated))
                .toString(),
        )
    }

    private fun handleBlockStep(
        conversationKey: String,
        args: JSONObject,
        repository: TaskMemoryQueueRepository,
    ): AgentModelClient.ToolResult {
        val stepId = args.optString("step_id").trim()
        val reason = args.optString("reason").trim().ifBlank { "执行受阻" }
        if (stepId.isEmpty()) return failure("INVALID_ARGUMENTS", "block_step 需要提供 step_id")
        val activePlan = runBlocking { repository.activePlanForConversation(conversationKey) }
            ?: return failure("NO_ACTIVE_PLAN", "当前会话没有活跃的任务计划")
        if (activePlan.steps.none { it.id == stepId }) {
            return failure("STEP_NOT_FOUND", "当前计划中不存在步骤 $stepId")
        }
        val updated = runBlocking { repository.markStepBlocked(stepId, reason) }
            ?: return failure("STEP_BLOCK_FAILED", "无法标记步骤 $stepId 为阻塞")
        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", true)
                .put("action", "block_step")
                .put("plan", planToJson(updated))
                .toString(),
        )
    }

    private fun handleUpdateContext(
        conversationKey: String,
        args: JSONObject,
        repository: TaskMemoryQueueRepository,
    ): AgentModelClient.ToolResult {
        val activePlan = runBlocking { repository.activePlanForConversation(conversationKey) }
            ?: return failure("NO_ACTIVE_PLAN", "当前会话没有活跃的任务计划")
        val summary = args.optString("context_summary").ifBlank { activePlan.contextSummary }
        val nextAction = args.optString("next_action").ifBlank { activePlan.nextAction }
        runBlocking { repository.updateContext(activePlan.id, summary, nextAction) }
        val updated = runBlocking { repository.plan(activePlan.id) } ?: activePlan
        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", true)
                .put("action", "update_context")
                .put("plan", planToJson(updated))
                .toString(),
        )
    }

    private fun handleFinish(
        conversationKey: String,
        args: JSONObject,
        repository: TaskMemoryQueueRepository,
    ): AgentModelClient.ToolResult {
        val activePlan = runBlocking { repository.activePlanForConversation(conversationKey) }
            ?: return failure("NO_ACTIVE_PLAN", "当前会话没有活跃的任务计划")
        val summary = args.optString("summary").trim()
        val done = runBlocking { repository.completePlan(activePlan.id, summary) }
        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", done)
                .put("action", "finish")
                .put("plan_id", activePlan.id)
                .toString(),
        )
    }

    private fun handleCancel(
        conversationKey: String,
        args: JSONObject,
        repository: TaskMemoryQueueRepository,
    ): AgentModelClient.ToolResult {
        val activePlan = runBlocking { repository.activePlanForConversation(conversationKey) }
            ?: return failure("NO_ACTIVE_PLAN", "当前会话没有活跃的任务计划")
        val reason = args.optString("reason").trim().ifBlank { "用户或主智能体取消计划" }
        val cancelled = runBlocking { repository.cancelPlan(activePlan.id, reason) }
        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", cancelled)
                .put("action", "cancel")
                .put("plan_id", activePlan.id)
                .toString(),
        )
    }

    fun planToJson(plan: TaskPlanRecord): JSONObject {
        val completedIds = plan.steps
            .filter { it.status == TaskStepStatus.COMPLETED }
            .mapTo(mutableSetOf()) { it.id }
        val readyIds = plan.steps
            .filter {
                it.status in setOf(TaskStepStatus.PENDING, TaskStepStatus.CHANGES_REQUESTED) &&
                    it.dependsOnStepIds.all { dep -> dep in completedIds }
            }
            .map { it.id }
        return JSONObject()
            .put("plan_id", plan.id)
            .put("title", plan.title)
            .put("goal", plan.goal)
            .put("status", plan.status.storedValue)
            .put("completed_steps", completedIds.size)
            .put("total_steps", plan.steps.size)
            .put("context_summary", plan.contextSummary)
            .put("next_action", plan.nextAction)
            .put("ready_step_ids", JSONArray(readyIds))
            .put(
                "steps",
                JSONArray().also { arr ->
                    plan.steps.forEach { step ->
                        arr.put(
                            JSONObject()
                                .put("step_id", step.id)
                                .put("position", step.position + 1)
                                .put("title", step.title)
                                .put("status", step.status.storedValue)
                                .put("completion_criteria", step.completionCriteria)
                                .put("depends_on", JSONArray(step.dependsOnStepIds))
                                .put("subagent_task_id", step.subagentTaskId ?: JSONObject.NULL)
                                .put("execution_summary", step.executionSummary)
                                .put("evidence_ref", step.evidenceRef),
                        )
                    }
                },
            )
    }

    fun buildPromptSnapshot(
        plan: TaskPlanRecord,
        recentSubagents: List<SubagentTaskRecord> = emptyList(),
    ): String {
        val completedIds = plan.steps
            .filter { it.status == TaskStepStatus.COMPLETED }
            .mapTo(mutableSetOf()) { it.id }
        val subagentById = recentSubagents.associateBy { it.id }
        return buildString {
            append(SNAPSHOT_HEADER).append('\n')
            append("计划：").append(plan.title)
                .append("（进度 ").append(completedIds.size).append('/').append(plan.steps.size)
                .append("，状态=").append(plan.status.storedValue).append("）\n")
            append("总目标：").append(plan.goal.take(400)).append('\n')
            if (plan.contextSummary.isNotBlank()) {
                append("上下文备忘：").append(plan.contextSummary.take(600)).append('\n')
            }
            append("步骤清单：\n")
            plan.steps.forEach { step ->
                val ready = step.status in setOf(TaskStepStatus.PENDING, TaskStepStatus.CHANGES_REQUESTED) &&
                    step.dependsOnStepIds.all { it in completedIds }
                val tag = when {
                    step.status == TaskStepStatus.COMPLETED -> "已完成"
                    step.status == TaskStepStatus.IN_PROGRESS -> "进行中"
                    step.status == TaskStepStatus.BLOCKED -> "阻塞"
                    ready -> "就绪可启动"
                    else -> step.status.storedValue
                }
                append("- [").append(step.id).append("] #").append(step.position + 1)
                    .append(' ').append(step.title)
                    .append(" (").append(tag).append(')')
                step.subagentTaskId?.takeIf { it.isNotBlank() }?.let { taskId ->
                    val status = subagentById[taskId]?.status
                    append(" -> subagent=").append(taskId)
                    if (!status.isNullOrBlank()) append('[').append(status).append(']')
                }
                append('\n')
            }
        }.trimEnd()
    }

    private fun failure(code: String, message: String) = AgentModelClient.ToolResult(
        JSONObject().put("ok", false).put("code", code).put("message", message).toString(),
    )
}
