package io.gatta.core.agent.handoff

import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.ContextHealthMonitor
import io.gatta.core.agent.tool.ConversationHistoryTool
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionHandoffTest {

    @Test
    fun healthMonitorWatermarkCooldownAndFailureStreak() {
        val monitor = ContextHealthMonitor(
            enabled = true,
            effectiveContextWindow = 200_000,
            clearTokensOverride = 0,
            currentDepth = 0,
            maxAutoDepth = 3,
            cooldownRounds = 6,
        )
        assertEquals(90_000, monitor.resolveClearThreshold())
        assertNull(monitor.evaluateHint(round = 1, estimatedTokens = 95_000))
        assertNull(monitor.evaluateHint(round = 2, estimatedTokens = 50_000))
        val firstHint = monitor.evaluateHint(round = 3, estimatedTokens = 92_000)
        assertNotNull(firstHint)
        assertTrue(firstHint!!.contains("handoff_session"))
        // Cooldown blocks repeat hints
        assertNull(monitor.evaluateHint(round = 5, estimatedTokens = 120_000))
        assertNull(monitor.evaluateHint(round = 8, estimatedTokens = 120_000))
        assertNotNull(monitor.evaluateHint(round = 9, estimatedTokens = 120_000))

        // Failure streak trigger on a separate monitor
        val streakMonitor = ContextHealthMonitor(
            enabled = true,
            effectiveContextWindow = 200_000,
            currentDepth = 0,
            maxAutoDepth = 3,
        )
        repeat(4) { streakMonitor.recordBatchOutcome(failedCount = 1, totalCount = 1) }
        assertNull(streakMonitor.evaluateHint(round = 10, estimatedTokens = 10_000))
        val streakHint = streakMonitor.evaluateHint(round = 12, estimatedTokens = 10_000)
        assertNotNull(streakHint)
        assertTrue(streakHint!!.contains("连续 4 个工具批次"))

        // Disabled or depth reached never triggers
        val depthMonitor = ContextHealthMonitor(
            enabled = true,
            effectiveContextWindow = 200_000,
            currentDepth = 3,
            maxAutoDepth = 3,
        )
        assertNull(depthMonitor.evaluateHint(round = 5, estimatedTokens = 150_000))
    }

    @Test
    fun handoffToolGuardrailsAndCaptureAndSerialization() {
        val args = JSONObject()
            .put("title", "完成 M5 接力")
            .put("original_goal", "实现大型代码库自动接力")
            .put("completed_summary", "已升级数据层与工具")
            .put("touched_files", JSONArray().put("AgentLoop.kt"))
            .put("pitfalls_and_dead_ends", JSONArray().put("不要在顶部改写 system prompt"))
            .put("next_steps", JSONArray().put("跑单测并验收"))
            .put("carry_bg_job_ids", JSONArray().put("bg_42"))
            .toString()

        // Mode OFF
        val offTool = SessionHandoffTool(
            conversationId = "conv-a",
            currentDepth = 0,
            modeProvider = { HandoffMode.OFF },
            maxAutoDepthProvider = { 3 },
            hasSubstantialProgress = { true },
            pcSnapshotProvider = { "" },
            capture = SessionHandoffCapture(),
        )
        val offRes = JSONObject(offTool.execute(AgentModelClient.ToolCall("c1", "handoff_session", args)).content)
        assertFalse(offRes.getBoolean("ok"))
        assertEquals("HANDOFF_DISABLED", offRes.getString("code"))

        // No progress guard
        val noProgTool = SessionHandoffTool(
            conversationId = "conv-a",
            currentDepth = 0,
            modeProvider = { HandoffMode.AUTO },
            maxAutoDepthProvider = { 3 },
            hasSubstantialProgress = { false },
            pcSnapshotProvider = { "" },
            capture = SessionHandoffCapture(),
        )
        val noProgRes = JSONObject(noProgTool.execute(AgentModelClient.ToolCall("c2", "handoff_session", args)).content)
        assertFalse(noProgRes.getBoolean("ok"))
        assertEquals("HANDOFF_NO_PROGRESS", noProgRes.getString("code"))

        // Happy path with PC snapshot + autoStart true
        val capture = SessionHandoffCapture()
        val okTool = SessionHandoffTool(
            conversationId = "conv-a",
            currentDepth = 1,
            modeProvider = { HandoffMode.AUTO },
            maxAutoDepthProvider = { 3 },
            hasSubstantialProgress = { true },
            pcSnapshotProvider = { "git status: clean" },
            capture = capture,
        )
        val okRes = JSONObject(okTool.execute(AgentModelClient.ToolCall("c3", "handoff_session", args)).content)
        assertTrue(okRes.getBoolean("ok"))
        assertTrue(okRes.getBoolean("auto_start"))
        assertTrue(okRes.getBoolean("has_pc_snapshot"))
        assertEquals(2, okRes.getInt("next_depth"))

        val directive = capture.consume()
        assertNotNull(directive)
        val roundTrip = SessionHandoffDirective.decodeOrNull(directive!!.encode())
        assertEquals(directive, roundTrip)
        val prompt = roundTrip!!.brief.toContinuationPrompt()
        assertTrue(prompt.contains("不要在顶部改写 system prompt"))
        assertTrue(prompt.contains("git status: clean"))
        assertTrue(prompt.contains("跑单测并验收"))
        assertTrue(prompt.contains("scope=\"parent\""))

        // Depth limit downgrades autoStart to false
        val limitCapture = SessionHandoffCapture()
        val limitTool = SessionHandoffTool(
            conversationId = "conv-a",
            currentDepth = 3,
            modeProvider = { HandoffMode.AUTO },
            maxAutoDepthProvider = { 3 },
            hasSubstantialProgress = { true },
            pcSnapshotProvider = { "" },
            capture = limitCapture,
        )
        val limitRes = JSONObject(limitTool.execute(AgentModelClient.ToolCall("c4", "handoff_session", args)).content)
        assertTrue(limitRes.getBoolean("ok"))
        assertFalse(limitRes.getBoolean("auto_start"))
        assertFalse(limitCapture.peek()!!.autoStart)
    }

    @Test
    fun conversationHistoryToolSupportsParentScopeAndRejectsInvalidScope() {
        val currentMsgs = listOf(
            AgentModelClient.ConversationMessage(role = "user", content = "current hello"),
        )
        val parentMsgs = listOf(
            AgentModelClient.ConversationMessage(role = "user", content = "parent secret detail"),
        )
        val withParent = ConversationHistoryTool(
            loader = { currentMsgs },
            parentLoader = { parentMsgs },
        )
        val curRes = JSONObject(
            withParent.execute(AgentModelClient.ToolCall("h1", "conversation_history", """{"scope":"current"}""")).content,
        )
        assertTrue(curRes.getBoolean("ok"))
        assertTrue(curRes.toString().contains("current hello"))

        val parRes = JSONObject(
            withParent.execute(AgentModelClient.ToolCall("h2", "conversation_history", """{"scope":"parent","query":"secret"}""")).content,
        )
        assertTrue(parRes.getBoolean("ok"))
        assertEquals("parent", parRes.getString("scope"))
        assertTrue(parRes.toString().contains("parent secret detail"))

        val badScope = JSONObject(
            withParent.execute(AgentModelClient.ToolCall("h3", "conversation_history", """{"scope":"other"}""")).content,
        )
        assertFalse(badScope.getBoolean("ok"))
        assertEquals("INVALID_ARGUMENT", badScope.getString("code"))

        val withoutParent = ConversationHistoryTool(loader = { currentMsgs }, parentLoader = null)
        val missingParent = JSONObject(
            withoutParent.execute(AgentModelClient.ToolCall("h4", "conversation_history", """{"scope":"parent"}""")).content,
        )
        assertFalse(missingParent.getBoolean("ok"))
        assertEquals("NO_PARENT_CONVERSATION", missingParent.getString("code"))
    }
}
