package io.gatta.core.agent.ask

import io.gatta.core.agent.runtime.AgentRunCancelledException
import io.gatta.core.agent.runtime.AgentRunController
import io.gatta.core.agent.runtime.SteeringSource
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AskUserQuestionCancellationAndBudgetTest {

    @Test
    fun cancelOnlyClosesMatchingRequestAndLeavesSupersededCardIntact() = runBlocking {
        AskUserQuestionHub.clear()
        val deferred1 = async {
            AskUserQuestionHub.openAndAwait(
                requestId = "req-1",
                questions = listOf(AskQuestion("问题1")),
            )
        }
        delay(20L)
        assertEquals("req-1", AskUserQuestionHub.current().pending?.requestId)

        // 传入不匹配的 ID 不得误取消当前卡片
        AskUserQuestionHub.cancel("req-other")
        assertEquals("req-1", AskUserQuestionHub.current().pending?.requestId)

        // 传入匹配的 ID 立即关闭并唤醒挂起协程
        AskUserQuestionHub.cancel("req-1")
        val answers = deferred1.await()
        assertTrue(answers.isEmpty())
        assertNull(AskUserQuestionHub.current().pending)
    }

    @Test
    fun runControllerTracksSystemVsUserSteeringAndMeasuresInteractiveWait() {
        val controller = AgentRunController()
        assertTrue(controller.steerSystem("subagent completed"))
        assertTrue(controller.steer("user follow-up"))

        val first = controller.pollSteeringEntry()
        assertNotNull(first)
        assertEquals(SteeringSource.SYSTEM, first!!.source)
        assertEquals("subagent completed", first.text)

        val second = controller.pollSteeringEntryOrSeal()
        assertNotNull(second)
        assertEquals(SteeringSource.USER, second!!.source)
        assertEquals("user follow-up", second.text)

        // 封口后不能继续注入任何 steering
        assertNull(controller.pollSteeringEntryOrSeal())
        assertFalse(controller.steer("late"))
        assertFalse(controller.steerSystem("late system"))

        var clock = 1_000_000_000L
        controller.measureInteractiveWait(nowNanos = { clock }) {
            clock += 250_000_000_000L // 模拟用户查看追问卡片耗时 250s
        }
        assertEquals(250_000_000_000L, controller.drainInteractiveWaitNanos())
        assertEquals(0L, controller.drainInteractiveWaitNanos())

        controller.cancel()
        var threw = false
        try {
            controller.throwIfCancelled()
        } catch (_: AgentRunCancelledException) {
            threw = true
        }
        assertTrue(threw)
    }
}
