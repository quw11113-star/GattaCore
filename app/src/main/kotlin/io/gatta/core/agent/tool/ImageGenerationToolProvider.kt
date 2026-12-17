package io.gatta.core.agent.tool

import io.gatta.core.data.datastore.SettingsDataStore
import kotlinx.coroutines.runBlocking
import org.json.JSONArray

internal object ImageGenerationToolProvider : AgentToolProvider {
    override val slot = ToolCatalogSlot.IMAGE
    override val requirements = appToolRequirements(AgentImageGenToolCatalog.TOOL_NAME)

    override fun declare(tools: JSONArray, options: ToolProviderOptions) = AgentImageGenToolCatalog.appendTo(tools)

    override fun bind(environment: ToolProviderEnvironment): BoundToolProvider {
        val generator = AgentImageGenerationTool(environment.context) { SettingsDataStore.imageGenerationSettings() }
        return BoundToolProvider { _, args -> runBlocking { generator.generate(args) } }
    }
}
