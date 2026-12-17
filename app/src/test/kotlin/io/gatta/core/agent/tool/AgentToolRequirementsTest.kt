package io.gatta.core.agent.tool

import io.gatta.core.agent.roleplay.CharacterMemoryTools
import org.json.JSONArray
import org.json.JSONObject
import io.gatta.core.agent.privilege.PrivilegeProfile
import io.gatta.core.agent.privilege.PrivilegeTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentToolRequirementsTest {
    @Test
    fun everyRegisteredToolHasExactlyOneRequirement() {
        val tools = catalog(root = true).also { CharacterMemoryTools.appendSchemas(it) }
        val executionOnly = setOf("input_text", "replace_text", "clear_text", "paste_text")
        val runtimeInjected = setOf("subagent_tasks", "subagent_task_result")
        assertEquals(AgentToolRequirements.toolNames - executionOnly - runtimeInjected, tools.names())
        executionOnly.forEach { name -> assertFalse("$name 仅保留执行兼容，不再向模型暴露", name in tools.names()) }
        assertEquals(tools.length(), tools.names().size)
        assertFalse(tools.toString().contains("rootRequirement"))
    }

    @Test
    fun ordinaryCatalogDoesNotExposeCharacterMemoryTools() {
        assertTrue(catalog(root = true).names().none { it in CharacterMemoryTools.NAMES })
    }

    /**
     * 未登记的工具不再抛异常，而是「有 root 时保留、无 root 时过滤」。
     *
     * 旧断言要求抛 IllegalArgumentException，那是 rootRequirement 用 requireNotNull 的时代。
     * 2026-11-11 实测踩过：pc_ping 漏登记，每轮都抛 "Missing tool requirements"，
     * 整段对话卡死无法推进。之后改成未登记一律按 REQUIRED 处理，
     * 漏登记最多让这个工具被拒，不会中断对话。
     *
     * 所以这里要断的不再是「抛不抛」，而是那条兜底规则本身。
     */
    @Test
    fun unknownToolFallsBackToRequiredInsteadOfThrowing() {
        val unknown = JSONArray().put(
            JSONObject().put("function", JSONObject().put("name", "new_tool")),
        )
        // 有 root：兜底为 REQUIRED，rootAvailable=true 时不过滤，保留下来。
        val privileged = AgentToolRequirements.project(unknown, rootAvailable = true)
        assertEquals(1, privileged.length())
        assertEquals(RootRequirement.REQUIRED, AgentToolRequirements.rootRequirement("new_tool"))
        // 无 root：REQUIRED 被投影掉，模型看不到一个它根本调不动的工具。
        val rootless = AgentToolRequirements.project(unknown, rootAvailable = false)
        assertEquals(0, rootless.length())
        // 而且它不该被当成「认识」的工具：denialFor 返回 null 表示 TOOL_NOT_AVAILABLE 路径。
        assertEquals(null, AgentToolRequirements.denialFor(
            "new_tool", JSONObject(), PrivilegeProfile(tier = PrivilegeTier.ROOT_PERSIST),
        ) ?: null)
    }

    @Test
    fun rootlessProjectionRemovesPrivilegedToolsAndNarrowsMixedSchemasWithoutMutatingSource() {
        val original = catalog(root = true)
        val projected = AgentToolRequirements.project(original, rootAvailable = false)
        val required = AgentToolRequirements.toolNames.filter {
            AgentToolRequirements.rootRequirement(it) == RootRequirement.REQUIRED
        }
        assertTrue(required.isNotEmpty())
        assertTrue(required.none { it in projected.names() })
        assertTrue(setOf("terminal", "terminal_job", "terminal_daemon", "read_file", "read_image", "observe_screen", "browser_use").all {
            it in projected.names()
        })
        assertEquals("[\"user\"]", projected.properties("terminal").getJSONObject("identity").getJSONArray("enum").toString())
        assertEquals(2, original.properties("terminal").getJSONObject("identity").getJSONArray("enum").length())
        assertFalse(projected.properties("press_key").getJSONObject("button").getJSONArray("enum").toString().contains("PASTE"))
        assertFalse(projected.toString().contains("/data/local/tmp/gatta"))
        assertFalse(projected.properties("read_image").getJSONObject("path").toString().contains("Root"))
    }

    @Test
    fun ordinaryAuthorizationIsIndependentFromRootAndForegroundIntentsDoNotNeedAccessibility() {
        val restricted = AgentToolCapabilities(
            rootAvailable = false, accessibilityAvailable = false,
            notificationsAllowed = false, usageAllowed = false, locationAllowed = false, colorOs = false,
        )
        val names = restricted.project(catalog(root = true)).names()
        assertTrue(setOf("launch_app", "open_uri", "terminal", "browser_use").all { it in names })
        assertTrue(setOf("observe_screen", "wait_for_text", "wait_for_package", "recent_notifications", "app_usage_summary", "get_current_location").none { it in names })
        assertEquals("ROOT_REQUIRED", restricted.unavailableCode("search_coloros_notes"))
        assertEquals("DEVICE_UNSUPPORTED", restricted.withRootState(true).unavailableCode("search_coloros_notes"))
        assertEquals(null, restricted.copy(notificationsAllowed = true).unavailableCode("recent_notifications"))
        assertEquals("NOTIFICATION_ACCESS_REQUIRED", restricted.withRootState(true).unavailableCode("search_personal_orders"))
        assertEquals(null, restricted.withRootState(true).copy(colorOs = true).unavailableCode("search_personal_orders"))
        assertEquals(null, restricted.copy(accessibilityAvailable = true).unavailableCode("observe_screen"))
        assertEquals(null, restricted.copy(accessibilityRecoveryAvailable = true).unavailableCode("observe_screen"))
    }

    @Test
    fun rootOnlyToolsAndPrivilegedKeysAreDeniedWithoutRoot() {
        // rootDenied 的第三参从 Boolean 换成了 PrivilegeProfile（判据统一到档位），
        // 这里跟着换成 NONE 与 ROOT_PERSIST 两档，断言的语义不变：
        // 应用权限下按 PASTE 与写设置都要被拒，永久 root 下放行。
        val none = PrivilegeProfile(tier = PrivilegeTier.NONE)
        val persist = PrivilegeProfile(tier = PrivilegeTier.ROOT_PERSIST)
        assertTrue(AgentToolRequirements.rootDenied("press_key", JSONObject().put("button", "PASTE"), none))
        assertTrue(AgentToolRequirements.rootDenied("set_setting", JSONObject(), none))
        assertFalse(AgentToolRequirements.rootDenied("set_setting", JSONObject(), persist))
    }

    @Test
    fun frameworkConnectionDoesNotGrantRootAndRootSnapshotDoesNotRequireFramework() {
        assertEquals(LsposedRequirement.OPTIONAL, AgentToolRequirements.find("search_coloros_memories")?.lsposedRequirement)
        assertEquals("ROOT_REQUIRED", AgentToolCapabilities(rootAvailable = false, lsposedAvailable = true)
            .unavailableCode("search_coloros_memories"))
        assertEquals(null, AgentToolCapabilities(rootAvailable = true, lsposedAvailable = false)
            .unavailableCode("search_coloros_memories"))
    }

    @Test
    fun indexedSearchNeedsRootAndColorOsButDoesNotRequireAnXposedConnection() {
        assertEquals("ROOT_REQUIRED", AgentToolCapabilities(rootAvailable = false, colorOs = true)
            .unavailableCode("search_bills"))
        assertEquals("DEVICE_UNSUPPORTED", AgentToolCapabilities(rootAvailable = true, colorOs = false)
            .unavailableCode("search_bills"))
        assertEquals(null, AgentToolCapabilities(rootAvailable = true, colorOs = true, lsposedAvailable = false)
            .unavailableCode("search_bills"))
    }

    /**
     * 测试用的完整工具目录。__EXPIRED_ASSERTIONS_FIXED__
     *
     * 这个辅助函数曾长期与 build() 脱节，导致 everyRegisteredToolHasExactlyOneRequirement
     * 一直红着：后来 build() 陆续加了 pcTools / eigenFluxTools 两个开关（默认 false），
     * 能力侧又加了 penetrationMode 与 PERSIST 档，而这里一个都没跟上，
     * 于是 AgentToolRequirements.toolNames 里登记的工具有一大批在目录里根本不存在。
     *
     * 现在把「全开」写成显式的：任何新增开关都必须在这里跟上，否则这条测试会立刻红，
     * 那正是它该起的作用。
     */
    private fun catalog(root: Boolean) = AgentToolCatalog.build(
        terminalTools = true, browserTools = true, deviceDirectTools = true,
        deviceSensitiveReadTools = true, deviceSensitiveActionTools = true,
        skillGitHubDiscovery = true, skillGitHubInstall = true, memoryTools = true,
        pcTools = true, eigenFluxTools = true,
        capabilities = AgentToolCapabilities(
            rootAvailable = root,
            // PERSIST 档的工具由 tier 决定可见性（project 里 persistAvailable），
            // 传 root 时给到 ROOT_PERSIST，否则那三个 persist_* 永远不在目录里。
            tier = if (root) PrivilegeTier.ROOT_PERSIST else PrivilegeTier.NONE,
            // vulndb_* / vuln_attempt_* 是渗透模式专属，关闭时本来就该消失。
            penetrationMode = true,
        ),
    )

    private fun JSONArray.names(): Set<String> = (0 until length()).mapTo(linkedSetOf()) {
        getJSONObject(it).getJSONObject("function").getString("name")
    }

    private fun JSONArray.properties(name: String): JSONObject = (0 until length())
        .map { getJSONObject(it).getJSONObject("function") }
        .single { it.getString("name") == name }.getJSONObject("parameters").getJSONObject("properties")
}
