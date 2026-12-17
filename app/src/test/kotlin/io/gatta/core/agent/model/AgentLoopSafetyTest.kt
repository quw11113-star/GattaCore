package io.gatta.core.agent.model

import org.junit.Assert.*
import org.junit.Test

class AgentLoopSafetyTest {
    @Test fun canonicalReplayKeysIgnoreObjectOrderButNotValues() {
        val first = AgentLoopSafety.replayKey("set_setting", """{"a":1,"b":{"x":2,"y":3}}""")
        assertNotNull(first)
        assertEquals(first, AgentLoopSafety.replayKey("set_setting", """{"b":{"y":3,"x":2},"a":1}"""))
        assertNotEquals(first, AgentLoopSafety.replayKey("set_setting", """{"a":4}"""))
    }

    @Test fun unregisteredAndEffectfulToolsDoNotJoinReadGroups() {
        assertEquals(AgentLoopSafety.parallelReadResource("stat_file"), AgentLoopSafety.parallelReadResource("list_directory"))
        assertNotEquals(AgentLoopSafety.parallelReadResource("stat_file"), AgentLoopSafety.parallelReadResource("get_display_state"))
        listOf("write_file", "terminal", "browser_use", "mcp_unknown", "subagent").forEach {
            assertNull(AgentLoopSafety.parallelReadResource(it))
        }
    }

    @Test fun runtimeProgressIsAProviderHintNotAUserTurn() {
        val message = AgentRuntimeHint.message("第 8 轮工具批次已记录")
        assertEquals("system", message.getString("role"))
        assertTrue(message.getString("content").contains("不是用户消息"))
        assertFalse(message.getString("content").startsWith("上次确认的阶段"))
    }

    @Test fun taskStageRoundTripsWithoutClaimingGoalCompletion() {
        val stage = AgentTaskStage(7, 5, 8, 4)
        assertEquals(stage, AgentTaskStage.decode(stage.encode()))
        assertNull(AgentTaskStage.decode(""))
        assertNull(AgentTaskStage.decode("""{"round":7,"batches":5,"receipts":8,"confirmed":9}"""))
        assertTrue(stage.display().contains("任务目标未确认完成"))
    }
}
