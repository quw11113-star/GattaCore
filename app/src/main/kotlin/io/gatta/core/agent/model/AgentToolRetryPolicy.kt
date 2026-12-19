package io.gatta.core.agent.model

import org.json.JSONObject

/** 只有明确登记的只读工具才可以自动重试；不能从超时反推动作未发生。 */
internal object AgentToolRetryPolicy {
    enum class Kind { ARGUMENT, CAPABILITY, TRANSIENT, UNKNOWN_OUTCOME, POSSIBLE_SIDE_EFFECT, OTHER }

    const val MAX_RETRIES = 3
    fun delayMs(retriesSoFar: Int): Long = 2_000L shl retriesSoFar

    private val retryableReads = setOf("web_search", "fetch_url")
    // 这里仅决定失败提示，不授予重试权限。未知工具保持中性，也不自动重跑。
    private val effectfulTools = setOf(
        "terminal", "terminal_job", "terminal_daemon", "pc_act", "pc_file", "pc_edit", "pc_patch", "pc_exec", "write_file", "edit_file",
        "memory_write", "set_setting", "set_device_state", "app_state_control", "set_volume", "set_brightness",
        "set_sound_mode", "set_do_not_disturb", "set_screen_timeout", "set_flashlight", "media_control",
        "set_alarm", "set_timer", "create_calendar_event", "create_calendar_events", "update_calendar_event",
        "delete_calendar_event", "persist_write_partition", "persist_set_selinux", "set_clipboard",
        "launch_app", "open_uri", "open_system_panel", "tap", "tap_area", "tap_element", "long_press",
        "long_press_element", "swipe", "scroll", "scroll_element", "type_text", "input_text", "replace_text",
        "clear_text", "paste_text", "press_key", "ef_publish", "ef_msg_send", "ef_delete_item",
    )
    fun hasKnownEffects(name: String): Boolean = name in effectfulTools

    /** Only recognized stateless reads escape the uncertain-action replay guard. */
    fun hasKnownEffects(name: String, argumentsJson: String): Boolean {
        if (!hasKnownEffects(name)) return false
        if (name !in setOf("terminal", "terminal_job", "terminal_daemon")) return true
        val args = parse(argumentsJson) ?: return true
        val action = (if (args.has("action")) args.opt("action") as? String else "exec") ?: return true
        return when (name) {
            "terminal" -> action.lowercase() != "exec" || args.has("session_id") ||
                !isSimpleShellRead(args.opt("command") as? String ?: return true)
            "terminal_job" -> action.lowercase() !in setOf("list", "read", "wait")
            else -> action.lowercase() !in setOf("list", "logs")
        }
    }

    private val simpleShellRead = Regex("(?:ls|stat|cat|head|tail|wc|df|du|readlink|realpath|sha256sum)(?:[ \\t]+[A-Za-z0-9_./:+,-]+)*")
    private val simpleShellStatus = Regex("(?:pwd|ps|id|uname|uptime|whoami|true|false)")
    private val simpleDelay = Regex("sleep[ \\t]+[0-9]{1,5}(?:\\.[0-9]{1,3})?")
    private fun isSimpleShellRead(command: String): Boolean {
        if (command.length > 4096) return false
        val text = command.trim(' ', '\t')
        if (simpleShellStatus.matches(text) || simpleDelay.matches(text)) return true
        if (!simpleShellRead.matches(text)) return false
        // Fail closed on flags and shell constructs; do not guess semantics of arbitrary programs.
        return text.split(' ', '\t').none { it.startsWith('-') }
    }

    private val DETERMINISTIC_FILE_EDIT_ERRORS = setOf(
        "FILE_NOT_FOUND", "OLD_TEXT_NOT_FOUND", "AMBIGUOUS_MATCH",
        "REVISION_MISMATCH", "PATH_NOT_ALLOWED", "IS_DIRECTORY", "FILE_TOO_LARGE",
    )
    private val pcReadActions = setOf("ls", "glob", "which", "read_text", "read_many", "grep", "outline", "pty_list", "pty_read")

    private fun isReadOnlyGitAction(argumentsJson: String?): Boolean {
        if (argumentsJson.isNullOrBlank()) return false
        val root = parse(argumentsJson) ?: return false
        val inner = root.optJSONObject("args") ?: root
        val gitAction = inner.optString("git_action").ifBlank { inner.optString("sub_action") }
            .trim().lowercase().ifEmpty { "status" }
        return gitAction in setOf("status", "diff", "log", "checkpoint_diff")
    }
    private val outcomeUnknown = setOf(
        "ACTION_OUTCOME_UNKNOWN", "DIRECTION_MISMATCH", "TEXT_MISMATCH", "STATE_CHANGE_UNCONFIRMED",
        "PC_TIMEOUT", "ROOT_COMMAND_TIMEOUT", "TIMEOUT",
    )

    fun parse(content: String): JSONObject? = if (content.length <= 65_536) {
        runCatching { JSONObject(content) }.getOrNull()
    } else null

    /** pc_act 的传输成功与子命令成功是两件事；只解开这一种已知信封。 */
    private fun actionReceipt(tool: String, outer: JSONObject): JSONObject {
        if (tool != "pc_act" || outer.opt("ok") != true) return outer
        // 兼容三种形状：旧 result 信封 / 新 data 信封 / 字段已平铺到顶层（没有 result/data，当前就是回执）。
        val nested = outer.opt("result") ?: outer.opt("data") ?: return outer
        return when (nested) {
            is JSONObject -> nested
            is String -> parse(nested) ?: outer
            else -> outer
        }
    }

    fun isFailure(tool: String, outer: JSONObject): Boolean = classify(tool, outer) != null

    fun classify(tool: String, outer: JSONObject, argumentsJson: String? = null): Kind? {
        val receipt = actionReceipt(tool, outer)
        val readOnlyTerminal = tool in setOf("terminal", "terminal_job", "terminal_daemon") &&
            argumentsJson != null && !hasKnownEffects(tool, argumentsJson)
        val code = (receipt.opt("code") as? String).orEmpty().ifBlank {
            if (tool in setOf("pc_act", "pc_file", "pc_ping", "pc_glob", "pc_grep", "pc_read", "pc_edit", "pc_patch", "pc_exec")) (receipt.opt("error") as? String).orEmpty() else ""
        }
        val shellTimedOut = tool == "terminal" && receipt.opt("timed_out") == true
        val acceptedUnverified = receipt.opt("command_accepted") == true &&
            (receipt.opt("ok") == false || receipt.opt("verified") == false)
        if (receipt.opt("ok") != false && code !in outcomeUnknown && !acceptedUnverified && !shellTimedOut) return null
        if (readOnlyTerminal && (code in outcomeUnknown || acceptedUnverified || shellTimedOut)) return Kind.OTHER
        return when {
            code in outcomeUnknown || acceptedUnverified || shellTimedOut -> Kind.UNKNOWN_OUTCOME
            code in setOf("INVALID_ARGUMENT", "INVALID_ARGUMENTS", "PC_INVALID_ARGUMENTS", "TRUNCATED_TOOL_CALL", "UNEXPECTED_TOOL_CALL") -> Kind.ARGUMENT
            tool in setOf("edit_file", "write_file") && code in DETERMINISTIC_FILE_EDIT_ERRORS -> Kind.ARGUMENT
            // 127 常见于命令不存在，但复合命令的前半段仍可能执行过。
            tool == "terminal" && receipt.optInt("exit_code") == 127 -> Kind.OTHER
            code in setOf("TOOL_NOT_AVAILABLE", "ROOT_REQUIRED", "PRIVILEGE_INSUFFICIENT", "ACCESSIBILITY_UNAVAILABLE",
                "ACCESSIBILITY_PROTECTION_UNAVAILABLE", "ACCESSIBILITY_REPAIR_TIMEOUT", "USER_SCOPE_UNSUPPORTED",
                "OBSERVATION_REQUIRED", "HOOK_BLOCKED", "ACTION_REPLAY_BLOCKED") -> Kind.CAPABILITY
            tool in retryableReads && (code in setOf("WEB_NETWORK_ERROR", "WEB_TIMEOUT", "WEB_RATE_LIMITED", "SEARCH_RATE_LIMITED") ||
                code == "WEB_HTTP_ERROR" && receipt.optInt("http_status") in setOf(408, 429, 500, 502, 503, 504)) -> Kind.TRANSIENT
            tool == "pc_act" && (
                outer.optString("tool") in pcReadActions ||
                    (outer.optString("tool") == "git" && isReadOnlyGitAction(argumentsJson))
                ) -> Kind.OTHER
            tool in setOf("pc_glob", "pc_grep", "pc_read") -> Kind.OTHER
            tool == "pc_file" && outer.optString("tool") == "read" -> Kind.OTHER
            tool in effectfulTools && !readOnlyTerminal -> Kind.POSSIBLE_SIDE_EFFECT
            else -> Kind.OTHER
        }
    }

    fun guidance(kind: Kind, gui: Boolean, retries: Int = 0): String = when (kind) {
        Kind.ARGUMENT -> "不要原样重试；先修正参数。"
        Kind.CAPABILITY -> "不要原样重试；先处理回执中说明的前置条件。"
        Kind.TRANSIENT -> if (retries > 0) "本次已自动重试 $retries 次，仍未成功；不要立即重开同样的重试循环。"
            else "本次未自动重试；请根据原始报错判断是否等待或换用其他来源。"
        Kind.UNKNOWN_OUTCOME -> if (gui) "先成功调用 observe_screen 核对动作是否生效，不要直接重放。"
            else "先用只读方法核对实际状态，不要直接重放。"
        Kind.POSSIBLE_SIDE_EFFECT -> "不能确认没有发生副作用；请先核对状态，不要直接重放。"
        Kind.OTHER -> "未自动重试；请查看原始报错。若动作可能已执行，先核对状态再决定是否重试。"
    }
}
