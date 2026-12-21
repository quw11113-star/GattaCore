package io.gatta.core.agent.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import io.gatta.core.agent.tool.AgentPersonalSearchToolCatalog

/** Run-local pages. Never consult host files or previous conversations using a cursor. */
internal class AgentToolResultPages {
    private val results = linkedMapOf<String, String>()
    private var storedChars = 0L
    var ownsName: Boolean = false
        private set

    fun withSchema(tools: JSONArray): JSONArray {
        ownsName = (0 until tools.length()).none {
            tools.optJSONObject(it)?.optJSONObject("function")?.optString("name") == NAME
        }
        if (!ownsName) {
            results.clear()
            storedChars = 0
            return tools
        }
        return JSONArray().also { copy ->
            for (index in 0 until tools.length()) copy.put(tools.get(index))
            copy.put(AgentPersonalSearchToolCatalog.function(
                NAME, "读取当前任务中已分层工具回执的后续原文。使用回执提供的 result_id 和 next_offset_chars；不会重新执行原工具。",
                JSONObject()
                    .put("result_id", JSONObject().put("type", "string"))
                    .put("offset_chars", JSONObject().put("type", "integer").put("minimum", 0)),
                "result_id", "offset_chars",
            ))
        }
    }

    fun preview(tool: String, content: String, window: Int, cap: Int = DEFAULT_CAP, arguments: JSONObject? = null): String? {
        // 不分页敏感回执（调用方检查），也不把命令输出、错误、GUI 或任意第三方结果放进页缓存。
        // 精细判断 pc_act / pc_file 的子动作，其余走集合判断。
        if (!ownsName || !isPageableToolCall(tool, arguments) || content.length <= PAGE_CHARS ||
            AgentContextBudget.estimateText(content) <= threshold(window, cap)
        ) return null
        val receipt = runCatching { JSONObject(content) }.getOrNull() ?: return null
        if (receipt.opt("ok") != true || content.length > MAX_STORED_CHARS) return null
        val iterator = results.entries.iterator()
        while (iterator.hasNext() && (results.size >= MAX_RESULTS || storedChars + content.length > MAX_STORED_CHARS)) {
            val evicted = iterator.next()
            storedChars -= evicted.value.length
            iterator.remove()
        }
        val id = UUID.randomUUID().toString()
        results[id] = content
        storedChars += content.length
        val end = pageEnd(content, 0)
        return JSONObject().put("ok", true).put("tool", tool)
            .put("result_paged", true).put("result_id", id)
            .put("keys", JSONArray(receipt.keys().asSequence().take(24).toList()))
            .put("total_chars", content.length).put("returned_chars", end)
            .put("preview", content.substring(0, end))
            .put("next_offset_chars", end).put("read_next_with", NAME).toString()
    }

    fun read(arguments: String): AgentModelClient.ToolResult {
        fun fail(code: String, message: String) = AgentModelClient.ToolResult(
            JSONObject().put("ok", false).put("code", code).put("message", message).toString(),
        )
        val args = if (arguments.length <= 512) runCatching { JSONObject(arguments) }.getOrNull() else null
        val id = args?.opt("result_id") as? String
        val offset = when (val rawOffset = args?.opt("offset_chars")) {
            is Int -> rawOffset
            is Long -> rawOffset.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
            is Double -> rawOffset.takeIf { it.isFinite() && it % 1.0 == 0.0 && it >= 0.0 && it <= Int.MAX_VALUE.toDouble() }?.toInt()
            else -> null
        }
        if (id.isNullOrBlank() || offset == null || offset < 0) return fail("INVALID_ARGUMENT", "请传入有效的 result_id 和 offset_chars。")
        val raw = results[id] ?: return fail("TOOL_RESULT_EXPIRED", "回执不在当前任务的页缓存中，不能读取旧游标。")
        if (offset >= raw.length || Character.isLowSurrogate(raw[offset])) return fail("INVALID_ARGUMENT", "请原样使用上一页的 next_offset_chars。")
        val end = pageEnd(raw, offset)
        return AgentModelClient.ToolResult(JSONObject().put("ok", true).put("result_id", id)
            .put("offset_chars", offset).put("total_chars", raw.length).put("returned_chars", end - offset)
            .put("text", raw.substring(offset, end)).put("has_more", end < raw.length)
            .put("next_offset_chars", if (end < raw.length) end else JSONObject.NULL).toString())
    }

    private fun pageEnd(raw: String, offset: Int): Int {
        val limit = minOf(raw.length, offset + PAGE_CHARS)
        return if (limit < raw.length && Character.isLowSurrogate(raw[limit])) limit - 1 else limit
    }

    companion object {
        const val NAME = "read_tool_result_page"
        const val DEFAULT_CAP = 6_000
        const val MIN_CAP = 2_048
        const val MAX_CAP = 50_000
        fun normalizeCap(value: Int): Int = if (value == 0 || value in MIN_CAP..MAX_CAP) value else DEFAULT_CAP
        fun threshold(window: Int, cap: Int): Int = normalizeCap(cap).let {
            if (it == 0) Int.MAX_VALUE else minOf((window / 20).coerceAtLeast(1_024), it)
        }
        private const val PAGE_CHARS = 4_096
        private const val MAX_RESULTS = 24
        private const val MAX_STORED_CHARS = 1_048_576L
        private val pageableTools = setOf(
            "web_search", "fetch_url", "list_directory", "glob_files", "grep_files",
            "read_file", "onion_fetch", "subagent_task_result", "exec",
            // 电脑端与终端大回执（目录/日志/命令输出/文件读取）同样分层，避免一次塞爆上下文。
            "pc_act", "pc_file", "pc_glob", "pc_grep", "pc_read", "pc_exec", "terminal",
        )
        private val PAGEABLE_PC_ACT_ACTIONS = setOf("read_text", "read_many", "grep", "outline", "verify", "ls", "glob", "exec", "bg_wait", "log", "pty_read", "pty_list")
        private val PAGEABLE_TERMINAL_ACTIONS = setOf("", "exec", "read")
        private val PAGEABLE_GIT_ACTIONS = setOf("status", "diff", "log", "checkpoint_diff")

        /** 精细判断：pc_act / terminal 仅特定 action、pc_file 仅 read 需要分页；其余工具按集合判断。 */
        fun isPageableToolCall(toolName: String, arguments: JSONObject?): Boolean {
            if (toolName == "pc_act") {
                val action = arguments?.optString("action", "")?.trim()?.lowercase().orEmpty()
                if (action == "git") {
                    val inner = arguments?.optJSONObject("args") ?: arguments
                    val gitAction = inner?.optString("git_action")?.ifBlank { inner.optString("sub_action") }
                        ?.trim()?.lowercase().orEmpty().ifEmpty { "status" }
                    return gitAction in PAGEABLE_GIT_ACTIONS
                }
                return action in PAGEABLE_PC_ACT_ACTIONS
            }
            if (toolName == "pc_file") {
                val op = arguments?.optString("op", "")?.trim()?.lowercase().orEmpty()
                return op == "read"
            }
            if (toolName == "terminal") {
                val action = arguments?.optString("action", "")?.trim()?.lowercase().orEmpty()
                return action in PAGEABLE_TERMINAL_ACTIONS
            }
            return toolName in pageableTools
        }
    }
}
