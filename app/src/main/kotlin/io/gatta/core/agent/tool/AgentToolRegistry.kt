package io.gatta.core.agent.tool

import android.content.Context
import io.gatta.core.agent.device.BoundedRootCommandExecutor
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.runtime.AgentRunController
import org.json.JSONArray
import org.json.JSONObject

internal enum class ToolCatalogSlot { CONTEXT, ASK, PRIVILEGE, GESTURE, TEXT, IMAGE, DEVICE, WEB, BROWSER, SKILL, MEMORY, TERMINAL, PC, EIGENFLUX, ONION }

internal data class ToolProviderOptions(
    val browserTools: Boolean,
    val localWebSearch: Boolean,
    val memoryTools: Boolean,
    val memoryWritable: Boolean,
    val deviceDirectTools: Boolean = true,
    val deviceSensitiveReadTools: Boolean = false,
    val deviceSensitiveActionTools: Boolean = false,
    val skillGitHubDiscovery: Boolean = false,
    val skillGitHubInstall: Boolean = false,
    val terminalTools: Boolean = false,
    val pcTools: Boolean = false,
    val eigenFluxTools: Boolean = false,
    val onionTools: Boolean = false,
)

internal data class ToolProviderEnvironment(
    val context: Context,
    val browserToolsEnabled: () -> Boolean,
    val memoryToolsEnabled: () -> Boolean,
    val memoryWritable: Boolean,
    val gui: GuiToolExecution,
    val device: StructuredDeviceToolExecution,
    val terminal: TerminalFileToolExecution,
    val skills: SkillToolExecution,
    val browser: BrowserToolExecution,
    val rootCommandExecutor: BoundedRootCommandExecutor,
    /** 降级演练要重入派发器；只在工具被调用时求值，不会在绑定阶段形成环。 */
    val reentrant: (AgentModelClient.ToolCall) -> AgentModelClient.ToolResult,
    val runController: AgentRunController? = null,
)

internal interface AgentToolProvider {
    val slot: ToolCatalogSlot
    val requirements: Map<String, LocalToolRequirement>
    val toolNames: Set<String> get() = requirements.keys
    fun declare(tools: JSONArray, options: ToolProviderOptions)
    fun bind(environment: ToolProviderEnvironment): BoundToolProvider
}

internal fun interface BoundToolProvider : AutoCloseable {
    fun execute(name: String, args: JSONObject): AgentModelClient.ToolResult
    fun dispatch(call: AgentModelClient.ToolCall, args: JSONObject, guiGeneration: Long?): AgentModelClient.ToolResult =
        execute(call.name, args)
    fun preflight(name: String): AgentModelClient.ToolResult? = null
    override fun close() = Unit
}

internal object AgentToolRegistry {
    private val registry = ToolProviderRegistry(listOf(
        ContextToolProvider, AgentToolGroupRouterProvider, AskToolProvider, PrivilegeToolProvider, GestureToolProvider, TextSystemToolProvider,
        ImageGenerationToolProvider, StructuredDeviceToolProvider, WebToolProvider, BrowserToolProvider,
        SkillToolProvider, MemoryToolProvider, TerminalFileToolProvider, PcControlToolProvider, EigenFluxToolProvider,
        OnionToolProvider,
    ))
    val requirements: Map<String, LocalToolRequirement> get() = registry.requirements
    val toolNames: Set<String> get() = requirements.keys
    /** 工具名到所属 slot；目录层兜底用。 */
    fun slotOf(name: String): ToolCatalogSlot? = registry.slotOf(name)
    fun appendTo(slot: ToolCatalogSlot, tools: JSONArray, options: ToolProviderOptions) = registry.declare(slot, tools, options)
    fun bind(environment: ToolProviderEnvironment): BoundToolRegistry = registry.bind(environment)
}

internal class ToolProviderRegistry(providers: List<AgentToolProvider>) {
    private val providers = providers.toList()
    private val bySlot = providers.groupBy { it.slot }
    val requirements: Map<String, LocalToolRequirement> = buildMap {
        for (provider in this@ToolProviderRegistry.providers) {
            check(provider.toolNames == provider.requirements.keys) { "Provider metadata mismatch: ${provider.slot}" }
            for ((name, requirement) in provider.requirements) check(put(name, requirement) == null) { "Duplicate tool provider: $name" }
        }
    }
    val toolNames: Set<String> = requirements.keys
    fun slotOf(name: String): ToolCatalogSlot? = providers.firstOrNull { name in it.toolNames }?.slot
    fun declare(slot: ToolCatalogSlot, tools: JSONArray, options: ToolProviderOptions) {
        for (provider in bySlot[slot].orEmpty()) {
            val declared = JSONArray(); provider.declare(declared, options)
            val names = HashSet<String>()
            for (i in 0 until declared.length()) {
                val name = declared.getJSONObject(i).getJSONObject("function").getString("name")
                check(name in provider.toolNames && names.add(name)) { "Invalid provider schema: $name" }
            }
            for (i in 0 until declared.length()) tools.put(declared.getJSONObject(i))
        }
    }
    fun bind(environment: ToolProviderEnvironment): BoundToolRegistry {
        val handlers = LinkedHashMap<String, BoundToolProvider>(); val bound = ArrayList<BoundToolProvider>()
        try {
            for (provider in providers) {
                val instance = provider.bind(environment); bound += instance
                for (name in provider.toolNames) check(handlers.put(name, instance) == null) { "Duplicate tool handler: $name" }
            }
            return BoundToolRegistry(handlers, bound)
        } catch (failure: Throwable) {
            for (instance in bound.asReversed()) runCatching { instance.close() }.exceptionOrNull()?.let { if (it !== failure) failure.addSuppressed(it) }
            throw failure
        }
    }
}

internal class BoundToolRegistry(private val handlers: Map<String, BoundToolProvider>, private val providers: List<BoundToolProvider>) : AutoCloseable {
    private fun handler(name: String): BoundToolProvider? =
        handlers[name] ?: handlers[io.gatta.core.agent.context.PersonalSearchTools.canonical(name)]

    fun preflight(name: String): AgentModelClient.ToolResult? = handler(name)?.preflight(name)
    fun dispatch(call: AgentModelClient.ToolCall, args: JSONObject, guiGeneration: Long?): AgentModelClient.ToolResult? =
        handler(call.name)?.dispatch(call, args, guiGeneration)
    override fun close() {
        var failure: Throwable? = null
        for (provider in providers.asReversed()) try { provider.close() } catch (e: Throwable) {
            val first = failure; if (first == null) failure = e else if (first !== e) first.addSuppressed(e)
        }
        failure?.let { throw it }
    }
}

internal fun appToolRequirements(vararg names: String): Map<String, LocalToolRequirement> = names.associateWith { LocalToolRequirement(RootRequirement.NONE) }
internal fun providerError(code: String, message: String): String = JSONObject().put("ok", false).put("code", code).put("message", message).toString()
