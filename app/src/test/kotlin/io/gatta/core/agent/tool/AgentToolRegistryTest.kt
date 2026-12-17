package io.gatta.core.agent.tool

import io.gatta.core.agent.eigenflux.EigenFluxTools
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.pc.PcControlTools
import io.gatta.core.agent.privilege.PrivilegeTier
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentToolRegistryTest {
    private val migrated = setOf("ask_user_question", "generate_image", "web_search", "fetch_url", "memory_get", "memory_write")

    @Test
    fun migratedSchemasMatchLegacyInOriginalOrderForEverySwitchCombination() {
        assertTrue(AgentToolRegistry.requirements.keys.containsAll(migrated))
        for (name in migrated) {
            assertEquals(LocalToolRequirement(RootRequirement.NONE), AgentToolRequirements.find(name))
        }
        for (mask in 0..15) {
            val browser = mask and 1 != 0
            val search = mask and 2 != 0
            val memory = mask and 4 != 0
            val writable = mask and 8 != 0
            val expected = JSONArray().also { tools ->
                AgentAskToolCatalog.appendTo(tools)
                AgentImageGenToolCatalog.appendTo(tools)
                if (browser) AgentWebToolCatalog.appendTo(tools, includeSearch = search)
                if (memory) AgentMemoryToolCatalog.appendTo(tools, writable = writable)
            }
            val actual = AgentToolCatalog.build(
                terminalTools = true,
                browserTools = browser,
                localWebSearch = search,
                memoryTools = memory,
                memoryWritable = writable,
                capabilities = AgentToolCapabilities(rootAvailable = false),
            )
            fun JSONArray.migratedTools(): List<JSONObject> = (0 until length())
                .map { getJSONObject(it) }
                .filter { it.getJSONObject("function").getString("name") in migrated }
            val expectedTools = expected.migratedTools()
            val actualTools = actual.migratedTools()
            assertEquals("switch mask $mask", expectedTools.size, actualTools.size)
            for ((wanted, got) in expectedTools.zip(actualTools)) {
                assertEquals("switch mask $mask", canonical(wanted), canonical(got))
            }
        }
    }

    @Test
    fun ordinaryCatalogPreservesSchemaOrderAndOptionsAcrossPermissionTiers() {
        for (tier in PrivilegeTier.entries) {
            for (mode in 0..2) {
                val enabled = mode != 0
                val write = mode == 2
                val capabilities = AgentToolCapabilities(
                    rootAvailable = tier.atLeast(PrivilegeTier.ROOT_TEMP), tier = tier,
                )
                val oldSchemas = JSONArray().also { tools ->
                    AgentContextAppToolCatalog.appendTo(tools)
                    AgentAskToolCatalog.appendTo(tools)
                    AgentGestureToolCatalog.appendTo(tools)
                    AgentTextSystemToolCatalog.appendTo(tools)
                    AgentImageGenToolCatalog.appendTo(tools)
                    AgentDeviceToolCatalog.appendTo(tools, enabled, enabled, write)
                    if (enabled) {
                        AgentWebToolCatalog.appendTo(tools, includeSearch = write)
                        AgentBrowserToolCatalog.appendTo(tools)
                    }
                    AgentSkillToolCatalog.appendTo(tools, enabled, write)
                    if (enabled) {
                        AgentMemoryToolCatalog.appendTo(tools, writable = write)
                        AgentFileVisionToolCatalog.appendTo(tools)
                        AgentTerminalToolCatalog.appendTo(tools)
                        AgentFileToolCatalog.appendTo(tools)
                        PcControlTools.appendTo(tools)
                        EigenFluxTools.appendTo(tools)
                    }
                }
                val expected = capabilities.project(oldSchemas).asTools()
                val actual = AgentToolCatalog.build(
                    terminalTools = enabled, browserTools = enabled, localWebSearch = write,
                    deviceDirectTools = enabled, deviceSensitiveReadTools = enabled, deviceSensitiveActionTools = write,
                    skillGitHubDiscovery = enabled, skillGitHubInstall = write,
                    memoryTools = enabled, memoryWritable = write, pcTools = enabled, eigenFluxTools = enabled,
                    capabilities = capabilities,
                ).asTools().filter { it.getJSONObject("function").getString("name") in AgentToolRegistry.toolNames }
                assertEquals("$tier / $mode", expected.size, actual.size)
                for ((before, after) in expected.zip(actual)) {
                    assertEquals("$tier / $mode", canonical(before), canonical(after))
                }
            }
        }
    }

    @Test
    fun dispatchCarriesTheOriginalCallArgumentsAndGuiGeneration() {
        val args = JSONObject().put("x", 1)
        val call = AgentModelClient.ToolCall("call-7", "tap", args.toString(), round = 4)
        val provider = object : BoundToolProvider {
            override fun execute(name: String, args: JSONObject): AgentModelClient.ToolResult = error("dispatch lost call metadata")
            override fun dispatch(
                call: AgentModelClient.ToolCall,
                args: JSONObject,
                guiGeneration: Long?,
            ): AgentModelClient.ToolResult = AgentModelClient.ToolResult("${call.id}/${call.round}/$guiGeneration/${args.getInt("x")}")
        }
        val registry = BoundToolRegistry(mapOf("tap" to provider), listOf(provider))
        assertEquals("call-7/4/13/1", registry.dispatch(call, args, 13L)?.content)
        assertNull(registry.dispatch(call.copy(name = "missing"), args, null))
        assertTrue(setOf("input_text", "replace_text", "clear_text", "paste_text").all { it in AgentToolRegistry.toolNames })
    }

    @Test
    fun duplicateProviderNamesAreRejectedBeforeBinding() {
        assertThrows(IllegalStateException::class.java) {
            ToolProviderRegistry(listOf(MemoryToolProvider, MemoryToolProvider))
        }
    }

    @Test
    fun memoryPreflightPreservesSensitiveRejectionsAndReadOnlyPrecedence() {
        var inspected = 0
        var enabled = false
        val readonly = MemoryToolExecution({ inspected++; enabled }, memoryWritable = false)
        val rejected = readonly.preflight("memory_write")!!
        assertEquals("REAL_MEMORY_READ_ONLY", JSONObject(rejected.content).getString("code"))
        assertTrue(rejected.sensitive)
        assertEquals(0, inspected)
        val disabled = readonly.preflight("memory_get")!!
        assertEquals("MEMORY_DISABLED", JSONObject(disabled.content).getString("code"))
        assertTrue(disabled.sensitive)
        enabled = true
        assertNull(readonly.preflight("memory_get"))
    }

    private fun JSONArray.asTools(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

    /** 按键名排序后序列化：org.json 内部是 HashMap，直接比 toString 顺序不稳，测试库也没有 similar()。 */
    private fun canonical(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> value.keys().asSequence().sorted()
            .joinToString(",", "{", "}") { key -> JSONObject.quote(key) + ":" + canonical(value.opt(key)) }
        is JSONArray -> (0 until value.length())
            .joinToString(",", "[", "]") { index -> canonical(value.opt(index)) }
        is Number, is Boolean -> value.toString()
        else -> JSONObject.quote(value.toString())
    }
}
