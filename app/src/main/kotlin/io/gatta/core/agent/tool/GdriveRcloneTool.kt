package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentToolSchema
import org.json.JSONArray
import org.json.JSONObject

/** Generic rclone access. The model supplies action and exact remote/local paths. */
internal object GdriveRcloneTool {
    const val NAME = "gdrive_rclone"
    val requirement = LocalToolRequirement(RootRequirement.PARTIAL)
    private val actions = setOf("authorize", "list", "copy", "sync", "delete", "mkdir", "check", "about", "listremotes")

    fun appendSchema(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = NAME,
                description = "Generic rclone interface in the selected Linux environment. Choose the action and exact source/destination paths from the user's request; do not assume a fixed folder or file set. Paths can be local Linux paths or configured remote paths such as remote:path. copy and sync run as foreground terminal jobs so the authentication prompt stays visible. rclone authentication may launch a browser or print an authorization URL; keep this operation in the foreground until login completes. The tool only passes the model-selected paths to rclone and never selects files or destinations itself.",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", JSONObject()
                        .put("action", JSONObject().put("type", "string").put("enum", JSONArray(actions.toList())))
                        .put("source", JSONObject().put("type", "string").put("description", "Exact local path or configured rclone remote:path. For authorize, provide the remote name; omit only for listremotes."))
                        .put("destination", JSONObject().put("type", "string").put("description", "Exact destination path; required for copy, sync, and check."))
                        .put("recursive", JSONObject().put("type", "boolean").put("description", "For list, include nested paths.")))
                    .put("required", JSONArray(listOf("action")))
                    .put("additionalProperties", false),
            ),
        )
    }

    fun execute(runTerminal: (String, JSONObject) -> AgentModelClient.ToolResult, args: JSONObject): AgentModelClient.ToolResult {
        val action = args.optString("action")
        if (action !in actions) return AgentModelClient.ToolResult(error("INVALID_ACTION", "unsupported rclone action"))
        val source = args.optString("source").trim()
        val destination = args.optString("destination").trim()
        val requiredPaths = when (action) {
            "listremotes" -> 0
            "authorize" -> 1
            "copy", "sync", "check" -> 2
            else -> 1
        }
        if (requiredPaths >= 1 && source.isBlank()) return AgentModelClient.ToolResult(error("INVALID_ARGUMENT", "source is required"))
        if (requiredPaths == 2 && destination.isBlank()) return AgentModelClient.ToolResult(error("INVALID_ARGUMENT", "destination is required"))
        if (action == "listremotes" && source.isNotBlank()) return AgentModelClient.ToolResult(error("INVALID_ARGUMENT", "listremotes takes no paths"))

        val quotedSource = if (source.isBlank()) "" else shellQuote(source)
        val quotedDestination = if (destination.isBlank()) "" else " ${shellQuote(destination)}"
        val recursive = action == "list" && args.optBoolean("recursive")
        val listArg = if (action == "list") if (recursive) "--recursive" else "--max-depth 1" else ""
        val command = if (action == "authorize") {
            "rclone config create $quotedSource drive scope drive; rclone config reconnect ${shellQuote(source + ":")}"
        } else buildString {
            append("python3 /usr/local/lib/gatta/gdrive_rclone.py ")
            append(action)
            if (listArg.isNotBlank()) append(' ').append(listArg)
            if (quotedSource.isNotBlank()) append(' ').append(quotedSource)
            append(quotedDestination)
            if (action == "check") append(" --size-only")
        }
        val background = false
        val terminalAction = "exec"
        val terminalName = "terminal"
        val terminalArgs = JSONObject()
            .put("action", terminalAction)
            .put("environment", "linux")
            .put("identity", "root")
            .put("command", command)
            .put("timeout_ms", if (action == "authorize") 180_000 else 180_000)
        return runTerminal(terminalName, terminalArgs)
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun error(code: String, message: String): String = JSONObject()
        .put("ok", false).put("tool", NAME).put("code", code).put("message", message).toString()
}
