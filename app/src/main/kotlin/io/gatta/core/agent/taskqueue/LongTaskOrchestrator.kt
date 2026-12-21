package io.gatta.core.agent.taskqueue

import android.content.Context
import io.gatta.core.R
import io.gatta.core.agent.runtime.AgentExecutionService
import io.gatta.core.agent.runtime.AgentRuntimeService
import io.gatta.core.agent.subagent.AgentCollabStore
import io.gatta.core.agent.subagent.SubagentCompletionBus
import io.gatta.core.agent.subagent.SubagentDelivery
import io.gatta.core.agent.subagent.SubagentParentQuestion
import io.gatta.core.agent.subagent.SubagentTaskRecord
import io.gatta.core.agent.subagent.SubagentTaskRepository
import io.gatta.core.agent.subagent.SubagentTaskRuntime
import io.gatta.core.agent.subagent.SubagentTerminalEvent
import io.gatta.core.agent.tool.ToolAuthorizationHub
import io.gatta.core.ui.components.AgentGoalStore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** UI/调度宿主桥接接口：使后台编排器可以在不持有 Activity 的情况下投递隐藏唤醒或注入 steering。 */
internal interface ConversationDispatchBridge {
    fun isConversationBusy(conversationId: String): Boolean
    fun dispatchHiddenTurn(conversationId: String, prompt: String): Boolean
    fun trySteerSystem(conversationId: String, text: String): Boolean
    fun syncGoalUiState(
        conversationId: String,
        goalText: String,
        active: Boolean,
        round: Int,
        statusText: String = "",
    )
}

/**
 * 可测试的长任务与异步主从协同编排核心：
 * 1. 托管 GoalLoop 生命周期与推进（不再依赖 Compose 页面是否处于前台）；
 * 2. 若仍有活跃子智能体在后台执行且无未读结果，自动进入低功耗等待，绝不空转烧轮次；
 * 3. 监听 SubagentCompletionBus（400ms 同会话合批防抖），主运行中走系统级 steering，
 *    主空闲时自动唤醒主会话验收成果或回答子智能体 `ask_parent` 请示。
 */
internal class LongTaskCoordinator(
    private val scope: CoroutineScope,
    private val planRepositoryProvider: () -> TaskMemoryQueueRepository?,
    private val subagentRepositoryProvider: () -> SubagentTaskRepository?,
    private val radarEnabledProvider: () -> Boolean = { true },
    private val acquireLease: ((onStop: () -> Unit) -> Boolean)? = null,
    private val releaseLease: (() -> Unit)? = null,
    private val onGoalActiveChanged: (String, Boolean) -> Unit = { _, _ -> },
    private val isGoalDoneReply: (String) -> Boolean = Companion::defaultIsGoalDoneReply,
    private val stepDelayMs: Long = DEFAULT_STEP_DELAY_MS,
    private val completionBatchDebounceMs: Long = DEFAULT_BATCH_DEBOUNCE_MS,
    private val maxRounds: Int = AgentGoalStore.Goal.MAX_ROUNDS,
) {
    internal data class ActiveGoalSession(
        val conversationId: String,
        val goalText: String,
        val round: Int = 1,
        val active: Boolean = true,
        val waitingForSubagents: Boolean = false,
        val statusText: String = "",
    )

    @Volatile
    private var bridge: ConversationDispatchBridge? = null
    private val goals = ConcurrentHashMap<String, ActiveGoalSession>()
    /** 会话接力后的旧→新会话映射：旧会话里仍在跑的子智能体终态按别名改投到接力会话。 */
    private val handoffEventAliases = ConcurrentHashMap<String, String>()
    private val pendingAdvanceJobs = ConcurrentHashMap<String, Job>()
    private val pendingBatchLock = Any()
    private val pendingCompletionBatches = mutableMapOf<String, MutableList<SubagentTerminalEvent>>()
    private val pendingBatchJobs = ConcurrentHashMap<String, Job>()
    private val leaseHeld = AtomicBoolean(false)

    fun attachBridge(bridge: ConversationDispatchBridge) {
        this.bridge = bridge
        goals.values.forEach { session ->
            bridge.syncGoalUiState(
                conversationId = session.conversationId,
                goalText = session.goalText,
                active = session.active,
                round = session.round,
                statusText = session.statusText,
            )
        }
    }

    fun detachBridge(expected: ConversationDispatchBridge) {
        if (bridge === expected) bridge = null
    }

    fun activeGoal(conversationId: String): ActiveGoalSession? = goals[conversationId]

    /**
     * 会话自动接力（handoff）：源会话处于目标模式时，把目标闭环改挂到新会话。
     * 普通对话（没有活跃目标）返回 null，新会话保持对话模式。
     * 迁移成功后新会话立刻进入目标模式：免 0.6s 放行门控、轮次续接、后续换会话时继续跟随。
     */
    fun migrateGoalForHandoff(fromConversationId: String, toConversationId: String): ActiveGoalSession? {
        if (fromConversationId.isBlank() || toConversationId.isBlank()) return null
        if (fromConversationId == toConversationId) return null
        val previous = goals.remove(fromConversationId) ?: return null
        if (!previous.active) {
            goals[fromConversationId] = previous
            return null
        }
        pendingAdvanceJobs.remove(fromConversationId)?.cancel()
        onGoalActiveChanged(fromConversationId, false)
        bridge?.syncGoalUiState(fromConversationId, previous.goalText, false, previous.round, "")
        val moved = previous.copy(
            conversationId = toConversationId,
            waitingForSubagents = false,
            statusText = "已接手会话接力 · 继续第 ${previous.round} 轮",
        )
        goals[toConversationId] = moved
        handoffEventAliases[fromConversationId] = toConversationId
        onGoalActiveChanged(toConversationId, true)
        syncLease()
        bridge?.syncGoalUiState(toConversationId, moved.goalText, true, moved.round, moved.statusText)
        return moved
    }

    /** 会话接力后的目标模式首轮提示：保留交接单内容，同时让新会话续跑目标闭环。 */
    fun buildGoalHandoffContinuationPrompt(
        goalText: String,
        round: Int,
        continuationPrompt: String,
        plan: TaskPlanRecord?,
    ): String = buildString {
        append("【目标】").append(goalText.trim()).append("\n\n")
        append("这是长任务自动推进第 ").append(round.coerceAtLeast(1)).append(" 轮（会话接力后自动继承目标模式）。\n\n")
        append(continuationPrompt.trim()).append("\n\n")
        if (plan != null) {
            append(TaskPlanTools.buildPromptSnapshot(plan)).append("\n\n")
        }
        append("请继续按目标闭环推进；若所有目标步骤已完成且验证通过，在最终回复末尾原样输出 `<!--GOAL_DONE-->`；若已派发后台子智能体等待回执，请简短说明等待状态后结束本轮。")
    }.trimEnd()

    fun startGoal(conversationId: String, goalText: String) {
        val cleanGoal = goalText.trim()
        if (conversationId.isBlank() || cleanGoal.isEmpty()) return
        pendingAdvanceJobs.remove(conversationId)?.cancel()
        val session = ActiveGoalSession(
            conversationId = conversationId,
            goalText = cleanGoal,
            round = 1,
            active = true,
            waitingForSubagents = false,
            statusText = "正在推进第 1 轮…",
        )
        goals[conversationId] = session
        onGoalActiveChanged(conversationId, true)
        syncLease()
        bridge?.syncGoalUiState(conversationId, cleanGoal, true, 1, session.statusText)

        scope.launch {
            val plan = runCatching { planRepositoryProvider()?.activePlanForConversation(conversationId) }.getOrNull()
            val prompt = buildInitialGoalPrompt(cleanGoal, plan)
            val currentBridge = bridge
            if (currentBridge != null && currentBridge.isConversationBusy(conversationId)) {
                currentBridge.trySteerSystem(conversationId, "用户激活长期目标：$cleanGoal\n请立即按计划推进并在完成后结束。")
            } else {
                currentBridge?.dispatchHiddenTurn(conversationId, prompt)
            }
        }
    }

    fun stopGoal(conversationId: String, cancelPlan: Boolean = false) {
        if (conversationId.isBlank()) return
        pendingAdvanceJobs.remove(conversationId)?.cancel()
        val previous = goals.remove(conversationId)
        onGoalActiveChanged(conversationId, false)
        syncLease()
        if (previous != null) {
            bridge?.syncGoalUiState(conversationId, previous.goalText, false, previous.round, "")
        }
        if (cancelPlan) {
            scope.launch {
                val repo = planRepositoryProvider() ?: return@launch
                val activePlan = runCatching { repo.activePlanForConversation(conversationId) }.getOrNull() ?: return@launch
                runCatching { repo.cancelPlan(activePlan.id, "长任务已停止") }
            }
        }
    }

    fun clearGoal(conversationId: String, cancelPlan: Boolean = true) {
        stopGoal(conversationId, cancelPlan = cancelPlan)
        bridge?.syncGoalUiState(conversationId, "", false, 0, "")
    }

    fun stopAllGoals() {
        goals.keys.toList().forEach { stopGoal(it, cancelPlan = false) }
    }

    fun onConversationRunFinished(
        conversationId: String,
        content: String,
        ok: Boolean,
        stoppedByUser: Boolean,
    ) {
        val current = goals[conversationId] ?: return
        if (!current.active) return
        if (stoppedByUser || !ok || isGoalDoneReply(content) || current.round >= maxRounds) {
            clearGoal(conversationId, cancelPlan = false)
            return
        }
        pendingAdvanceJobs.remove(conversationId)?.cancel()
        lateinit var job: Job
        job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
            val plan = runCatching { planRepositoryProvider()?.activePlanForConversation(conversationId) }.getOrNull()
            // 检查是否还有未完工的持久化步骤（若刚新建并全部完成，activePlan 会变为空，此时不应立刻停，但若刚才还在追问卡片/未建表也允许继续）
            val recentSubagents = runCatching {
                subagentRepositoryProvider()?.recentForConversation(conversationId, limit = 16).orEmpty()
            }.getOrDefault(emptyList())
            val runningOrQueued = recentSubagents.filter { it.status == "queued" || it.status == "running" }
            val unreadTerminal = recentSubagents.filter { it.status !in ACTIVE_STATUSES && !it.resultRead }

            if (runningOrQueued.isNotEmpty() && unreadTerminal.isEmpty()) {
                val status = "等待 ${runningOrQueued.size} 个子智能体完成…"
                val waiting = current.copy(waitingForSubagents = true, statusText = status)
                goals[conversationId] = waiting
                bridge?.syncGoalUiState(conversationId, waiting.goalText, true, waiting.round, status)
                return@launch
            }

            if (stepDelayMs > 0L) delay(stepDelayMs)
            val latest = goals[conversationId] ?: return@launch
            if (!latest.active || bridge?.isConversationBusy(conversationId) == true) return@launch

            val nextRound = latest.round + 1
            if (nextRound > maxRounds) {
                clearGoal(conversationId, cancelPlan = false)
                return@launch
            }
            val planProgressText = plan?.let { p ->
                val done = p.steps.count { it.status == TaskStepStatus.COMPLETED }
                "计划进度 $done/${p.steps.size} · 第 $nextRound 轮"
            } ?: "正在推进第 $nextRound 轮…"
            val updated = latest.copy(
                round = nextRound,
                waitingForSubagents = false,
                statusText = planProgressText,
            )
            goals[conversationId] = updated
            bridge?.syncGoalUiState(conversationId, updated.goalText, true, nextRound, planProgressText)
            val nextPrompt = buildContinuationGoalPrompt(
                goalText = updated.goalText,
                round = nextRound,
                plan = plan,
                unreadSubagents = unreadTerminal,
            )
            bridge?.dispatchHiddenTurn(conversationId, nextPrompt)
            } finally {
                pendingAdvanceJobs.remove(conversationId, job)
            }
        }
        pendingAdvanceJobs[conversationId] = job
        job.start()
    }

    fun onSubagentTerminalEvent(event: SubagentTerminalEvent) {
        val targetKey = resolveHandoffEventConversation(event.conversationKey)
        val normalized = if (targetKey == event.conversationKey) event else event.copy(conversationKey = targetKey)
        if (normalized.conversationKey.isBlank()) return
        val key = normalized.conversationKey
        val scheduledJob: Job
        synchronized(pendingBatchLock) {
            pendingCompletionBatches.getOrPut(key) { mutableListOf() }.add(normalized)
            pendingBatchJobs.remove(key)?.cancel()
            lateinit var job: Job
            job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                try {
                    if (completionBatchDebounceMs > 0L) delay(completionBatchDebounceMs)
                    val batch = synchronized(pendingBatchLock) {
                        pendingCompletionBatches.remove(key)?.toList().orEmpty()
                    }
                    if (batch.isNotEmpty()) {
                        deliverSubagentBatch(key, batch)
                    }
                } finally {
                    pendingBatchJobs.remove(key, job)
                }
            }
            pendingBatchJobs[key] = job
            scheduledJob = job
        }
        scheduledJob.start()
    }

    /** 旧会话已把目标闭环交接给新会话时，把旧会话仍在途的子智能体回报改投到新会话。 */
    private fun resolveHandoffEventConversation(conversationKey: String): String {
        var current = conversationKey
        repeat(8) {
            val next = handoffEventAliases[current] ?: return current
            if (next == current || next.isBlank()) return current
            current = next
        }
        return current
    }

    private suspend fun deliverSubagentBatch(
        conversationId: String,
        batch: List<SubagentTerminalEvent>,
    ) {
        val currentBridge = bridge ?: return
        val goalSession = goals[conversationId]
        val hasParentQuestion = batch.any { it.parentQuestion != null }
        val shouldWakeIdle = hasParentQuestion ||
            (goalSession?.active == true) ||
            radarEnabledProvider()
        if (!currentBridge.isConversationBusy(conversationId) && !shouldWakeIdle) {
            return
        }

        val plan = runCatching { planRepositoryProvider()?.activePlanForConversation(conversationId) }.getOrNull()
        val planRepo = planRepositoryProvider()
        val linkedSteps = if (planRepo != null) {
            batch.associate { ev ->
                ev.taskId to runCatching { planRepo.findStepBySubagentTaskId(ev.taskId)?.second }.getOrNull()
            }
        } else {
            emptyMap()
        }

        val report = buildSubagentBatchReport(batch, linkedSteps, goalSession, plan)

        if (currentBridge.isConversationBusy(conversationId) && currentBridge.trySteerSystem(conversationId, report)) {
            return
        }

        // 若正挂在普通推进延时上，由本批完整结果直接唤醒推进，避免发两轮重叠请求。
        pendingAdvanceJobs.remove(conversationId)?.cancel()
        if (goalSession != null && goalSession.active) {
            val nextRound = (goalSession.round + 1).coerceAtMost(maxRounds)
            val nextStatus = if (hasParentQuestion) {
                "收到子智能体请示，主智能体处理中…"
            } else {
                "子智能体回报，第 $nextRound 轮验收…"
            }
            val updated = goalSession.copy(
                round = nextRound,
                waitingForSubagents = false,
                statusText = nextStatus,
            )
            goals[conversationId] = updated
            currentBridge.syncGoalUiState(conversationId, updated.goalText, true, nextRound, nextStatus)
        }
        currentBridge.dispatchHiddenTurn(conversationId, report)
    }

    private fun buildInitialGoalPrompt(goal: String, plan: TaskPlanRecord?): String = buildString {
        append("【目标】").append(goal).append("\n\n")
        append("这是长任务自动推进第 1 轮。\n")
        if (plan != null) {
            append(TaskPlanTools.buildPromptSnapshot(plan)).append("\n\n")
        }
        append("执行准则：\n")
        append("1. 若目标范围、偏好或验收标准仍存在明显歧义，先调用 `ask_user_question` 弹卡片一次性问清，不要自己闷头试错。\n")
        append("2. 涉及多阶段或可并行模块时，先调用 `task_plan(action=\"create\", ...)` 建立持久化步骤计划，并将可独立执行的模块并发派给多个 `subagent`，再用 `start_step`/`link_subagent` 绑定 `task_id`。\n")
        append("3. 子智能体会在后台独立执行并在完成或调用 `ask_parent` 时自动向你汇报；若已派完并发子智能体，本轮可直接说明当前派发与进度后结束。\n")
        append("4. 全部目标完成且核验无误时，在最终回复末尾单独另起一行原样输出 `<!--GOAL_DONE-->`（不要加代码块或反引号，也不要解释该标记，客户端会自动识别并隐藏）。")
    }

    private fun buildContinuationGoalPrompt(
        goalText: String,
        round: Int,
        plan: TaskPlanRecord?,
        unreadSubagents: List<SubagentTaskRecord>,
    ): String = buildString {
        append("【目标】").append(goalText).append("\n\n")
        append("这是长任务自动推进第 ").append(round).append(" 轮。\n")
        if (plan != null) {
            append(TaskPlanTools.buildPromptSnapshot(plan, unreadSubagents)).append("\n\n")
        }
        if (unreadSubagents.isNotEmpty()) {
            append("以下子智能体已有终态结果待验收，请优先调用 `subagent_task_result` 读取并核对产物：\n")
            unreadSubagents.forEach { t ->
                append("- task_id=").append(t.id).append(" | status=").append(t.status)
                    .append(" | title=").append(t.title).append('\n')
            }
            append('\n')
        }
        append("请推进当前可执行的实质步骤、验收已完成步骤并在全部确认完成后在最终回复末尾单独另起一行原样输出 `<!--GOAL_DONE-->`（不要加代码块或反引号，也不要解释该标记，客户端会自动识别并隐藏）；若已派发后台子智能体等待回执，请简短说明等待状态后结束本轮。")
    }

    private fun buildSubagentBatchReport(
        batch: List<SubagentTerminalEvent>,
        linkedSteps: Map<String, TaskStepRecord?>,
        goalSession: ActiveGoalSession?,
        plan: TaskPlanRecord?,
    ): String = buildString {
        append("[后台子智能体异步汇报 · 共 ").append(batch.size).append(" 项]\n\n")
        if (goalSession != null && goalSession.active) {
            append("当前长任务目标：").append(goalSession.goalText).append('\n')
        }
        if (plan != null) {
            append(TaskPlanTools.buildPromptSnapshot(plan)).append("\n\n")
        }
        batch.forEachIndexed { idx, ev ->
            append(idx + 1).append(". task_id=`").append(ev.taskId).append("`")
                .append(" | type=").append(ev.subagentType)
                .append(" | status=").append(ev.status)
            if (ev.title.isNotBlank()) append(" | title=").append(ev.title)
            linkedSteps[ev.taskId]?.let { step ->
                append(" | 关联计划步骤=[").append(step.id).append("] ").append(step.title)
            }
            append('\n')
            if (ev.error.isNotBlank()) {
                append("   异常信息：").append(ev.error.take(400)).append('\n')
            }
            val parsed = SubagentDelivery.split(ev.output)
            if (parsed.report.isNotBlank()) {
                append("   摘要：").append(parsed.report.take(900)).append('\n')
            }
            if (ev.files.isNotEmpty()) {
                append("   产出文件（").append(ev.files.size).append("）：")
                append(ev.files.take(6).joinToString("；") { "${it.path}(${it.environment.ifBlank { "android" }})" })
                if (ev.files.size > 6) append(" 等")
                append('\n')
            }
            ev.parentQuestion?.let { pq ->
                append("   【子智能体向主智能体请示】(").append(pq.urgency).append(")：").append(pq.question).append('\n')
                if (pq.context.isNotBlank()) append("   请示背景：").append(pq.context.take(500)).append('\n')
                if (pq.options.isNotEmpty()) append("   候选方案：").append(pq.options.joinToString(" / ")).append('\n')
            }
        }
        append("\n处理要求：\n")
        append("- 请调用 `subagent_task_result` 标记并读取完整结果，核验关键产出文件；若关联了 `task_plan` 步骤请同步更新 `complete_step` / `block_step`。\n")
        append("- 若包含【子智能体向主智能体请示】：能根据上下文自己拍板就直接调用 `subagent(resume_task_id=..., prompt=\"...\")` 回复并续跑；确实需要用户决策则先调 `ask_user_question` 弹卡片问用户，拿到答案后再 `resume_task_id` 续跑子智能体。\n")
        if (goalSession != null && goalSession.active) {
            append("- 若所有目标步骤已完成且验证通过，在最终回复末尾单独另起一行原样输出 `<!--GOAL_DONE-->`（不要加代码块或反引号，也不要解释该标记，客户端会自动识别并隐藏）。")
        }
    }.trimEnd()

    private fun syncLease() {
        val need = goals.values.any { it.active }
        if (need) {
            if (leaseHeld.compareAndSet(false, true)) {
                val granted = acquireLease?.invoke(::stopAllGoals) ?: false
                if (!granted) leaseHeld.set(false)
            }
        } else if (leaseHeld.compareAndSet(true, false)) {
            releaseLease?.invoke()
        }
    }

    companion object {
        private val ACTIVE_STATUSES = setOf("queued", "running")
        const val DEFAULT_STEP_DELAY_MS = 300L
        const val DEFAULT_BATCH_DEBOUNCE_MS = 400L

        fun defaultIsGoalDoneReply(raw: String): Boolean {
            val text = raw.trim()
            if (text.isEmpty()) return false
            if (io.gatta.core.agent.model.AssistantReplySanitizer.containsGoalDone(text)) return true
            val context = io.gatta.core.agent.runtime.AgentAppContext.resolve() ?: return false
            return text.contains(context.getString(R.string.acb_000)) ||
                text.contains(context.getString(R.string.acb_001)) ||
                text.contains(context.getString(R.string.acb_002))
        }
    }
}

/** 进程级长任务与异步主从协同单实例宿主，脱离 UI 生命周期存活。 */
internal object LongTaskOrchestrator {
    private const val LEASE_ID = "long-task-orchestrator"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)
    @Volatile
    private var appContext: Context? = null

    private val coordinator = LongTaskCoordinator(
        scope = scope,
        planRepositoryProvider = { appContext?.let(TaskMemoryQueueRepository::from) },
        subagentRepositoryProvider = { appContext?.let(SubagentTaskRuntime::repository) },
        radarEnabledProvider = { appContext?.let(AgentCollabStore::isBackgroundRadarEnabled) ?: true },
        acquireLease = { onStop ->
            val ctx = appContext ?: return@LongTaskCoordinator false
            AgentExecutionService.acquire(ctx, LEASE_ID, onStop = onStop)
        },
        releaseLease = { AgentExecutionService.release(LEASE_ID) },
        onGoalActiveChanged = { conversationId, active ->
            ToolAuthorizationHub.setGoalLoopActive(conversationId, active)
        },
    )

    fun start(context: Context) {
        appContext = context.applicationContext
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            SubagentCompletionBus.events.collect { event ->
                coordinator.onSubagentTerminalEvent(event)
            }
        }
    }

    fun attachBridge(bridge: ConversationDispatchBridge) = coordinator.attachBridge(bridge)

    fun detachBridge(bridge: ConversationDispatchBridge) = coordinator.detachBridge(bridge)

    fun startGoal(conversationId: String, goalText: String) = coordinator.startGoal(conversationId, goalText)

    /** 会话自动接力：源会话是目标模式时，把目标闭环迁到新会话；返回迁移后的目标会话状态，普通对话返回 null。 */
    fun migrateGoalForHandoff(
        fromConversationId: String,
        toConversationId: String,
    ): LongTaskCoordinator.ActiveGoalSession? =
        coordinator.migrateGoalForHandoff(fromConversationId, toConversationId)

    fun buildGoalHandoffContinuationPrompt(
        goalText: String,
        round: Int,
        continuationPrompt: String,
        plan: TaskPlanRecord?,
    ): String = coordinator.buildGoalHandoffContinuationPrompt(
        goalText = goalText,
        round = round,
        continuationPrompt = continuationPrompt,
        plan = plan,
    )

    fun stopGoal(conversationId: String, cancelPlan: Boolean = false) =
        coordinator.stopGoal(conversationId, cancelPlan)

    fun clearGoal(conversationId: String, cancelPlan: Boolean = true) =
        coordinator.clearGoal(conversationId, cancelPlan)

    fun isGoalActive(conversationId: String?): Boolean =
        conversationId != null && coordinator.activeGoal(conversationId)?.active == true

    fun activeGoalText(conversationId: String?): String? =
        conversationId?.let { coordinator.activeGoal(it)?.goalText }?.takeIf(String::isNotBlank)

    fun onConversationRunFinished(
        conversationId: String,
        content: String,
        ok: Boolean,
        stoppedByUser: Boolean,
    ) = coordinator.onConversationRunFinished(conversationId, content, ok, stoppedByUser)
}
