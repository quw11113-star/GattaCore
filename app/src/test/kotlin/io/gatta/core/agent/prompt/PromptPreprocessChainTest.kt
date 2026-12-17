package io.gatta.core.agent.prompt

import io.gatta.core.agent.memory.AgentMemoryContext
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentPromptBuilder
import io.gatta.core.agent.skill.SkillContext
import java.time.ZoneId
import java.time.ZonedDateTime
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptPreprocessChainTest {
    private class FixedPreprocessor(
        override val id: String,
        private val block: String,
        override val prefsKey: String? = null,
    ) : PromptPreprocessor {
        override fun process(input: PromptPreprocessInput): String? = block
    }

    private class ThrowingPreprocessor(override val id: String) : PromptPreprocessor {
        override val prefsKey: String? = null
        override fun process(input: PromptPreprocessInput): String? = error("预处理器内部故障")
    }

    @Test
    fun emptyChainReturnsTheOriginalTextByteForByte() {
        val text = "  现在几点了，帮我看下"
        val result = PromptPreprocessChain.EMPTY.apply(PromptPreprocessInput(text))
        assertEquals(text, result.text)
        assertFalse(result.outcome.injected)
        assertEquals(0, result.outcome.chars)
    }

    @Test
    fun injectedBlockOnlyTouchesTheCurrentUserMessage() {
        val plain = promptMessages(PromptPreprocessChain.EMPTY, null)
        val injected = promptMessages(
            chain = PromptPreprocessChain(listOf(FixedPreprocessor("time", "当前时间：2026-11-29 13:45"))),
            input = PromptPreprocessInput(userText = "现在几点"),
        )

        // 系统提示与历史的字节不能因为注入而变化：它们都在请求前缀里，一动就整段掉缓存。
        assertEquals(plain.systemContents(), injected.systemContents())
        assertEquals(plain.roles(), injected.roles())
        assertEquals(
            plain.getJSONObject(plain.length() - 2).getString("content"),
            injected.getJSONObject(injected.length() - 2).getString("content"),
        )
        assertEquals(
            "现在几点",
            plain.getJSONObject(plain.length() - 1).getString("content"),
        )

        val tail = injected.getJSONObject(injected.length() - 1).getString("content")
        assertTrue(tail.startsWith("现在几点"))
        assertTrue(tail.contains("<input_context source=\"auto-preprocess\">"))
        assertTrue(tail.contains("不是用户发言"))
        assertTrue(tail.contains("当前时间：2026-11-29 13:45"))
        assertTrue(tail.endsWith("</input_context>"))
    }

    @Test
    fun blocksAppearInRegistrationOrder() {
        val result = PromptPreprocessChain(
            listOf(
                FixedPreprocessor("first", "第一块内容"),
                FixedPreprocessor("second", "第二块内容"),
            ),
        ).apply(PromptPreprocessInput("问题"))
        assertEquals(listOf("first", "second"), result.outcome.appliedIds)
        assertTrue(result.text.indexOf("第一块内容") < result.text.indexOf("第二块内容"))
    }

    @Test
    fun budgetKeepsEarlierBlocksWholeAndTruncatesTheLastOne() {
        val chain = PromptPreprocessChain(
            preprocessors = listOf(
                FixedPreprocessor("a", "甲".repeat(100)),
                FixedPreprocessor("b", "乙".repeat(400)),
                FixedPreprocessor("c", "丙".repeat(400)),
            ),
            budgetChars = 300,
        )
        val result = chain.apply(PromptPreprocessInput("问题"))

        assertTrue(result.text.contains("甲".repeat(100)))
        assertTrue(result.text.contains(PromptPreprocessChain.TRUNCATION_MARK))
        // 超预算的那条不再整段塞进来，尾巴上的第三条直接跳过。
        assertFalse(result.text.contains("丙".repeat(20)))
        assertEquals(listOf("a", "b"), result.outcome.appliedIds)
        assertTrue(result.outcome.skipped.any { it.id == "c" && it.reason == "budget" })
        // 总追加量不得超过预算。
        assertTrue(result.outcome.chars <= 300)
    }

    @Test
    fun afailingPreprocessorIsSkippedWithoutBreakingTheRest() {
        val result = PromptPreprocessChain(
            listOf(
                ThrowingPreprocessor("boom"),
                FixedPreprocessor("ok", "仍然注入的内容"),
            ),
        ).apply(PromptPreprocessInput("问题"))

        assertEquals(listOf("ok"), result.outcome.appliedIds)
        assertTrue(result.outcome.skipped.any { it.id == "boom" && it.reason.startsWith("error:") })
        assertTrue(result.text.startsWith("问题"))
        assertTrue(result.text.contains("仍然注入的内容"))
    }

    @Test
    fun roleplayTurnsSkipTheWallClockBecauseTheSceneOwnsItsTimeline() {
        val millis = ZonedDateTime.of(2026, 11, 29, 13, 45, 0, 0, ZoneId.of("Asia/Shanghai"))
            .toInstant()
            .toEpochMilli()
        val roleplay = PromptPreprocessInput(
            userText = "剧情里现在是几点",
            roleplay = true,
            nowMillis = millis,
            zoneId = ZoneId.of("Asia/Shanghai"),
        )
        assertNull(CurrentTimePreprocessor.process(roleplay))
        assertEquals(
            "剧情里现在是几点",
            PromptPreprocessChain(PromptPreprocessChain.BUILT_IN).apply(roleplay).text,
        )
    }

    @Test
    fun currentTimeUsesTheInjectedInstantAndZone() {
        val millis = ZonedDateTime.of(2026, 11, 29, 13, 45, 0, 0, ZoneId.of("Asia/Shanghai"))
            .toInstant()
            .toEpochMilli()
        val block = CurrentTimePreprocessor.process(
            PromptPreprocessInput(
                userText = "现在几点",
                nowMillis = millis,
                zoneId = ZoneId.of("Asia/Shanghai"),
            ),
        )
        assertNotNull(block)
        val text = block.orEmpty()
        assertTrue(text.contains("2026-11-29 13:45"))
        assertTrue(text.contains("星期日"))
        assertTrue(text.contains("Asia/Shanghai"))
        assertTrue(text.contains("设备本地时间"))
    }

    private fun promptMessages(chain: PromptPreprocessChain, input: PromptPreprocessInput?): JSONArray =
        AgentPromptBuilder.buildInitialMessages(
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://example.invalid/v1",
                apiKey = "test-key",
                model = "test-model",
                systemPrompt = "自定义系统约束",
                terminalTools = true,
                browserTools = false,
            ),
            prompt = "现在几点",
            images = emptyList(),
            history = listOf(
                AgentModelClient.ConversationMessage(role = "user", content = "旧问题"),
                AgentModelClient.ConversationMessage(role = "assistant", content = "旧回答"),
            ),
            skillContext = SkillContext.EMPTY,
            memoryContext = AgentMemoryContext.DISABLED,
            rootAvailable = true,
            inputPreprocess = chain,
            preprocessInput = input,
        )

    private fun JSONArray.roles(): List<String> =
        (0 until length()).map { index -> getJSONObject(index).getString("role") }

    private fun JSONArray.systemContents(): List<String> =
        (0 until length())
            .map(::getJSONObject)
            .filter { message -> message.getString("role") == "system" }
            .map { message -> message.getString("content") }
}
