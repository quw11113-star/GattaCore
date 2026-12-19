package io.gatta.core.agent.taskqueue

import android.content.Context
import androidx.room.Room
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.subagent.SubagentArtifact
import io.gatta.core.agent.subagent.SubagentParentQuestion
import io.gatta.core.agent.subagent.SubagentTaskRepository
import io.gatta.core.agent.subagent.SubagentTerminalEvent
import io.gatta.core.data.db.GattaDatabase
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TaskPlanToolsAndOrchestratorTest {

    @Test
    fun taskPlanToolLifecycleCreateLinkAndCompleteStepsAutonomously() = runBlocking {
        val context = RuntimeEnvironment.getApplication() as Context
        val database = Room.inMemoryDatabaseBuilder(context, GattaDatabase::class.java).build()
        try {
            val repo = TaskMemoryQueueRepository(database)
            val conv = "conv-plan-1"

            val createArgs = JSONObject()
                .put("action", "create")
                .put("title", "重构循环架构")
                .put("goal", "实现长任务下沉与异步协同")
                .put(
                    "steps",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("id", "step-1")
                                .put("title", "拆分数据库查询")
                                .put("completion_criteria", "DAO 增加会话计划查询"),
                        )
                        .put(
                            JSONObject()
                                .put("id", "step-2")
                                .put("title", "接入编排器")
                                .put("completion_criteria", "支持后台推进与子任务协同")
                                .put("depends_on", JSONArray().put("step-1")),
                        ),
                )
                .toString()

            val created = JSONObject(
                TaskPlanTools.execute(
                    conversationKey = conv,
                    call = AgentModelClient.ToolCall("c1", TaskPlanTools.TOOL_NAME, createArgs),
                    repository = repo,
                ).content,
            )
            assertTrue(created.getBoolean("ok"))
            val plan = created.getJSONObject("plan")
            assertEquals("active", plan.getString("status"))
            assertEquals(1, plan.getJSONArray("ready_step_ids").length())
            assertEquals("step-1", plan.getJSONArray("ready_step_ids").getString(0))

            // 依赖未满足时不允许启动 step-2
            val blockedStart = JSONObject(
                TaskPlanTools.execute(
                    conversationKey = conv,
                    call = AgentModelClient.ToolCall(
                        "c2",
                        TaskPlanTools.TOOL_NAME,
                        JSONObject().put("action", "start_step").put("step_id", "step-2").toString(),
                    ),
                    repository = repo,
                ).content,
            )
            assertFalse(blockedStart.getBoolean("ok"))
            assertEquals("STEP_NOT_READY", blockedStart.getString("code"))

            // 启动并关联 subagent 到 step-1
            val started = JSONObject(
                TaskPlanTools.execute(
                    conversationKey = conv,
                    call = AgentModelClient.ToolCall(
                        "c3",
                        TaskPlanTools.TOOL_NAME,
                        JSONObject()
                            .put("action", "start_step")
                            .put("step_id", "step-1")
                            .put("subagent_task_id", "task-dao-1")
                            .toString(),
                    ),
                    repository = repo,
                ).content,
            )
            assertTrue(started.getBoolean("ok"))
            val found = repo.findStepBySubagentTaskId("task-dao-1")
            assertNotNull(found)
            assertEquals("step-1", found!!.second.id)

            // 完成 step-1 -> step-2 变为就绪
            val done1 = JSONObject(
                TaskPlanTools.execute(
                    conversationKey = conv,
                    call = AgentModelClient.ToolCall(
                        "c4",
                        TaskPlanTools.TOOL_NAME,
                        JSONObject()
                            .put("action", "complete_step")
                            .put("step_id", "step-1")
                            .put("summary", "DAO 查询已就位")
                            .toString(),
                    ),
                    repository = repo,
                ).content,
            )
            assertTrue(done1.getBoolean("ok"))
            assertFalse(done1.getBoolean("plan_completed"))
            assertEquals("step-2", done1.getJSONObject("plan").getJSONArray("ready_step_ids").getString(0))

            // 完成 step-2 -> 整个计划自动变成 completed
            val done2 = JSONObject(
                TaskPlanTools.execute(
                    conversationKey = conv,
                    call = AgentModelClient.ToolCall(
                        "c5",
                        TaskPlanTools.TOOL_NAME,
                        JSONObject()
                            .put("action", "complete_step")
                            .put("step_id", "step-2")
                            .put("summary", "编排器完成")
                            .toString(),
                    ),
                    repository = repo,
                ).content,
            )
            assertTrue(done2.getBoolean("ok"))
            assertTrue(done2.getBoolean("plan_completed"))
            assertNull(repo.activePlanForConversation(conv))
        } finally {
            database.close()
        }
    }

    @Test
    fun coordinatorPausesPollingWhileSubagentsRunAndRoutesCompletionViaSteerOrWakeup() = runBlocking {
        val context = RuntimeEnvironment.getApplication() as Context
        val database = Room.inMemoryDatabaseBuilder(context, GattaDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val planRepo = TaskMemoryQueueRepository(database)
            val subRepo = SubagentTaskRepository(database.subagentTaskDao(), idFactory = { "sub-running-1" })
            val conv = "conv-coord-1"
            val sub = subRepo.create(conv, subagentType = "coder", title = "后台写代码", prompt = "do work")
            subRepo.claim(sub.id)

            var busy = false
            val dispatched = CopyOnWriteArrayList<String>()
            val steered = CopyOnWriteArrayList<String>()
            val goalStates = CopyOnWriteArrayList<Boolean>()

            val coordinator = LongTaskCoordinator(
                scope = scope,
                planRepositoryProvider = { planRepo },
                subagentRepositoryProvider = { subRepo },
                onGoalActiveChanged = { _, active -> goalStates += active },
                isGoalDoneReply = { it.contains("<!--GOAL_DONE-->") },
                stepDelayMs = 20L,
                completionBatchDebounceMs = 30L,
            )
            coordinator.attachBridge(
                object : ConversationDispatchBridge {
                    override fun isConversationBusy(conversationId: String): Boolean = busy
                    override fun dispatchHiddenTurn(conversationId: String, prompt: String): Boolean {
                        dispatched += prompt
                        return true
                    }
                    override fun trySteerSystem(conversationId: String, text: String): Boolean {
                        steered += text
                        return true
                    }
                    override fun syncGoalUiState(
                        conversationId: String,
                        goalText: String,
                        active: Boolean,
                        round: Int,
                        statusText: String,
                    ) = Unit
                },
            )

            coordinator.startGoal(conv, "完成全流程重构")
            delay(80L)
            assertEquals(1, dispatched.size)
            assertTrue(dispatched[0].startsWith("【目标】完成全流程重构"))

            // 第 1 轮结束时子任务仍在 running -> 不得空转发送第 2 轮，而是进入 waitingForSubagents
            coordinator.onConversationRunFinished(conv, "已派发子任务正在执行", ok = true, stoppedByUser = false)
            delay(100L)
            assertEquals(1, dispatched.size)
            assertTrue(coordinator.activeGoal(conv)?.waitingForSubagents == true)

            // 场景 A：主智能体空闲时子任务发回 ask_parent 请示 -> 自动唤醒并透传问题
            busy = false
            coordinator.onSubagentTerminalEvent(
                SubagentTerminalEvent(
                    taskId = sub.id,
                    conversationKey = conv,
                    subagentType = "coder",
                    title = "后台写代码",
                    status = "completed",
                    output = "请示主智能体",
                    error = "",
                    files = listOf(SubagentArtifact("/workspace/app.kt", "write_file", "linux", "user", 100L)),
                    parentQuestion = SubagentParentQuestion(
                        question = "要兼容旧版格式吗？",
                        options = listOf("兼容(推荐)", "不兼容"),
                        urgency = "blocking",
                    ),
                    completedAt = 1000L,
                ),
            )
            delay(100L)
            assertEquals(2, dispatched.size)
            assertTrue(dispatched[1].contains("【子智能体向主智能体请示】"))
            assertTrue(dispatched[1].contains("要兼容旧版格式吗？"))
            assertTrue(dispatched[1].contains("ask_user_question"))

            // 场景 B：主智能体正在忙碌时子任务完成 -> 走系统级 steering，不重开新 turn
            busy = true
            coordinator.onSubagentTerminalEvent(
                SubagentTerminalEvent(
                    taskId = "sub-2",
                    conversationKey = conv,
                    subagentType = "explore",
                    title = "调研接口",
                    status = "completed",
                    output = "已查清配置",
                    error = "",
                    files = emptyList(),
                    parentQuestion = null,
                    completedAt = 2000L,
                ),
            )
            delay(100L)
            assertEquals(2, dispatched.size)
            assertEquals(1, steered.size)
            assertTrue(steered[0].contains("sub-2"))

            // 场景 C：收到 <!--GOAL_DONE--> 标志 -> 自动终止循环
            coordinator.onConversationRunFinished(conv, "任务完成 <!--GOAL_DONE-->", ok = true, stoppedByUser = false)
            assertNull(coordinator.activeGoal(conv))
            assertTrue(goalStates.last() == false)
        } finally {
            scope.cancel()
            database.close()
        }
    }
}
