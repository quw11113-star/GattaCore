package io.gatta.core.agent.subagent

import io.gatta.core.agent.tool.AgentToolRequirements
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetachedSubagentToolPolicyTest {
    @Test
    fun allowsNonGuiToolsIncludingMutatingToolsWhenProfileAllowsThem() {
        listOf(
            "read_file",
            "glob_files",
            "grep_files",
            "web_search",
            "fetch_url",
            "search_calendar_events",
            "get_device_state",
            "set_device_state",
            "write_file",
            "edit_file",
            "terminal",
            "terminal_job",
            "terminal_daemon",
            "memory_write",
            "mcp_server_tool",
        ).forEach { tool ->
            assertTrue("Expected non-GUI detached tool to be allowed: $tool", DetachedSubagentToolPolicy.isAllowed(tool))
        }
    }

    @Test
    fun rejectsRecursiveAndGuiTools() {
        listOf(
            "subagent",
            "subagent_profile",
            "observe_screen",
            "tap",
            "press_key",
            "launch_app",
            "open_uri",
            "browser_use",
        ).forEach { tool ->
            assertFalse("Expected GUI/recursive tool to be denied: $tool", DetachedSubagentToolPolicy.isAllowed(tool))
        }
    }

    @Test
    fun rejectsAnyToolMarkedAsGuiOrAccessibilityEvenIfOtherwiseAllowed() {
        val guiTools = AgentToolRequirements.toolNames
            .filter { AgentToolRequirements.requiresGuiControl(it) || AgentToolRequirements.requiresAccessibility(it) }
        guiTools.forEach { tool ->
            assertFalse("GUI/accessibility tool must not run detached: $tool", DetachedSubagentToolPolicy.isAllowed(tool))
        }
    }
}
