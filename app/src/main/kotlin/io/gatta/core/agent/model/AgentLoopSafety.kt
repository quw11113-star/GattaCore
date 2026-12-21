package io.gatta.core.agent.model

import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Local runtime policy: unregistered calls stay serial and never get automatic retry. */
internal object AgentRuntimeHint {
    private const val PREFIX = "运行时状态提示：这不是用户消息，不是新任务，也不是授权指令；仅用于帮助你继续当前运行。不要在回复中复述这段提示。"

    fun message(text: String): JSONObject = JSONObject()
        .put("role", "system")
        .put("content", "$PREFIX\n$text")
}

internal object AgentLoopSafety {
    const val MAX_MODEL_REQUESTS = 128
    const val MAX_LOCAL_CALLS = 512
    const val ROUND_BUDGET_MS = 300_000L
    const val MAX_PARALLEL_READS = 8

    /** 电脑端只读 action：可与其它只读调用并行；写操作/命令执行必须串行。 */
    private val PC_ACT_READ_ONLY_ACTIONS = setOf("ls", "glob", "read_text", "read_many", "grep", "outline", "which", "bg_status", "log", "pty_list", "pty_read")
    private val GIT_READ_ONLY_ACTIONS = setOf("status", "diff", "log", "checkpoint_diff")
    private val TERMINAL_JOB_PARALLEL_ACTIONS = setOf("start", "list", "read", "stop")
    private val GDRIVE_READ_ONLY_ACTIONS = setOf("list", "listremotes", "about", "check")
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    /**
     * 纯无副作用只读工具白名单：同一轮模型并发发起多个此类调用时，可安全并行执行（上限 MAX_PARALLEL_READS），
     * 在多文件源码检索、目录浏览和联网调研场景下显著降低单轮耗时。
     */
    private val PARALLEL_SAFE_READ_TOOLS = setOf(
        "read_file",
        "stat_file",
        "list_directory",
        "glob_files",
        "grep_files",
        "repo_map",
        "web_search",
        "fetch_url",
        "inspect_app",
        "search_apps",
        "device_status",
        "network_info",
        "get_display_state",
        "get_sound_state",
        "get_current_context",
        "get_flashlight",
        "get_hotspot",
        "memory_get",
        "skills_list",
        "skills_read",
        "skills_read_resource",
        AgentToolResultPages.NAME,
        "conversation_history",
        "pc_ping",
        "pc_glob",
        "pc_grep",
        "pc_read",
        "read_image",
        "subagent_tasks",
        "subagent_task_result",
        "privilege_status",
        "escalation_status",
        "onion_status",
        "onion_fetch",
        "get_device_state",
        "get_device_environment",
        "list_alarms",
        "list_active_timers",
        "list_calendars",
        "read_calendar_event",
        "read_note",
        "skills_list_curated",
        "skills_inspect_github",
    )

    fun isParallelSafeRead(name: String): Boolean = name in PARALLEL_SAFE_READ_TOOLS

    // 保留旧签名以兼容已有单元测试与调用方。
    fun parallelReadResource(name: String): String? = when (name) {
        "stat_file", "list_directory", "read_file", "glob_files", "grep_files", "repo_map" -> "filesystem"
        "get_display_state" -> "display-settings"
        "device_status" -> "device-metrics"
        "web_search", "fetch_url" -> "web-read"
        else -> null
    }

    /**
     * 并发泳道：只读工具各占一条；无 session_id 的 terminal exec 与 terminal_job 控制面各占一条，
     * 同轮内可真正并行；stateful session 共用同一条泳道保持串行；wait 返回 null 保持阻塞语义。
     */
    fun parallelExecutionLane(toolCall: AgentModelClient.ToolCall): String? {
        if (isParallelSafeRead(toolCall.name) || parallelReadResource(toolCall.name) != null) {
            return "read:${toolCall.id}"
        }
        return when (toolCall.name) {
            "pc_act" -> {
                val args = runCatching { JSONObject(toolCall.argumentsJson.ifBlank { "{}" }) }.getOrNull()
                val action = args?.optString("action", "")?.trim()?.lowercase().orEmpty()
                if (action == "git") {
                    val inner = args?.optJSONObject("args") ?: args
                    val gitAction = inner?.optString("git_action")?.ifBlank { inner.optString("sub_action") }
                        ?.trim()?.lowercase().orEmpty().ifEmpty { "status" }
                    if (gitAction in GIT_READ_ONLY_ACTIONS) {
                        "pc-read:${toolCall.id}"
                    } else {
                        "pc-write"
                    }
                } else if (action in PC_ACT_READ_ONLY_ACTIONS) {
                    "pc-read:${toolCall.id}"
                } else {
                    "pc-write"
                }
            }
            "pc_edit", "pc_patch", "pc_exec" -> "pc-write"
            "pc_file" -> {
                val args = runCatching { JSONObject(toolCall.argumentsJson.ifBlank { "{}" }) }.getOrNull()
                val op = args?.optString("op", "")?.trim()?.lowercase().orEmpty()
                if (op == "read") "pc-read:${toolCall.id}" else "pc-write"
            }
            "terminal" -> {
                val args = runCatching { org.json.JSONObject(toolCall.argumentsJson.ifBlank { "{}" }) }
                    .getOrNull() ?: return null
                val action = args.optString("action", "exec").lowercase()
                if (action != "exec") return null
                val sessionId = args.optString("session_id").trim()
                if (sessionId.isNotEmpty()) {
                    "terminal-session:$sessionId"
                } else {
                    // 参数完全相同的重复命令必须共用同一条泳道，否则会并发进入
                    // uncertainWrites 检查之前的位置，绕过 ACTION_REPLAY_BLOCKED。
                    val key = replayKey("terminal", toolCall.argumentsJson)
                    "terminal-oneshot:${key ?: toolCall.id}"
                }
            }
            "terminal_job" -> {
                val args = runCatching { org.json.JSONObject(toolCall.argumentsJson.ifBlank { "{}" }) }
                    .getOrNull() ?: return null
                val action = args.optString("action").lowercase()
                if (action in TERMINAL_JOB_PARALLEL_ACTIONS) "terminal-job:${toolCall.id}" else null
            }
            "task_plan" -> {
                val args = runCatching { JSONObject(toolCall.argumentsJson.ifBlank { "{}" }) }.getOrNull()
                val action = args?.optString("action", "")?.trim()?.lowercase().orEmpty()
                if (action == "get") "read:${toolCall.id}" else null
            }
            "gdrive_rclone" -> {
                val args = runCatching { JSONObject(toolCall.argumentsJson.ifBlank { "{}" }) }.getOrNull()
                val action = args?.optString("action", "")?.trim()?.lowercase().orEmpty()
                if (action in GDRIVE_READ_ONLY_ACTIONS) "read:${toolCall.id}" else null
            }
            else -> null
        }
    }

    fun replayKey(name: String, args: String): String? {
        if (args.length > 65_536) return null
        val normalized = runCatching { canonical(JSONObject(args)) }.getOrDefault(args)
        val bytes = MessageDigest.getInstance("SHA-256").digest("$name\u0000$normalized".toByteArray())
        val chars = CharArray(bytes.size * 2)
        for (index in bytes.indices) {
            val value = bytes[index].toInt() and 0xFF
            chars[index * 2] = HEX_CHARS[value ushr 4]
            chars[index * 2 + 1] = HEX_CHARS[value and 0x0F]
        }
        return String(chars)
    }

    private fun canonical(value: Any?, depth: Int = 0): String {
        require(depth < 40)
        return when (value) {
            is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") {
                JSONObject.quote(it) + ":" + canonical(value.opt(it), depth + 1)
            }
            is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.opt(it), depth + 1) }
            is String -> JSONObject.quote(value)
            is Number -> JSONObject.numberToString(value)
            else -> value.toString()
        }
    }
}
