package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentToolSchema
import io.gatta.core.data.repository.AgentMemoryStore
import org.json.JSONArray

/** 声明持久记忆的有界读取与原子局部更新工具。 */
internal object AgentMemoryToolCatalog {
    fun appendTo(tools: JSONArray, writable: Boolean = true) {
        tools.put(
            AgentToolSchema.tool(
                name = "memory_get",
                description = "Read persistent cross-conversation memory from MEMORY.md. Core memory and the heading index are already provided at run start, so call this only to inspect details, answer what is remembered, or refresh after a conflict. Use query for just-in-time retrieval instead of reading the whole file.",
                properties = AgentToolSchema.props(
                    "query" to AgentToolSchema.str("Optional case-insensitive text to search for in the full memory file.", maxLength = 500),
                    "layer" to AgentToolSchema.enumStr("Restrict recall to one memory layer: core / episodic / reference / other.", "core", "episodic", "reference", "other"),
                    "since" to AgentToolSchema.str("Inclusive start date yyyy-MM-dd; only entries whose heading carries a date can match.", maxLength = 10),
                    "until" to AgentToolSchema.str("Inclusive end date yyyy-MM-dd.", maxLength = 10),
                    "top_k" to AgentToolSchema.int("How many best-matching entries to return; default 5.", min = 1, max = 20),
                    "start_line" to AgentToolSchema.int("1-based first line for paged reading when query is omitted; default 1.", min = 1),
                    "max_chars" to AgentToolSchema.int("Maximum returned characters; default 12000, maximum 32000.", min = AgentMemoryStore.MIN_READ_CHARS, max = AgentMemoryStore.MAX_READ_CHARS),
                ),
            ),
        )
        if (!writable) return
        tools.put(
            AgentToolSchema.tool(
                name = "memory_write",
                description = "Atomically update persistent MEMORY.md. Store only durable cross-conversation facts, preferences, relationships, and ongoing project context; never store secrets, credentials, verification codes, or transient requests. Keep '# 核心记忆' concise, correct stale facts, and prefer replacing an existing section over blindly appending duplicates. Use the revision from the most recent memory_write or memory_get result, or the session memory snapshot if neither has run.",
                properties = AgentToolSchema.props(
                    "mode" to AgentToolSchema.enumStr(
                        "replace_range edits inclusive 1-based lines; append adds to the end of the file (or into `section`); clear removes all memory; prune applies the capacity policy and evicts the oldest 情境记忆 / 检索档案 entries, never 核心记忆. Prune is dry-run unless dry_run=false.",
                        "replace_range", "append", "clear", "prune",
                    ),
                    "revision" to AgentToolSchema.str(
                        "Exact SHA-256 revision from the most recent memory_write or memory_get result, or the session memory snapshot.",
                        maxLength = 64,
                        minLength = 64,
                    ),
                    "start_line" to AgentToolSchema.int("Required for replace_range; inclusive 1-based first line.", min = 1),
                    "end_line" to AgentToolSchema.int("Required for replace_range; inclusive 1-based last line.", min = 1),
                    "section" to AgentToolSchema.str("Only with mode=append: top-level section to append into, e.g. 情境记忆 / 检索档案. The section is created when missing. Omit to append at the end of the file.", maxLength = 40),
                    "dry_run" to AgentToolSchema.bool("Only with mode=prune: true (default) returns the eviction plan without touching the file; set false to actually evict."),
                    "content" to AgentToolSchema.str("Replacement or appended Markdown, at most 3500 characters. Empty content deletes a replace_range.", maxLength = AgentMemoryStore.MAX_WRITE_CONTENT_CHARS),
                ),
                "mode",
                "revision",
            ),
        )
    }
}
