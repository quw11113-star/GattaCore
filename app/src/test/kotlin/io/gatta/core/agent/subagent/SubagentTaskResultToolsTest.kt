package io.gatta.core.agent.subagent

import android.content.Context
import androidx.room.Room
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.data.db.GattaDatabase
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SubagentTaskResultToolsTest {
    @Test
    fun declaresListAndReadToolsWithTaskIdRequiredForRead() {
        val schemas = JSONArray().also(SubagentTaskResultTools::appendSchemas)
        val names = (0 until schemas.length()).map { index ->
            schemas.getJSONObject(index).getJSONObject("function").getString("name")
        }
        assertEquals(listOf("subagent_tasks", "subagent_task_result"), names)
        val readParameters = schemas.getJSONObject(1).getJSONObject("function").getJSONObject("parameters")
        assertEquals("task_id", readParameters.getJSONArray("required").getString(0))
        assertFalse(readParameters.getBoolean("additionalProperties"))

        val requirementsProjected = io.gatta.core.agent.tool.AgentToolRequirements.project(schemas, rootAvailable = true)
        val projectedNames = (0 until requirementsProjected.length()).map { index ->
            requirementsProjected.getJSONObject(index).getJSONObject("function").getString("name")
        }.toSet()
        assertEquals(setOf("subagent_tasks", "subagent_task_result"), projectedNames)
        assertTrue(io.gatta.core.agent.tool.AgentToolRequirements.rootRequirement(SubagentTaskResultTools.LIST_NAME) ==
            io.gatta.core.agent.tool.RootRequirement.NONE)
        assertTrue(io.gatta.core.agent.tool.AgentToolRequirements.rootRequirement(SubagentTaskResultTools.READ_NAME) ==
            io.gatta.core.agent.tool.RootRequirement.NONE)
    }

    @Test
    fun resultToolsAreNotAvailableToChildProfiles() {
        assertFalse(SubagentProfile.EXPLORE.isToolAllowed(SubagentTaskResultTools.LIST_NAME))
        assertFalse(SubagentProfile.CODER.isToolAllowed(SubagentTaskResultTools.READ_NAME))
        assertFalse(SubagentProfile.PLAN.isToolAllowed(SubagentTaskResultTools.LIST_NAME))
    }

    @Test
    fun listAndReadAreConversationScopedAndReadMarksTerminalResult() = runBlocking {
        val context = RuntimeEnvironment.getApplication() as Context
        val database = Room.inMemoryDatabaseBuilder(context, GattaDatabase::class.java).build()
        try {
            var clock = 100L
            val dao = database.subagentTaskDao()
            val repository = SubagentTaskRepository(dao, clock = { clock }, idFactory = { "task-owned" })
            val owned = repository.create(
                parentConversationKey = "conversation-A", subagentType = "coder",
                title = "inspect source", prompt = "inspect source",
            )
            repository.claim(owned.id)
            clock = 200L
            repository.complete(owned.id, "verified result")

            val foreignRepository = SubagentTaskRepository(dao, clock = { clock }, idFactory = { "task-foreign" })
            val foreign = foreignRepository.create(
                parentConversationKey = "conversation-B", subagentType = "explore",
                title = "private result", prompt = "private result",
            )
            foreignRepository.claim(foreign.id)
            clock = 300L
            foreignRepository.complete(foreign.id, "must not leak")

            val listed = JSONObject(SubagentTaskResultTools.execute(
                conversationKey = "conversation-A",
                toolCall = AgentModelClient.ToolCall("list-call", SubagentTaskResultTools.LIST_NAME, "{}"),
                repository = repository,
            ).content)
            assertTrue(listed.optBoolean("ok"))
            assertEquals(1, listed.getJSONArray("tasks").length())
            assertEquals(owned.id, listed.getJSONArray("tasks").getJSONObject(0).getString("task_id"))

            val read = JSONObject(SubagentTaskResultTools.execute(
                conversationKey = "conversation-A",
                toolCall = AgentModelClient.ToolCall(
                    "read-call", SubagentTaskResultTools.READ_NAME,
                    JSONObject().put("task_id", owned.id).toString(),
                ),
                repository = repository,
            ).content)
            assertTrue(read.optBoolean("ok"))
            assertEquals("verified result", read.getString("output"))
            assertTrue(read.getBoolean("result_read"))

            val denied = JSONObject(SubagentTaskResultTools.execute(
                conversationKey = "conversation-A",
                toolCall = AgentModelClient.ToolCall(
                    "foreign-call", SubagentTaskResultTools.READ_NAME,
                    JSONObject().put("task_id", foreign.id).toString(),
                ),
                repository = repository,
            ).content)
            assertFalse(denied.optBoolean("ok"))
            assertEquals("SUBAGENT_TASK_NOT_FOUND", denied.getString("code"))
            assertFalse(dao.get(foreign.id)!!.resultRead)
        } finally {
            database.close()
        }
    }

    @Test
    fun listAndReadExposeStructuredProducedFiles() = runBlocking {
        val context = RuntimeEnvironment.getApplication() as Context
        val database = Room.inMemoryDatabaseBuilder(context, GattaDatabase::class.java).build()
        try {
            val repository = SubagentTaskRepository(database.subagentTaskDao(), idFactory = { "task-files" })
            val task = repository.create(
                parentConversationKey = "conversation-files",
                subagentType = "coder",
                title = "generate report",
                prompt = "write report",
            )
            repository.claim(task.id)
            val composed = SubagentDelivery.compose(
                "已生成分析报告。",
                listOf(SubagentArtifact("/workspace/analysis.md", "write_file", "linux", "user", 512L)),
            )
            repository.complete(task.id, composed)

            val listed = JSONObject(SubagentTaskResultTools.execute(
                conversationKey = "conversation-files",
                toolCall = AgentModelClient.ToolCall("list-call", SubagentTaskResultTools.LIST_NAME, "{}"),
                repository = repository,
            ).content)
            val item = listed.getJSONArray("tasks").getJSONObject(0)
            assertEquals(1, item.getInt("file_count"))
            assertEquals("/workspace/analysis.md", item.getJSONArray("files").getString(0))
            assertTrue(item.getBoolean("has_output"))

            val read = JSONObject(SubagentTaskResultTools.execute(
                conversationKey = "conversation-files",
                toolCall = AgentModelClient.ToolCall(
                    "read-call", SubagentTaskResultTools.READ_NAME,
                    JSONObject().put("task_id", task.id).toString(),
                ),
                repository = repository,
            ).content)
            assertEquals(1, read.getInt("file_count"))
            val fileObj = read.getJSONArray("files").getJSONObject(0)
            assertEquals("/workspace/analysis.md", fileObj.getString("path"))
            assertEquals("linux", fileObj.getString("environment"))
            assertEquals(512L, fileObj.getLong("size_bytes"))
            assertFalse(read.getBoolean("needs_parent_reply"))
        } finally {
            database.close()
        }
    }

    @Test
    fun listAndReadExposeParentQuestionFromAskParent() = runBlocking {
        val context = RuntimeEnvironment.getApplication() as Context
        val database = Room.inMemoryDatabaseBuilder(context, GattaDatabase::class.java).build()
        try {
            val repository = SubagentTaskRepository(database.subagentTaskDao(), idFactory = { "task-ask" })
            val task = repository.create(
                parentConversationKey = "conversation-ask",
                subagentType = "coder",
                title = "clarify output format",
                prompt = "export data",
            )
            repository.claim(task.id)
            val question = SubagentParentQuestion(
                question = "导出 CSV 还是 JSON？",
                context = "数据共 1200 行",
                options = listOf("JSON", "CSV"),
                urgency = "blocking",
            )
            repository.complete(task.id, SubagentDelivery.compose("等待格式拍板。", emptyList(), question))

            val listed = JSONObject(SubagentTaskResultTools.execute(
                conversationKey = "conversation-ask",
                toolCall = AgentModelClient.ToolCall("list-ask", SubagentTaskResultTools.LIST_NAME, "{}"),
                repository = repository,
            ).content)
            val item = listed.getJSONArray("tasks").getJSONObject(0)
            assertTrue(item.getBoolean("needs_parent_reply"))
            assertEquals("导出 CSV 还是 JSON？", item.getJSONObject("parent_question").getString("question"))

            val read = JSONObject(SubagentTaskResultTools.execute(
                conversationKey = "conversation-ask",
                toolCall = AgentModelClient.ToolCall(
                    "read-ask",
                    SubagentTaskResultTools.READ_NAME,
                    JSONObject().put("task_id", task.id).toString(),
                ),
                repository = repository,
            ).content)
            assertTrue(read.getBoolean("needs_parent_reply"))
            assertEquals("blocking", read.getJSONObject("parent_question").getString("urgency"))
            assertEquals("导出 CSV 还是 JSON？", read.getJSONObject("parent_question").getString("question"))
        } finally {
            database.close()
        }
    }
}
