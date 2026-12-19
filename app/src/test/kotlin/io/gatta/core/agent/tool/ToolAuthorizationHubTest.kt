package io.gatta.core.agent.tool

import io.gatta.core.agent.runtime.AgentRunController
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ToolAuthorizationHubTest {
    private fun pending(id: String, summary: String): PendingToolAuthorization =
        PendingToolAuthorization(
            requestId = id,
            conversationId = "conv-1",
            toolName = "shell",
            assessment = ToolDangerAssessment(
                severity = ToolRiskSeverity.CRITICAL,
                riskTitle = "高危命令",
                reason = "测试风险",
                targetSummary = summary,
                commandPreview = summary,
            ),
        )

    @Test
    fun concurrentRequestsQueueFifoWithoutCancellingFirst() = runBlocking {
        val firstReq = pending("fifo_1", "rm -rf /system/a")
        val secondReq = pending("fifo_2", "rm -rf /system/b")
        val first = async { ToolAuthorizationHub.requestAndAwait(firstReq) }
        withTimeout(2_000) {
            while (ToolAuthorizationHub.flow.value?.requestId != "fifo_1") {
                kotlinx.coroutines.yield()
            }
        }
        val second = async { ToolAuthorizationHub.requestAndAwait(secondReq) }
        // Give the second coroutine a chance to enqueue; first must stay active and head of queue.
        repeat(5) { kotlinx.coroutines.yield() }
        assertEquals("fifo_1", ToolAuthorizationHub.flow.value?.requestId)
        assertTrue(first.isActive)
        assertTrue(second.isActive)

        ToolAuthorizationHub.approve("fifo_1")
        assertEquals(ToolAuthorizationDecision.Approved, first.await())
        assertEquals("fifo_2", ToolAuthorizationHub.flow.value?.requestId)
        assertTrue(second.isActive)

        ToolAuthorizationHub.reject("fifo_2")
        assertEquals(ToolAuthorizationDecision.Rejected, second.await())
        assertNull(ToolAuthorizationHub.flow.value)
    }

    @Test
    fun cancellingHeadAdvancesFlowToNextRequest() = runBlocking {
        val first = async { ToolAuthorizationHub.requestAndAwait(pending("cancel_1", "cmd1")) }
        withTimeout(2_000) {
            while (ToolAuthorizationHub.flow.value?.requestId != "cancel_1") {
                kotlinx.coroutines.yield()
            }
        }
        val second = async { ToolAuthorizationHub.requestAndAwait(pending("cancel_2", "cmd2")) }
        repeat(5) { kotlinx.coroutines.yield() }

        first.cancel()
        first.join()
        assertEquals("cancel_2", ToolAuthorizationHub.flow.value?.requestId)

        ToolAuthorizationHub.approve("cancel_2")
        assertEquals(ToolAuthorizationDecision.Approved, second.await())
        assertNull(ToolAuthorizationHub.flow.value)
    }

    @Test
    fun nonInteractiveDangerousCallFailsFastWithUiAuthCode() {
        val result = ToolAuthorizationGuard.interceptIfDangerous(
            conversationId = "conv-bg",
            toolName = "shell",
            argumentsJson = JSONObject().put("command", "rm -rf /system").toString(),
            runController = AgentRunController(),
            criticalOnly = false,
            interactiveUiAvailable = false,
        )
        assertNotNull(result)
        val payload = JSONObject(result!!.content)
        assertFalse(payload.getBoolean("ok"))
        assertEquals("DANGEROUS_COMMAND_REQUIRES_UI_AUTH", payload.getString("code"))
        assertNull(ToolAuthorizationHub.flow.value)
    }
}
