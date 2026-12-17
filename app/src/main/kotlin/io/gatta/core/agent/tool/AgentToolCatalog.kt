package io.gatta.core.agent.tool

import org.json.JSONArray

/** 声明模型可见的工具及其 JSON Schema；不包含任何执行逻辑。 */
internal object AgentToolCatalog {
    fun build(
        terminalTools: Boolean,
        browserTools: Boolean,
        deviceDirectTools: Boolean = true,
        deviceSensitiveReadTools: Boolean = false,
        deviceSensitiveActionTools: Boolean = false,
        skillGitHubDiscovery: Boolean = false,
        skillGitHubInstall: Boolean = false,
        memoryTools: Boolean = false,
        memoryWritable: Boolean = true,
        capabilities: AgentToolCapabilities = AgentToolCapabilities(rootAvailable = true),
        localWebSearch: Boolean = true,
        pcTools: Boolean = false,
        eigenFluxTools: Boolean = false,
        onionTools: Boolean = false,
        routerMode: Boolean = false,
        unlockedGroups: Set<String> = emptySet(),
    ): JSONArray =
        capabilities.project(JSONArray().also { tools ->
            val options = ToolProviderOptions(
                browserTools = browserTools,
                localWebSearch = localWebSearch,
                memoryTools = memoryTools,
                memoryWritable = memoryWritable,
                deviceDirectTools = deviceDirectTools,
                deviceSensitiveReadTools = deviceSensitiveReadTools,
                deviceSensitiveActionTools = deviceSensitiveActionTools,
                skillGitHubDiscovery = skillGitHubDiscovery,
                skillGitHubInstall = skillGitHubInstall,
                terminalTools = terminalTools,
                pcTools = pcTools,
                eigenFluxTools = eigenFluxTools,
                onionTools = onionTools,
            )
            if (routerMode) {
                // 目录层模式：核心组常驻，其余按任务解锁；只额外暴露两个路由工具。
                for (slot in AgentToolGroupRouter.CORE_SLOTS) {
                    AgentToolRegistry.appendTo(slot, tools, options)
                }
                for (slot in ToolCatalogSlot.values()) {
                    if (slot in AgentToolGroupRouter.CORE_SLOTS) continue
                    val key = AgentToolGroupRouter.keyOf(slot) ?: continue
                    if (key in unlockedGroups) AgentToolRegistry.appendTo(slot, tools, options)
                }
                AgentToolGroupRouter.declare(tools)
            } else {
                AgentToolRegistry.appendTo(ToolCatalogSlot.CONTEXT, tools, options)
                AgentToolRegistry.appendTo(ToolCatalogSlot.ASK, tools, options)
                AgentToolRegistry.appendTo(ToolCatalogSlot.PRIVILEGE, tools, options)
                AgentToolRegistry.appendTo(ToolCatalogSlot.GESTURE, tools, options)
                AgentToolRegistry.appendTo(ToolCatalogSlot.TEXT, tools, options)
                AgentToolRegistry.appendTo(ToolCatalogSlot.IMAGE, tools, options)
                AgentToolRegistry.appendTo(ToolCatalogSlot.DEVICE, tools, options)
                AgentToolRegistry.appendTo(ToolCatalogSlot.WEB, tools, options)
                AgentToolRegistry.appendTo(ToolCatalogSlot.BROWSER, tools, options)
                AgentToolRegistry.appendTo(ToolCatalogSlot.SKILL, tools, options)
                AgentToolRegistry.appendTo(ToolCatalogSlot.MEMORY, tools, options)
                AgentToolRegistry.appendTo(ToolCatalogSlot.TERMINAL, tools, options)
                AgentToolRegistry.appendTo(ToolCatalogSlot.PC, tools, options)
                AgentToolRegistry.appendTo(ToolCatalogSlot.EIGENFLUX, tools, options)
                AgentToolRegistry.appendTo(ToolCatalogSlot.ONION, tools, options)
            }
        })
}
