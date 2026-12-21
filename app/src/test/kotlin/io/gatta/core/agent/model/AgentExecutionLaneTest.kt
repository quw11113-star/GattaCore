package io.gatta.core.agent.model

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentExecutionLaneTest {

    @Test
    fun `router classifies lightweight query as FAST and refactor request as DEEP_ASYNC`() {
        val fast = AgentExecutionLaneRouter.classify("这个变量名是什么意思？")
        assertEquals(ExecutionLane.FAST, fast.lane)
        assertTrue(fast.slimTools)

        val deep = AgentExecutionLaneRouter.classify("放后台帮我把整个项目的网络层重构成协程架构")
        assertEquals(ExecutionLane.DEEP_ASYNC, deep.lane)
        assertFalse(deep.slimTools)

        val activeLong = AgentExecutionLaneRouter.classify("继续", hasActiveLongTask = true)
        assertEquals(ExecutionLane.DEEP_ASYNC, activeLong.lane)

        val standard = AgentExecutionLaneRouter.classify("帮我修复登录页的一个崩溃")
        assertEquals(ExecutionLane.STANDARD, standard.lane)
    }

    @Test
    fun `router escalates FAST to STANDARD and DEEP_ASYNC as complexity grows`() {
        assertEquals(
            ExecutionLane.FAST,
            AgentExecutionLaneRouter.shouldEscalate(ExecutionLane.FAST, completedRounds = 2, editedFilesCount = 1, toolCallsCount = 3),
        )
        assertEquals(
            ExecutionLane.STANDARD,
            AgentExecutionLaneRouter.shouldEscalate(ExecutionLane.FAST, completedRounds = 4, editedFilesCount = 1, toolCallsCount = 4),
        )
        assertEquals(
            ExecutionLane.DEEP_ASYNC,
            AgentExecutionLaneRouter.shouldEscalate(ExecutionLane.STANDARD, completedRounds = 5, editedFilesCount = 5, toolCallsCount = 10),
        )
        assertEquals(
            ExecutionLane.DEEP_ASYNC,
            AgentExecutionLaneRouter.shouldEscalate(ExecutionLane.DEEP_ASYNC, completedRounds = 1, editedFilesCount = 0, toolCallsCount = 1),
        )
    }

    @Test
    fun `filterToolsForFastLane strips heavy orchestration tools while keeping fast essentials`() {
        val all = JSONArray().apply {
            put(tool("read_file"))
            put(tool("grep_files"))
            put(tool("repo_map"))
            put(tool("spawn_subagent"))
            put(tool("task_plan"))
            put(tool("handoff_session"))
            put(tool("generate_image"))
        }
        val slim = AgentExecutionLaneRouter.filterToolsForFastLane(all)
        val names = (0 until slim.length()).map { slim.getJSONObject(it).getJSONObject("function").getString("name") }
        assertEquals(listOf("read_file", "grep_files", "repo_map"), names)
    }

    @Test
    fun `pinned working state round-trips through JSON and renders prompt block`() {
        val state = PinnedWorkingState("迁移网络层到协程")
        state.recordContractNote("ApiClient.fetch() -> suspend fun fetch()")
        state.recordModifiedFile("src/ApiClient.kt", "改为 suspend")
        state.recordVerifiedFact("core 模块编译通过")
        state.recordDeadEnd("不要使用 runBlocking 包装，会死锁主线程")

        val restored = PinnedWorkingState.fromJson(state.toJson())
        val block = restored.toPromptBlock()
        assertTrue(block.contains("迁移网络层到协程"))
        assertTrue(block.contains("ApiClient.fetch() -> suspend fun fetch()"))
        assertTrue(block.contains("src/ApiClient.kt"))
        assertTrue(block.contains("core 模块编译通过"))
        assertTrue(block.contains("不要使用 runBlocking 包装"))
    }

    private fun tool(name: String): JSONObject = JSONObject()
        .put("type", "function")
        .put("function", JSONObject().put("name", name))
}
