package io.gatta.core.agent.model

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentStageThreeTest {
    @Test
    fun wideWindowsUseAbsoluteCapAndZeroDisablesPaging() {
        val pages = AgentToolResultPages()
        pages.withSchema(JSONArray())
        val fixture = JSONObject().put("ok", true).put("text", "中".repeat(11_900)).toString()
        assertEquals(6_000, AgentToolResultPages.threshold(600_000, AgentToolResultPages.DEFAULT_CAP))
        assertEquals(5_000, AgentToolResultPages.threshold(100_000, AgentToolResultPages.DEFAULT_CAP))
        assertTrue(JSONObject(requireNotNull(pages.preview("fetch_url", fixture, 600_000))).getBoolean("result_paged"))
        assertNull(pages.preview("fetch_url", fixture, 600_000, cap = 0))
    }

    @Test
    fun pagedContentRoundTripsWithoutSplittingSurrogates() {
        val pages = AgentToolResultPages()
        pages.withSchema(JSONArray())
        val raw = JSONObject().put("ok", true).put("text", "中".repeat(2047) + "😀中".repeat(3000)).toString()
        val header = JSONObject(requireNotNull(pages.preview("fetch_url", raw, 10_000)))
        val id = header.getString("result_id")
        val reconstructed = StringBuilder(header.getString("preview"))
        var offset = header.getInt("next_offset_chars")
        while (offset < raw.length) {
            val args = JSONObject().put("result_id", id).put("offset_chars", offset)
            val page = JSONObject(pages.read(args.toString()).content)
            assertTrue(page.getBoolean("ok"))
            val text = page.getString("text")
            assertFalse(Character.isLowSurrogate(text.first()))
            assertFalse(Character.isHighSurrogate(text.last()))
            reconstructed.append(text)
            offset += text.length
        }
        assertEquals(raw, reconstructed.toString())
        val stale = JSONObject().put("result_id", id).put("offset_chars", 0)
        assertEquals("TOOL_RESULT_EXPIRED", JSONObject(AgentToolResultPages().read(stale.toString()).content).getString("code"))
    }

    @Test
    fun nonPageableAndFailedResultsStayUntouched() {
        val pages = AgentToolResultPages()
        pages.withSchema(JSONArray())
        val raw = JSONObject().put("ok", true).put("text", "中".repeat(9000))
        assertNull(pages.preview("get_logcat", raw.toString(), 10_000))
        assertNull(pages.preview("terminal", raw.toString(), 10_000, arguments = JSONObject().put("action", "check_root")))
        assertTrue(JSONObject(requireNotNull(pages.preview("read_file", raw.toString(), 10_000))).getBoolean("result_paged"))
        assertTrue(JSONObject(requireNotNull(pages.preview("onion_fetch", raw.toString(), 10_000))).getBoolean("result_paged"))
        assertTrue(JSONObject(requireNotNull(pages.preview("subagent_task_result", raw.toString(), 10_000))).getBoolean("result_paged"))
        assertTrue(
            JSONObject(
                requireNotNull(pages.preview("terminal", raw.toString(), 10_000, arguments = JSONObject().put("action", "exec"))),
            ).getBoolean("result_paged"),
        )
        assertNull(pages.preview("fetch_url", raw.put("ok", false).toString(), 10_000))
    }

    @Test
    fun requestBudgetCountsSchemaAndReserveButDoesNotAddThemAgainToUsage() {
        val request = JSONArray().put(JSONObject().put("role", "system").put("content", "system prompt"))
            .put(JSONObject().put("role", "user").put("content", "user input"))
        val local = AgentContextBudget.estimate(request)
        assertTrue(local > AgentContextBudget.estimate(request, 1))
        assertEquals(local + 13, AgentContextBudget.requestEstimate(request, 5, 8, null))
        assertEquals(100, AgentContextBudget.requestEstimate(request, 5, 8, 100))
        assertEquals(2500, AgentContextBudget.providerReserve(10_000, 10_000))
        assertEquals(0, AgentContextBudget.providerReserve(0, 10_000))
    }
}
