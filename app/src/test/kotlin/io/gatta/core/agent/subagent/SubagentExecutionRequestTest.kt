package io.gatta.core.agent.subagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubagentExecutionRequestTest {
    @Test
    fun parsesCustomRoleAndIgnoresLegacyToolAllowlist() {
        val parsed = SubagentExecutionRequest.parse(
            """{"prompt":"inspect queue","description":"audit","subagent_type":"explore","role":"focus on consistency","tools":["read_file","web_search"]}""",
        )
        assertTrue(parsed is SubagentExecutionRequest.ParseResult.Valid)
        val request = (parsed as SubagentExecutionRequest.ParseResult.Valid).request
        assertEquals("focus on consistency", request.customRole)
        // 2026-11-16 起 per-profile allowlist 作废：`tools` 参数仍被接受但一律忽略，
        // 权限完全由父运行时配置与全局开关决定。这里断言空列表正是那条决策的落点；
        // 旧断言（要 read_file / web_search）与实现相反，长期是一条红测试。
        assertEquals(emptyList<String>(), request.customTools)
    }

    @Test
    fun detachedWorkerExecutesInsteadOfRequeueingAndResumeStaysSynchronous() {
        val controller = io.gatta.core.agent.runtime.AgentRunController()
        val parent = ParentBoundSubagentRunScope("conversation", parent = controller, progress = {})
        val detached = DetachedSubagentRunScope("conversation", progress = {})
        assertTrue(shouldEnqueueSubagent(parent, isResume = false))
        assertTrue(!shouldEnqueueSubagent(detached, isResume = false))
        assertTrue(!shouldEnqueueSubagent(parent, isResume = true))
    }

}
