package io.gatta.core.agent.tool

import io.gatta.core.agent.context.PersonalSearchTools
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentSensitiveToolPolicy
import org.json.JSONObject

internal class StructuredDeviceToolExecution(
    private val structuredDeviceTools: AgentStructuredDeviceTools,
    private val deviceDirectToolsEnabled: () -> Boolean,
    private val deviceSensitiveReadToolsEnabled: () -> Boolean,
    private val deviceSensitiveActionToolsEnabled: () -> Boolean,
) : BoundToolProvider {
    override fun execute(name: String, args: JSONObject): AgentModelClient.ToolResult =
        structuredDeviceTools.execute(name, args) ?: textResult(errorResult("UNKNOWN_TOOL", "未知设备工具"))

    override fun preflight(
        toolName: String,
    ): AgentModelClient.ToolResult? {
        val error = when {
            toolName in DEVICE_DIRECT_TOOL_NAMES && !deviceDirectToolsEnabled() ->
                "DEVICE_DIRECT_TOOLS_DISABLED" to "请先启用设备直达工具"
            toolName in DEVICE_SENSITIVE_READ_TOOL_NAMES && !deviceSensitiveReadToolsEnabled() ->
                "DEVICE_SENSITIVE_READ_TOOLS_DISABLED" to "请先允许读取敏感设备信息"
            toolName in DEVICE_SENSITIVE_ACTION_TOOL_NAMES && !deviceSensitiveActionToolsEnabled() ->
                "DEVICE_SENSITIVE_ACTION_TOOLS_DISABLED" to "请先允许敏感设备操作"
            else -> null
        } ?: return null
        return AgentModelClient.ToolResult(
            content = errorResult(error.first, error.second),
            sensitive = toolName in DEVICE_SENSITIVE_READ_TOOL_NAMES ||
                toolName in DEVICE_SENSITIVE_ACTION_TOOL_NAMES,
        )
    }

    private fun errorResult(code: String, message: String): String =
        JSONObject()
            .put("ok", false)
            .put("code", code)
            .put("message", message)
            .toString()

    private fun textResult(content: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(content)

    private companion object {
        val DEVICE_DIRECT_TOOL_NAMES = AgentPhoneToolCatalog.direct + setOf(
            "set_alarm",
            "set_timer",
            "device_status",
            "inspect_app",
            "network_info",
            "top_memory_apps",
            "top_storage_apps",
            "media_control",
            "set_volume",
        )
        val DEVICE_SENSITIVE_READ_TOOL_NAMES =
            PersonalSearchTools.names + AgentPhoneToolCatalog.reads + AgentSensitiveToolPolicy.sensitiveDeviceReadTools
        val DEVICE_SENSITIVE_ACTION_TOOL_NAMES = AgentPhoneToolCatalog.writes + setOf(
            "set_setting",
            "set_device_state",
            "app_state_control",
        )
    }
}
