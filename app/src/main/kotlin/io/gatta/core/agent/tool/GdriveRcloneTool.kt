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
    private val safeRemoteName = Regex("^[A-Za-z0-9._-]+$")

    fun appendSchema(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = NAME,
                description = "Generic rclone interface in the selected Linux environment for Google Drive and other remote storage. Choose the action and exact source/destination paths from the user's request; do not assume a fixed folder or file set. Paths can be local Linux paths or configured remote paths such as remote:path. When action is 'authorize' with token_json, the remote is created non-interactively. When action is 'authorize' without token_json, it starts a background terminal_job (BROWSER=/bin/true rclone config create <remote> drive scope=drive) that prints the local OAuth URL (http://127.0.0.1:53682/auth?...) without blocking; read the job output with terminal_job(action='read', ...) and present the URL to the user.",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("action", JSONObject().put("type", "string").put("enum", JSONArray(actions.toList())))
                            .put("source", JSONObject().put("type", "string").put("description", "Exact local path or configured rclone remote:path. For authorize, provide the remote name; omit only for listremotes."))
                            .put("destination", JSONObject().put("type", "string").put("description", "Exact destination path; required for copy, sync, and check."))
                            .put("recursive", JSONObject().put("type", "boolean").put("description", "For list, include nested paths."))
                            .put("token_json", JSONObject().put("type", "string").put("description", "Optional OAuth token JSON for action='authorize' to configure the Google Drive remote non-interactively.")),
                    )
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
        val tokenJson = args.optString("token_json").trim()
        val requiredPaths = when (action) {
            "listremotes" -> 0
            "authorize" -> 1
            "copy", "sync", "check" -> 2
            else -> 1
        }
        if (requiredPaths >= 1 && source.isBlank()) return AgentModelClient.ToolResult(error("INVALID_ARGUMENT", "source is required"))
        if (requiredPaths == 2 && destination.isBlank()) return AgentModelClient.ToolResult(error("INVALID_ARGUMENT", "destination is required"))
        if (action == "listremotes" && source.isNotBlank()) return AgentModelClient.ToolResult(error("INVALID_ARGUMENT", "listremotes takes no paths"))

        if (action == "authorize") {
            if (!safeRemoteName.matches(source)) {
                return AgentModelClient.ToolResult(error("INVALID_ARGUMENT", "remote name may only contain letters, digits, '.', '_', or '-'"))
            }
            val quotedSource = shellQuote(source)
            return if (tokenJson.isNotBlank()) {
                val command = "command -v rclone >/dev/null 2>&1 || { echo 'RCLONE_NOT_INSTALLED'; exit 127; }; " +
                    "rclone config create $quotedSource drive scope=drive token=${shellQuote(tokenJson)} --non-interactive"
                val terminalArgs = JSONObject()
                    .put("action", "exec")
                    .put("environment", "linux")
                    .put("command", command)
                    .put("timeout_ms", 60_000)
                runTerminal("terminal", terminalArgs)
            } else {
                val command = "command -v rclone >/dev/null 2>&1 || { echo 'RCLONE_NOT_INSTALLED'; exit 127; }; " +
                    "BROWSER=/bin/true rclone config create $quotedSource drive scope=drive"
                val jobArgs = JSONObject()
                    .put("action", "start")
                    .put("environment", "linux")
                    .put("command", command)
                runTerminal("terminal_job", jobArgs)
            }
        }

        val quotedSource = if (source.isBlank()) "" else shellQuote(source)
        val quotedDestination = if (destination.isBlank()) "" else " ${shellQuote(destination)}"
        val recursive = action == "list" && args.optBoolean("recursive")
        val listArg = if (action == "list") if (recursive) "--recursive" else "--max-depth 1" else ""
        val wrapperCall = buildString {
            append("/usr/local/bin/gdrive-rclone ")
            append(action)
            if (listArg.isNotBlank()) append(' ').append(listArg)
            if (quotedSource.isNotBlank()) append(' ').append(quotedSource)
            append(quotedDestination)
            if (action == "check") append(" --size-only")
        }
        val command = "if [ -x /usr/local/bin/gdrive-rclone ]; then $wrapperCall; " +
            "else echo 'RCLONE_NOT_INSTALLED: install Google Drive / rclone in Linux Environment settings' >&2; exit 127; fi"
        val terminalArgs = JSONObject()
            .put("action", "exec")
            .put("environment", "linux")
            .put("command", command)
            .put("timeout_ms", 180_000)
        return runTerminal("terminal", terminalArgs)
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun error(code: String, message: String): String = JSONObject()
        .put("ok", false).put("tool", NAME).put("code", code).put("message", message).toString()
}
