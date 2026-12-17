package io.gatta.core.agent.runtime

import io.gatta.core.agent.model.AgentModelClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentProactiveReplyPolicyTest {
    @Test
    fun proactiveResultKeepsOnlySanitizedAssistantReply() {
        val result = AgentRuntimeWire.RunResult(
            runId = AgentProactiveReplyPolicy.RUN_PREFIX + "test",
            ok = true,
            content = "<analysis>internal plan</analysis>\n愿主保佑你。",
            reasoningContent = "secret reasoning",
            transcript = listOf(AgentModelClient.ConversationMessage(role = "user", content = "hidden prompt")),
        )

        val transformed = AgentProactiveReplyPolicy.transform(result)

        assertTrue(transformed.ok)
        assertEquals("愿主保佑你。", transformed.content)
        assertEquals("", transformed.reasoningContent)
        assertNull(transformed.contextSnapshot)
        assertEquals(1, transformed.transcript.size)
        assertEquals("assistant", transformed.transcript.single().role)
        assertEquals("愿主保佑你。", transformed.transcript.single().content)
    }

    @Test
    fun analysisOnlyReplyIsRejected() {
        val transformed = AgentProactiveReplyPolicy.transform(
            AgentRuntimeWire.RunResult(
                runId = AgentProactiveReplyPolicy.RUN_PREFIX + "empty",
                ok = true,
                content = "<analysis>nothing user-facing</analysis>",
            ),
        )
        assertFalse(transformed.ok)
        assertTrue(transformed.content.isBlank())
        assertTrue(transformed.transcript.isEmpty())
    }

    @Test
    fun ordinaryRunIsUnchanged() {
        val result = AgentRuntimeWire.RunResult("ordinary", true, "reply")
        assertEquals(result, AgentProactiveReplyPolicy.transform(result))
    }
}