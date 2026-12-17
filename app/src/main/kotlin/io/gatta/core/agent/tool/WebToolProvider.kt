package io.gatta.core.agent.tool

import io.gatta.core.agent.device.LocalNetworkPermission
import io.gatta.core.agent.model.AgentHttpClient
import io.gatta.core.agent.model.AgentModelClient.ToolResult
import io.gatta.core.agent.web.AgentWebTools
import io.gatta.core.agent.web.WebHttpTransport
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal object WebToolProvider : AgentToolProvider {
    override val slot = ToolCatalogSlot.WEB
    override val requirements = appToolRequirements("web_search", "fetch_url")

    override fun declare(tools: JSONArray, options: ToolProviderOptions) {
        if (options.browserTools) AgentWebToolCatalog.appendTo(tools, includeSearch = options.localWebSearch)
    }

    override fun bind(environment: ToolProviderEnvironment): BoundToolProvider {
        val context = environment.context
        val webTools = AgentWebTools(
            transport = WebHttpTransport(AgentHttpClient.client),
            localNetworkAccess = { LocalNetworkPermission.accessState(context).name.lowercase(Locale.ROOT) },
        )
        return object : BoundToolProvider {
            override fun execute(name: String, args: JSONObject): ToolResult =
                ToolResult(if (!environment.browserToolsEnabled()) {
                    providerError("BROWSER_TOOLS_DISABLED", "请先启用网页搜索、读取与浏览器工具")
                } else webTools.execute(name, args))

            override fun close() = webTools.close()
        }
    }
}
