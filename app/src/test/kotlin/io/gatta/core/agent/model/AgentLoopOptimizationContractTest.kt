package io.gatta.core.agent.model

import io.gatta.core.agent.runtime.AgentRunController
import io.gatta.core.agent.tool.AgentToolCatalog
import io.gatta.core.agent.tool.AgentToolGroupRouter
import io.gatta.core.agent.tool.ToolCatalogSlot
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopOptimizationContractTest {

    @Test
    fun expandedParallelReadLanesAllowReadOnlyAndBlockMutatingActions() {
        val parallelTools = listOf(
            AgentModelClient.ToolCall("c1", "read_image", "{}"),
            AgentModelClient.ToolCall("c2", "subagent_task_result", "{}"),
            AgentModelClient.ToolCall("c3", "onion_fetch", "{}"),
            AgentModelClient.ToolCall("c4", "task_plan", """{"action":"get"}"""),
            AgentModelClient.ToolCall("c5", "gdrive_rclone", """{"action":"list","source":"gdrive:/"}"""),
            AgentModelClient.ToolCall("c6", "gdrive_rclone", """{"action":"listremotes"}"""),
            AgentModelClient.ToolCall("c7", "gdrive_rclone", """{"action":"about","source":"gdrive:"}"""),
            AgentModelClient.ToolCall("c8", "gdrive_rclone", """{"action":"check","source":"a","destination":"b"}"""),
        )
        parallelTools.forEach { call ->
            assertNotNull("Expected parallel lane for ${call.name} ${call.argumentsJson}", AgentLoopSafety.parallelExecutionLane(call))
        }

        val serialTools = listOf(
            AgentModelClient.ToolCall("s1", "task_plan", """{"action":"set"}"""),
            AgentModelClient.ToolCall("s2", "gdrive_rclone", """{"action":"sync","source":"a","destination":"b"}"""),
            AgentModelClient.ToolCall("s3", "gdrive_rclone", """{"action":"authorize","source":"gdrive"}"""),
        )
        serialTools.forEach { call ->
            assertNull("Expected serial execution for ${call.name} ${call.argumentsJson}", AgentLoopSafety.parallelExecutionLane(call))
        }
    }

    @Test
    fun routerFiltersDisabledGroupsAndSupportsBatchUnlockAndRejectsDisabledPc() {
        val filtered = AgentToolGroupRouter.catalogText { slot -> slot != ToolCatalogSlot.PC }
        assertFalse(filtered.contains("- pc ·"))
        assertTrue(filtered.contains("- files ·"))

        val provider = ScriptedProvider(
            assistant(
                finishReason = "tool_calls",
                toolCalls = listOf(toolCall("list-1", AgentToolGroupRouter.LIST_TOOL_GROUPS, "{}")),
            ),
            assistant(
                finishReason = "tool_calls",
                toolCalls = listOf(toolCall("use-pc", AgentToolGroupRouter.USE_TOOL_GROUP, """{"group":"pc"}""")),
            ),
            assistant(
                finishReason = "tool_calls",
                toolCalls = listOf(
                    toolCall("use-batch", AgentToolGroupRouter.USE_TOOL_GROUP, """{"groups":["files","web","pc"]}"""),
                ),
            ),
            assistant(content = "all set", finishReason = "stop"),
        )

        val result = AgentModelClient.complete(
            config = modelConfig().copy(terminalTools = true),
            prompt = "test router",
            additionalTools = JSONArray().also { AgentToolGroupRouter.declare(it) },
            toolExecutor = AgentModelClient.ToolExecutor { AgentModelClient.ToolResult("""{"ok":true}""") },
            provider = provider,
        )
        assertEquals("all set", result.content)

        val listReceipt = JSONObject(provider.requests[1].lastToolContent())
        assertTrue(listReceipt.getBoolean("ok"))
        assertFalse(listReceipt.getString("groups").contains("- pc ·"))

        val disabledReceipt = JSONObject(provider.requests[2].lastToolContent())
        assertFalse(disabledReceipt.getBoolean("ok"))
        assertEquals("GROUP_DISABLED", disabledReceipt.getString("code"))

        val batchReceipt = JSONObject(provider.requests[3].lastToolContent())
        assertTrue(batchReceipt.getBoolean("ok"))
        assertEquals(listOf("files", "web"), batchReceipt.getJSONArray("unlocked").toStringList())
        assertEquals(listOf("pc"), batchReceipt.getJSONArray("disabled").toStringList())
    }

    @Test
    fun malformedArgumentsJsonIsRejectedExplicitlyWithoutExecutingTool() {
        var executed = false
        val provider = ScriptedProvider(
            assistant(
                finishReason = "tool_calls",
                toolCalls = listOf(toolCall("bad-json", "get_current_context", "{broken")),
            ),
            assistant(content = "fixed", finishReason = "stop"),
        )
        val messages = JSONArray().put(AgentConversationCodec.userTextMessage("hi"))
        val loop = AgentLoop(
            config = modelConfig().copy(autoCompactionEnabled = false),
            messages = messages,
            tools = AgentToolCatalog.build(terminalTools = false, browserTools = false),
            provider = provider,
            toolExecutor = AgentModelClient.ToolExecutor {
                executed = true
                AgentModelClient.ToolResult("""{"ok":true}""")
            },
            runController = AgentRunController(),
            traceFormatter = AgentTraceFormatter(),
            onEvent = {},
        )
        assertEquals("fixed", loop.run().content)
        assertFalse("toolExecutor must not run when arguments JSON is malformed", executed)
        val receipt = JSONObject(provider.requests[1].lastToolContent())
        assertFalse(receipt.getBoolean("ok"))
        assertEquals("INVALID_ARGUMENTS_JSON", receipt.getString("code"))
    }

    private fun JSONArray.lastToolContent(): String {
        for (i in length() - 1 downTo 0) {
            val obj = getJSONObject(i)
            if (obj.optString("role") == "tool") return obj.getString("content")
        }
        error("No tool message found")
    }

    private fun JSONArray.toStringList(): List<String> =
        (0 until length()).map { getString(it) }

    private class ScriptedProvider(
        private vararg val responses: JSONObject,
    ) : AgentProviderClient {
        override val id: String = "scripted"
        override val capabilities: ProviderCapabilities = ProviderCapabilities(
            endpoint = EndpointKind.CHAT_COMPLETIONS,
            streamingText = true,
            streamingToolCalls = true,
            imageInput = true,
            toolResultImages = false,
            strictTools = false,
            parallelToolCalls = false,
        )
        val requests = mutableListOf<JSONArray>()
        private var index = 0

        override fun complete(
            request: ProviderRequest,
            runController: AgentRunController,
            onEvent: (ProviderEvent) -> Unit,
        ): ProviderResponse {
            requests += JSONArray(request.messages.toString())
            val response = responses.getOrNull(index) ?: error("Missing scripted response ${index + 1}")
            index += 1
            return ProviderResponse(response)
        }
    }

    private fun modelConfig(): AgentModelClient.ModelConfig =
        AgentModelClient.ModelConfig(
            baseUrl = "https://example.invalid/v1",
            apiKey = "test-key",
            model = "test-model",
            contextWindow = 128_000,
            systemPrompt = "",
            browserTools = false,
        )

    private fun assistant(
        content: String = "",
        finishReason: String,
        toolCalls: List<JSONObject> = emptyList(),
    ): JSONObject =
        JSONObject()
            .put("role", "assistant")
            .put("content", content)
            .put("finish_reason", finishReason)
            .also { if (toolCalls.isNotEmpty()) it.put("tool_calls", JSONArray(toolCalls)) }

    private fun toolCall(id: String, name: String, arguments: String): JSONObject =
        JSONObject()
            .put("id", id)
            .put("type", "function")
            .put("function", JSONObject().put("name", name).put("arguments", arguments))
}
