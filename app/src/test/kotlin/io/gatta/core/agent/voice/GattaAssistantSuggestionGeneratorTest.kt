package io.gatta.core.agent.voice

import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentProviderClient
import io.gatta.core.agent.model.EndpointKind
import io.gatta.core.agent.model.ProviderCapabilities
import io.gatta.core.agent.model.ProviderEvent
import io.gatta.core.agent.model.ProviderReasoning
import io.gatta.core.agent.model.ProviderRequest
import io.gatta.core.agent.model.ProviderRequestPurpose
import io.gatta.core.agent.model.ProviderResponse
import io.gatta.core.agent.runtime.AgentRunController
import io.gatta.core.data.model.ProviderSourceTypes
import io.gatta.core.data.model.ReasoningEffort
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GattaAssistantSuggestionGeneratorTest {
    private val generator = GattaAssistantSuggestionGenerator(loadConfig = { null })

    @Test
    fun parsesJsonStrippingThinkDraftAndHandlesObjectAndTruncatedArrays() {
        val withThink = """
            <think>先考虑 [方向1] 和 [方向2]</think>
            ```json
            ["直接改代码", "先看风险点", "对比两套方案"]
            ```
        """.trimIndent()
        assertEquals(listOf("直接改代码", "先看风险点", "对比两套方案"), generator.parse(withThink))

        val wrappedObject = """{"suggestions": [{"text": "Explain step 2"}, {"prompt": "Compare both options"}]}"""
        assertEquals(listOf("Explain step 2", "Compare both options"), generator.parse(wrappedObject))

        val truncated = """["先备份再清理", "只删旧脚本", "还没说完的半句"""
        assertEquals(listOf("先备份再清理", "只删旧脚本"), generator.parse(truncated))

        val bulletedWithLead = """
            以下是推荐追问：
            1. 帮我跑一遍测试
            2. 换成表格对比
            3. 先不要提交
        """.trimIndent()
        assertEquals(listOf("帮我跑一遍测试", "换成表格对比", "先不要提交"), generator.parse(bulletedWithLead))
    }

    @Test
    fun appliesLanguageAwareLengthLimits() {
        val longEnglish = "Compare the trade-offs between option A and option B"
        assertTrue(longEnglish.length in 27..56)
        val parsed = generator.parse("""["$longEnglish", "ok", "x"]""")
        assertEquals(listOf(longEnglish, "ok"), parsed)

        val tooLongChinese = "这是一个明显超过二十四个汉字上限所以应该被过滤掉的超长中文建议文本"
        assertEquals(emptyList<String>(), generator.parse("""["$tooLongChinese"]"""))
    }

    @Test
    fun buildInputStripsFileHeaderPreprocessContextAndKeepsHeadAndTail() {
        val longReply = "HEAD_MARKER " + "中间内容".repeat(400) + " TAIL_QUESTION_要不要直接清理？"
        val prompt = """
            # Files mentioned by the user:

            ## demo.kt: /workspace/demo.kt

            ## My request:
            检查这个文件

            <input_context source="auto-preprocess">
            - 当前时间：2026-12-20 16:30
            </input_context>
        """.trimIndent()

        val input = generator.buildInput(
            SuggestionTurn(
                prompt = prompt,
                reply = "$longReply\n<!--GOAL_DONE-->",
                recentTurns = listOf("上一轮问题" to "上一轮结论"),
                usedTools = listOf("read_file", "terminal"),
                surface = SuggestionSurface.CHAT,
                roleplay = false,
            ),
        )
        assertTrue(input.contains("[附件: demo.kt] 检查这个文件"))
        assertFalse(input.contains("/workspace/demo.kt"))
        assertFalse(input.contains("auto-preprocess"))
        assertTrue(input.contains("HEAD_MARKER"))
        assertTrue(input.contains("TAIL_QUESTION_要不要直接清理？"))
        assertFalse(input.contains("GOAL_DONE"))
        assertTrue(input.contains("tools=\"read_file,terminal\""))
        assertTrue(input.contains("<recent_turns>"))
    }

    @Test
    fun acceptsUnknownFinishReasonAndRejectsToolUse() = runBlocking {
        val cfg = AgentModelClient.ModelConfig(
            baseUrl = "http://localhost:1234/v1",
            apiKey = "test",
            model = "local-model",
            systemPrompt = "",
        )
        val unknownFinishGen = GattaAssistantSuggestionGenerator(
            loadConfig = { cfg },
            providerFor = { fakeProvider(content = """["继续排查", "回滚改动", "看日志"]""", finishReason = "") },
        )
        assertEquals(listOf("继续排查", "回滚改动", "看日志"), unknownFinishGen.generate(SuggestionTurn("hi", "done")))

        val toolUseGen = GattaAssistantSuggestionGenerator(
            loadConfig = { cfg },
            providerFor = { fakeProvider(content = """["不应该被返回"]""", finishReason = "tool_calls") },
        )
        assertEquals(emptyList<String>(), toolUseGen.generate(SuggestionTurn("hi", "done")))

        var capturedPurpose: ProviderRequestPurpose? = null
        val purposeCheckGen = GattaAssistantSuggestionGenerator(
            loadConfigForModel = { cfg },
            providerFor = {
                object : AgentProviderClient {
                    override val id = "fake"
                    override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, false, false, false, false, false)
                    override fun complete(request: ProviderRequest, runController: AgentRunController, onEvent: (ProviderEvent) -> Unit): ProviderResponse {
                        capturedPurpose = request.purpose
                        return ProviderResponse(JSONObject().put("content", """["好的"]""").put("finish_reason", "stop"))
                    }
                }
            },
        )
        assertEquals(listOf("好的"), purposeCheckGen.generate(SuggestionTurn("hi", "done"), modelId = "m1"))
        assertEquals(ProviderRequestPurpose.SUGGESTIONS, capturedPurpose)
    }

    @Test
    fun lightweightConfigDowngradesKnownProvidersWithoutCapabilities() {
        val deepseek = AgentModelClient.ModelConfig(
            baseUrl = "https://api.deepseek.com/v1",
            apiKey = "k",
            model = "deepseek-v4-flash",
            providerSourceType = ProviderSourceTypes.DEEPSEEK,
            systemPrompt = "",
            thinkingEnabled = true,
            reasoningEffort = ReasoningEffort.HIGH,
        )
        val dsLight = ProviderReasoning.lightweightConfig(deepseek)
        assertEquals(ReasoningEffort.OFF, dsLight.reasoningEffort)
        assertFalse(dsLight.thinkingEnabled)

        val o3 = AgentModelClient.ModelConfig(
            baseUrl = "https://api.openai.com/v1",
            apiKey = "k",
            model = "o3-mini",
            providerSourceType = ProviderSourceTypes.OPENAI,
            systemPrompt = "",
            thinkingEnabled = true,
            reasoningEffort = ReasoningEffort.HIGH,
        )
        val o3Light = ProviderReasoning.lightweightConfig(o3)
        assertEquals(ReasoningEffort.LOW, o3Light.reasoningEffort)
        assertTrue(o3Light.thinkingEnabled)

        val custom = AgentModelClient.ModelConfig(
            baseUrl = "https://custom.example.com/v1",
            apiKey = "k",
            model = "my-model",
            providerSourceType = ProviderSourceTypes.CUSTOM,
            systemPrompt = "",
            thinkingEnabled = true,
            reasoningEffort = ReasoningEffort.DEFAULT,
        )
        val customLight = ProviderReasoning.lightweightConfig(custom)
        assertEquals(ReasoningEffort.DEFAULT, customLight.reasoningEffort)
        assertFalse(customLight.thinkingEnabled)
    }

    private fun fakeProvider(content: String, finishReason: String): AgentProviderClient =
        object : AgentProviderClient {
            override val id = "fake"
            override val capabilities = ProviderCapabilities(
                endpoint = EndpointKind.CHAT_COMPLETIONS,
                streamingText = true,
                streamingToolCalls = false,
                imageInput = false,
                toolResultImages = false,
                strictTools = false,
                parallelToolCalls = false,
            )

            override fun complete(
                request: ProviderRequest,
                runController: AgentRunController,
                onEvent: (ProviderEvent) -> Unit,
            ): ProviderResponse = ProviderResponse(
                JSONObject()
                    .put("role", "assistant")
                    .put("content", content)
                    .put("finish_reason", finishReason),
            )
        }
}
