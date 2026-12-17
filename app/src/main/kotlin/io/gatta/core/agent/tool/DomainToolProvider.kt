package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.eigenflux.EigenFluxTools
import io.gatta.core.agent.pc.PcControlTools
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.runBlocking

/** Preserve audited declarations while the existing domain executors own execution state. */
internal class DomainToolProvider(
    override val slot: ToolCatalogSlot,
    private val schemas: (JSONArray, ToolProviderOptions) -> Unit,
    private val execution: (ToolProviderEnvironment) -> BoundToolProvider,
    private val executionOnly: Set<String> = emptySet(),
) : AgentToolProvider {
    override val requirements: Map<String, LocalToolRequirement> by lazy {
        val declared = JSONArray().also { schemas(it, ALL_TOOL_OPTIONS) }
        buildMap {
            for (i in 0 until declared.length()) {
                val name = declared.getJSONObject(i).getJSONObject("function").getString("name")
                check(put(name, checkNotNull(AgentToolRequirements.findBase(name)) { "Missing tool requirement: $name" }) == null) {
                    "Duplicate domain schema: $name"
                }
            }
            for (name in executionOnly) {
                check(put(name, checkNotNull(AgentToolRequirements.findBase(name))) == null)
            }
        }
    }
    override fun declare(tools: JSONArray, options: ToolProviderOptions) = schemas(tools, options)
    override fun bind(environment: ToolProviderEnvironment): BoundToolProvider = execution(environment)
}

private val ALL_TOOL_OPTIONS = ToolProviderOptions(
    browserTools = true, localWebSearch = true, memoryTools = true, memoryWritable = true,
    deviceDirectTools = true, deviceSensitiveReadTools = true, deviceSensitiveActionTools = true,
    skillGitHubDiscovery = true, skillGitHubInstall = true, terminalTools = true,
    pcTools = true, eigenFluxTools = true,
)

private fun bindGui(environment: ToolProviderEnvironment): BoundToolProvider = object : BoundToolProvider {
    override fun execute(name: String, args: JSONObject) = environment.gui.execute(name, args, null)
    override fun dispatch(call: AgentModelClient.ToolCall, args: JSONObject, guiGeneration: Long?) =
        environment.gui.execute(call.name, args, guiGeneration)
}

internal val ContextToolProvider: AgentToolProvider = DomainToolProvider(
    ToolCatalogSlot.CONTEXT, { tools, _ -> AgentContextAppToolCatalog.appendTo(tools) }, ::bindGui,
)
internal val GestureToolProvider: AgentToolProvider = DomainToolProvider(
    ToolCatalogSlot.GESTURE, { tools, _ -> AgentGestureToolCatalog.appendTo(tools) }, ::bindGui,
)
internal val TextSystemToolProvider: AgentToolProvider = DomainToolProvider(
    ToolCatalogSlot.TEXT, { tools, _ -> AgentTextSystemToolCatalog.appendTo(tools) }, ::bindGui,
    executionOnly = setOf("input_text", "replace_text", "clear_text", "paste_text"),
)
internal val BrowserToolProvider: AgentToolProvider = DomainToolProvider(
    ToolCatalogSlot.BROWSER,
    { tools, options -> if (options.browserTools) AgentBrowserToolCatalog.appendTo(tools) },
    { environment -> object : BoundToolProvider {
        override fun execute(name: String, args: JSONObject) = environment.browser.execute(args, "")
        override fun dispatch(call: AgentModelClient.ToolCall, args: JSONObject, guiGeneration: Long?) =
            environment.browser.execute(args, call.id)
    } },
)
internal val SkillToolProvider: AgentToolProvider = DomainToolProvider(
    ToolCatalogSlot.SKILL,
    { tools, options -> AgentSkillToolCatalog.appendTo(tools, options.skillGitHubDiscovery, options.skillGitHubInstall) },
    { environment -> BoundToolProvider(environment.skills::execute) },
)
internal val PcControlToolProvider: AgentToolProvider = DomainToolProvider(
    ToolCatalogSlot.PC,
    { tools, options -> if (options.pcTools) PcControlTools.appendTo(tools) },
    { environment -> BoundToolProvider { name, args ->
        AgentModelClient.ToolResult(runBlocking { PcControlTools.execute(environment.context, name, args) })
    } },
)
internal val EigenFluxToolProvider: AgentToolProvider = DomainToolProvider(
    ToolCatalogSlot.EIGENFLUX,
    { tools, options -> if (options.eigenFluxTools) EigenFluxTools.appendTo(tools) },
    { environment -> BoundToolProvider { name, args ->
        AgentModelClient.ToolResult(runBlocking { EigenFluxTools.execute(environment.context, name, args) })
    } },
)
