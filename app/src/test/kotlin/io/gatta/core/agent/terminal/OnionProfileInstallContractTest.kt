package io.gatta.core.agent.terminal

import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.tool.GdriveRcloneTool
import io.gatta.core.agent.tool.PrivilegeToolProvider
import io.gatta.core.agent.tool.TerminalFileToolProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnionProfileInstallContractTest {

    @Test
    fun onionSetupScriptsAvoidBlockingDialAndUsePersistentTemplates() {
        for (distribution in listOf(LinuxDistribution.ALPINE, LinuxDistribution.DEBIAN)) {
            val script = LinuxPackageProfiles.ONION.spec(distribution).setupScript
            assertNotNull("ONION setupScript must be present for $distribution", script)
            requireNotNull(script)

            assertFalse(
                "ONION install script for $distribution must not dial check.torproject.org during install",
                script.contains("check.torproject.org"),
            )
            assertFalse(
                "ONION wrapper script for $distribution must not over-escape \$@",
                script.contains("\\\$@"),
            )
            assertTrue(
                "ONION wrapper script for $distribution must forward args with \"\$@\"",
                script.contains("curl --socks5-hostname 127.0.0.1:9050 \"\$@\""),
            )
            assertTrue(
                "ONION setupScript for $distribution must detach stdin with </dev/null",
                script.contains("</dev/null"),
            )
            assertTrue(
                "ONION setupScript for $distribution must write persistent torrc template",
                script.contains("/usr/local/share/gatta/onion-torrc"),
            )
            assertTrue(
                "ONION setupScript for $distribution must install /usr/local/bin/onion",
                script.contains("/usr/local/bin/onion"),
            )
            assertTrue(
                "ONION setupScript for $distribution must install /usr/local/bin/onion-up",
                script.contains("/usr/local/bin/onion-up"),
            )
        }
    }

    @Test
    fun rcloneProfileUsesPosixWrapperWithoutPython3AndIsRegistered() {
        for (distribution in listOf(LinuxDistribution.ALPINE, LinuxDistribution.DEBIAN)) {
            val spec = LinuxPackageProfiles.RCLONE.spec(distribution)
            assertEquals("RCLONE must only install rclone for $distribution", listOf("rclone"), spec.packages)
            val script = spec.setupScript
            assertNotNull("RCLONE setupScript must be present for $distribution", script)
            requireNotNull(script)
            assertTrue(script.contains("/usr/local/bin/gdrive-rclone"))
            assertFalse("RCLONE wrapper must not over-escape \$@", script.contains("\\\$@"))
            assertTrue(script.contains("command -v rclone >/dev/null 2>&1 && test -x /usr/local/bin/gdrive-rclone"))
        }

        assertTrue(
            "TerminalFileToolProvider must register gdrive_rclone",
            TerminalFileToolProvider.requirements.containsKey(GdriveRcloneTool.NAME),
        )

        val calls = mutableListOf<Pair<String, JSONObject>>()
        val runner: (String, JSONObject) -> AgentModelClient.ToolResult = { name, args ->
            calls += name to args
            AgentModelClient.ToolResult("""{"ok":true}""")
        }

        // list: must NOT hardcode identity=root
        GdriveRcloneTool.execute(runner, JSONObject().put("action", "list").put("source", "gdrive:/"))
        val (listTool, listArgs) = calls.removeAt(0)
        assertEquals("terminal", listTool)
        assertFalse("gdrive_rclone list must not force identity=root", listArgs.has("identity"))
        assertTrue(listArgs.getString("command").contains("/usr/local/bin/gdrive-rclone list --max-depth 1 'gdrive:/'"))

        // authorize without token_json: non-blocking terminal_job start
        GdriveRcloneTool.execute(runner, JSONObject().put("action", "authorize").put("source", "gdrive"))
        val (authJobTool, authJobArgs) = calls.removeAt(0)
        assertEquals("terminal_job", authJobTool)
        assertEquals("start", authJobArgs.getString("action"))
        assertFalse(authJobArgs.has("identity"))
        assertTrue(authJobArgs.getString("command").contains("BROWSER=/bin/true rclone config create 'gdrive' drive scope=drive"))

        // authorize with token_json: non-interactive exec
        val tokenJson = """{"access_token":"abc"}"""
        GdriveRcloneTool.execute(
            runner,
            JSONObject().put("action", "authorize").put("source", "gdrive").put("token_json", tokenJson),
        )
        val (authExecTool, authExecArgs) = calls.removeAt(0)
        assertEquals("terminal", authExecTool)
        assertEquals("exec", authExecArgs.getString("action"))
        assertFalse(authExecArgs.has("identity"))
        assertTrue(authExecArgs.getString("command").contains("--non-interactive"))
    }

    @Test
    fun privilegeToolProviderRemovesVulnDbToolsAndPreservesCoreAndEscalationTools() {
        val toolNames = PrivilegeToolProvider.requirements.keys

        assertTrue(
            "vulndb_*, vuln_attempt_*, and vuln_chain_* tools must be removed",
            toolNames.none {
                it.startsWith("vulndb_") || it.startsWith("vuln_attempt_") || it.startsWith("vuln_chain_")
            },
        )
        assertTrue(toolNames.contains("privilege_status"))
        assertTrue(toolNames.contains("privilege_degrade_audit"))
        assertTrue(toolNames.contains("persist_partition_backup"))
        assertTrue(toolNames.contains("escalation_status"))
        assertTrue(toolNames.contains("escalation_begin"))
        assertTrue(toolNames.contains("escalation_verify"))
        assertTrue(toolNames.contains("escalation_renew"))
        assertTrue(toolNames.contains("escalation_release"))
        assertTrue(toolNames.contains("escalation_policy"))
    }
}
