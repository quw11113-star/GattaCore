package io.gatta.core.agent.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class AgentToolRetryPolicyTest {
    private fun classify(tool: String, code: String, http: Int = 0) = AgentToolRetryPolicy.classify(
        tool, JSONObject().put("ok", false).put("code", code).put("http_status", http),
    )

    @Test
    fun terminalReplayGuardAllowsReadOnlyCommandsButKeepsWritesGuarded() {
        fun args(command: String) = JSONObject().put("action", "exec").put("command", command).toString()
        assertFalse(AgentToolRetryPolicy.hasKnownEffects("terminal", args("ls /tmp")))
        assertFalse(AgentToolRetryPolicy.hasKnownEffects("terminal", args("sleep 6")))
        assertFalse(AgentToolRetryPolicy.hasKnownEffects("terminal", args("cat /tmp/file")))
        listOf("cat file | grep needle", "sleep 6; echo text", "./ls /tmp", "ls -l", "sort -o file x", "find .", "env program").forEach {
            assertTrue(it, AgentToolRetryPolicy.hasKnownEffects("terminal", args(it)))
        }
        assertTrue(AgentToolRetryPolicy.hasKnownEffects("terminal", JSONObject(args("ls /tmp")).put("session_id", "term_test").toString()))
        assertTrue(AgentToolRetryPolicy.hasKnownEffects("terminal", args("echo x > /tmp/out")))
        assertTrue(AgentToolRetryPolicy.hasKnownEffects("terminal", args("rm -f /tmp/out")))
        assertFalse(AgentToolRetryPolicy.hasKnownEffects("terminal_job", JSONObject().put("action", "read").toString()))
        assertTrue(AgentToolRetryPolicy.hasKnownEffects("terminal_job", JSONObject().put("action", "start").toString()))
        val timeout = JSONObject().put("ok", false).put("timed_out", true)
        assertEquals(AgentToolRetryPolicy.Kind.OTHER, AgentToolRetryPolicy.classify("terminal", timeout, args("sleep 6")))
    }

    @Test
    fun onlyExplicitReadOnlyTransientFailuresCanBeRetried() {
        assertEquals(AgentToolRetryPolicy.Kind.TRANSIENT, classify("fetch_url", "WEB_HTTP_ERROR", 503))
        assertEquals(AgentToolRetryPolicy.Kind.OTHER, classify("fetch_url", "WEB_HTTP_ERROR", 404))
        assertEquals(AgentToolRetryPolicy.Kind.POSSIBLE_SIDE_EFFECT, classify("write_file", "WEB_HTTP_ERROR", 503))
        assertEquals(listOf(2000L, 4000L, 8000L), (0 until AgentToolRetryPolicy.MAX_RETRIES).map(AgentToolRetryPolicy::delayMs))
    }

    @Test
    fun failureCodesKeepTheirOwnRecoveryRules() {
        assertEquals(AgentToolRetryPolicy.Kind.ARGUMENT, classify("tap", "INVALID_ARGUMENT"))
        assertEquals(AgentToolRetryPolicy.Kind.CAPABILITY, classify("tap", "ACCESSIBILITY_UNAVAILABLE"))
        assertEquals(AgentToolRetryPolicy.Kind.UNKNOWN_OUTCOME, classify("tap", "ACTION_OUTCOME_UNKNOWN"))
        assertEquals(AgentToolRetryPolicy.Kind.UNKNOWN_OUTCOME, classify("pc_act", "PC_TIMEOUT"))
        assertEquals(AgentToolRetryPolicy.Kind.POSSIBLE_SIDE_EFFECT, classify("pc_act", "TOOL_ERROR"))
        assertNull(AgentToolRetryPolicy.classify("tap", JSONObject().put("ok", true).put("command_accepted", true)))
    }

    @Test
    fun readFailuresDoNotImplySideEffectsOrQualifyForRetry() {
        assertEquals(AgentToolRetryPolicy.Kind.OTHER, classify("read_file", "FILE_NOT_FOUND"))
        assertEquals(AgentToolRetryPolicy.Kind.OTHER, classify("list_directory", "TIMEOUT_OTHER"))
        assertEquals(AgentToolRetryPolicy.Kind.OTHER, classify("get_logcat", "WEB_NETWORK_ERROR"))
    }

    @Test
    fun pcActionUnwrapsOnlyItsOwnStructuredEnvelope() {
        val failure = JSONObject().put("ok", false).put("code", 1)
        val outer = JSONObject().put("ok", true).put("tool", "exec").put("result", failure.toString())
        assertEquals(AgentToolRetryPolicy.Kind.POSSIBLE_SIDE_EFFECT, AgentToolRetryPolicy.classify("pc_act", outer))
        assertNull(AgentToolRetryPolicy.classify("read_file", outer))
        outer.put("tool", "which").put("result", failure)
        assertEquals(AgentToolRetryPolicy.Kind.OTHER, AgentToolRetryPolicy.classify("pc_act", outer))
        outer.put("result", JSONObject().put("ok", true))
        assertNull(AgentToolRetryPolicy.classify("pc_act", outer))
        val timeout = JSONObject().put("ok", false).put("error", "PC_TIMEOUT")
        assertEquals(AgentToolRetryPolicy.Kind.UNKNOWN_OUTCOME, AgentToolRetryPolicy.classify("pc_act", timeout))
    }

    @Test
    fun shellTimeoutTakesPriorityOverExitCode() {
        val receipt = JSONObject().put("ok", false).put("exit_code", 127)
        assertEquals(AgentToolRetryPolicy.Kind.OTHER, AgentToolRetryPolicy.classify("terminal", receipt))
        receipt.put("timed_out", true)
        assertEquals(AgentToolRetryPolicy.Kind.UNKNOWN_OUTCOME, AgentToolRetryPolicy.classify("terminal", receipt))
    }

    @Test
    fun guidanceReflectsRealRetryCount() {
        val kind = AgentToolRetryPolicy.Kind.TRANSIENT
        assertEquals(true, AgentToolRetryPolicy.guidance(kind, gui = false).contains("未自动重试"))
        assertEquals(true, AgentToolRetryPolicy.guidance(kind, gui = false, retries = 3).contains("已自动重试 3 次"))
    }

}
