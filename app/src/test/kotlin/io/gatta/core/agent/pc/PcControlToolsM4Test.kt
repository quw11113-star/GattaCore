package io.gatta.core.agent.pc

import io.gatta.core.agent.model.AgentLoopSafety
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentToolResultPages
import io.gatta.core.agent.model.AgentToolRetryPolicy
import io.gatta.core.agent.model.AgentTraceFormatter
import io.gatta.core.agent.tool.AgentToolRequirements
import io.gatta.core.agent.tool.RootRequirement
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcControlToolsM4Test {

    @Test
    fun allNinePcToolsAreDeclaredRegisteredAndHandled() {
        val array = JSONArray()
        PcControlTools.appendTo(array)
        val names = (0 until array.length()).map {
            array.getJSONObject(it).getJSONObject("function").getString("name")
        }
        val expected = listOf(
            "pc_ping", "pc_act", "pc_file",
            "pc_glob", "pc_grep", "pc_read", "pc_edit", "pc_patch", "pc_exec",
        )
        assertEquals(expected, names)
        for (name in expected) {
            assertTrue("handles($name)", PcControlTools.handles(name))
            assertEquals(RootRequirement.NONE, AgentToolRequirements.rootRequirement(name))
        }
    }

    @Test
    fun parallelLanesPagingRetryAndTraceSummariesMatchReadWriteContract() {
        val readCall = AgentModelClient.ToolCall("c1", "pc_read", """{"path":"D:/repo/Main.kt"}""")
        val globCall = AgentModelClient.ToolCall("c2", "pc_glob", """{"pattern":"**/*.kt"}""")
        val grepCall = AgentModelClient.ToolCall("c3", "pc_grep", """{"pattern":"TODO"}""")
        val editCall = AgentModelClient.ToolCall("c4", "pc_edit", """{"path":"D:/repo/Main.kt","old_text":"a","new_text":"b"}""")
        val patchCall = AgentModelClient.ToolCall("c5", "pc_patch", """{"patch":"*** Begin Patch"}""")
        val execCall = AgentModelClient.ToolCall("c6", "pc_exec", """{"cmd":"pytest","verify":true}""")

        assertTrue(AgentLoopSafety.parallelExecutionLane(readCall)!!.startsWith("read:"))
        assertTrue(AgentLoopSafety.parallelExecutionLane(globCall)!!.startsWith("read:"))
        assertTrue(AgentLoopSafety.parallelExecutionLane(grepCall)!!.startsWith("read:"))
        assertEquals("pc-write", AgentLoopSafety.parallelExecutionLane(editCall))
        assertEquals("pc-write", AgentLoopSafety.parallelExecutionLane(patchCall))
        assertEquals("pc-write", AgentLoopSafety.parallelExecutionLane(execCall))

        assertTrue(AgentToolResultPages.isPageableToolCall("pc_glob", JSONObject()))
        assertTrue(AgentToolResultPages.isPageableToolCall("pc_grep", JSONObject()))
        assertTrue(AgentToolResultPages.isPageableToolCall("pc_read", JSONObject()))
        assertTrue(AgentToolResultPages.isPageableToolCall("pc_exec", JSONObject()))
        assertFalse(AgentToolResultPages.isPageableToolCall("pc_edit", JSONObject()))
        assertFalse(AgentToolResultPages.isPageableToolCall("pc_patch", JSONObject()))
        assertTrue(AgentToolResultPages.isPageableToolCall("pc_act", JSONObject().put("action", "outline")))
        assertTrue(AgentToolResultPages.isPageableToolCall("pc_act", JSONObject().put("action", "verify")))

        val failBody = JSONObject().put("ok", false).put("error", "SOME_FAIL")
        assertEquals(AgentToolRetryPolicy.Kind.OTHER, AgentToolRetryPolicy.classify("pc_read", failBody))
        assertEquals(AgentToolRetryPolicy.Kind.POSSIBLE_SIDE_EFFECT, AgentToolRetryPolicy.classify("pc_edit", failBody))
        assertEquals(AgentToolRetryPolicy.Kind.POSSIBLE_SIDE_EFFECT, AgentToolRetryPolicy.classify("pc_patch", failBody))
        assertEquals(AgentToolRetryPolicy.Kind.POSSIBLE_SIDE_EFFECT, AgentToolRetryPolicy.classify("pc_exec", failBody))

        val formatter = AgentTraceFormatter()
        assertNotNull(formatter.summarizeArguments(globCall))
        assertTrue(formatter.summarizeArguments(grepCall).contains("TODO"))
        assertTrue(formatter.summarizeArguments(AgentModelClient.ToolCall("c7", "pc_read", """{"path":"a.py","outline":true}""")).contains("大纲"))
        assertTrue(formatter.summarizeArguments(execCall).contains("验证构建"))
    }
}
