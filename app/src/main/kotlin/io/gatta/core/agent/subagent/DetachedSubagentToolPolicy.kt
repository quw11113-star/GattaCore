package io.gatta.core.agent.subagent

import io.gatta.core.agent.tool.AgentToolRequirements
import org.json.JSONArray
import org.json.JSONObject

/**
 * Detached tasks use the same non-GUI local/MCP tool runtime as the main agent.
 * Only physical/interactive GUI tools and recursive subagent tools are blocked;
 * ProfileRestrictedSubagentToolExecutor applies this gate at execution time too.
 */
internal object DetachedSubagentToolPolicy {
    fun isAllowed(toolName: String): Boolean =
        toolName !in SubagentProfile.FORBIDDEN_TOOLS &&
            !AgentToolRequirements.requiresGuiControl(toolName) &&
            !AgentToolRequirements.requiresAccessibility(toolName)

    /** Filter model-visible schemas as well as enforcing the final execution gate. */
    fun filterTools(tools: JSONArray): JSONArray = JSONArray().also { filtered ->
        for (index in 0 until tools.length()) {
            val item = tools.optJSONObject(index) ?: continue
            val name = item.optJSONObject("function")?.optString("name").orEmpty()
            if (isAllowed(name)) filtered.put(JSONObject(item.toString()))
        }
    }
}
