package io.gatta.core.agent.tool

import io.gatta.core.agent.memory.AgentMemoryLayers
import io.gatta.core.agent.memory.MemoryBudgetPolicy
import io.gatta.core.agent.memory.MemoryLayer
import io.gatta.core.agent.memory.MemoryRecallRequest
import io.gatta.core.agent.memory.MemoryRecallResult
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.data.repository.AgentMemoryException
import io.gatta.core.data.repository.AgentMemoryMutation
import io.gatta.core.data.repository.AgentMemoryRepository
import io.gatta.core.data.repository.AgentMemoryWriteResult
import org.json.JSONArray
import org.json.JSONObject

internal object MemoryToolProvider : AgentToolProvider {
    override val slot = ToolCatalogSlot.MEMORY
    override val toolNames = setOf("memory_get", "memory_write")
    override val requirements = appToolRequirements(*toolNames.toTypedArray())
    override fun declare(tools: JSONArray, options: ToolProviderOptions) {
        if (options.memoryTools) AgentMemoryToolCatalog.appendTo(tools, writable = options.memoryWritable)
    }
    override fun bind(environment: ToolProviderEnvironment): BoundToolProvider =
        MemoryToolExecution(environment.memoryToolsEnabled, environment.memoryWritable)
}

internal class MemoryToolExecution(
    private val memoryToolsEnabled: () -> Boolean,
    private val memoryWritable: Boolean,
) : BoundToolProvider {
    override fun execute(name: String, args: JSONObject): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(when (name) {
            "memory_get" -> memoryGet(args)
            "memory_write" -> memoryWrite(args)
            else -> error("Unknown memory tool: $name")
        })

    override fun preflight(toolName: String): AgentModelClient.ToolResult? {
        if (toolName == "memory_write" && !memoryWritable) {
            return AgentModelClient.ToolResult(
                content = providerError("REAL_MEMORY_READ_ONLY", "角色会话的现实记忆只读；剧情请使用角色记忆工具"),
                sensitive = true,
            )
        }
        if (memoryToolsEnabled()) return null
        return AgentModelClient.ToolResult(
            content = providerError("MEMORY_DISABLED", "记忆已在设置中关闭"),
            sensitive = true,
        )
    }

    private fun memoryGet(args: JSONObject): String {
        return try {
            val query = args.optString("query").takeIf(String::isNotBlank)
            val rawLayer = args.optString("layer").takeIf(String::isNotBlank)
            val layer = rawLayer?.let(AgentMemoryLayers::parseLayer)
            if (rawLayer != null && layer == null) {
                return providerError(
                    "MEMORY_LAYER_INVALID",
                    "无法识别的记忆层「$rawLayer」；可用 core / episodic / reference / other 或中文分类名",
                )
            }
            val since = args.optString("since").takeIf(String::isNotBlank)
            val until = args.optString("until").takeIf(String::isNotBlank)
            val topK = args.optInt("top_k", DEFAULT_TOP_K)
            val maxChars = args.optInt("max_chars", 12_000)
            val filtersRequested = layer != null || since != null || until != null ||
                args.has("top_k") || args.optString("mode") == "recall"
            if (query == null && !filtersRequested) {
                return pageRead(args, maxChars)
            }
            if (query == null) {
                return providerError(
                    "MEMORY_QUERY_REQUIRED",
                    "按层或按日期筛选时还需要给出 query；只翻页请不传 query 与过滤参数",
                )
            }
            recall(query, layer, since, until, topK, maxChars)
        } catch (failure: AgentMemoryException) {
            providerError(failure.code, failure.message ?: "记忆读取失败")
        }
    }

    private fun pageRead(args: JSONObject, maxChars: Int): String {
        val result = AgentMemoryRepository.read(
            query = null,
            startLine = args.optInt("start_line", 1),
            maxChars = maxChars,
        )
        return JSONObject()
            .put("ok", true)
            .put("mode", "page")
            .put("revision", result.snapshot.revision)
            .put("bytes", result.snapshot.byteSize)
            .put("line_count", result.snapshot.lineCount)
            .put("start_line", result.startLine ?: JSONObject.NULL)
            .put("end_line", result.endLine ?: JSONObject.NULL)
            .put("matched_lines", result.matchedLines)
            .put("has_more", result.hasMore)
            .put("layers", layerStats(result.snapshot.content))
            .put("content", result.content)
            .toString()
    }

    private fun recall(
        query: String,
        layer: MemoryLayer?,
        since: String?,
        until: String?,
        topK: Int,
        maxChars: Int,
    ): String {
        val request = MemoryRecallRequest(
            query = query,
            layer = layer,
            since = dateOrNull("since", since),
            until = dateOrNull("until", until),
            topK = topK,
            maxChars = maxChars,
        )
        val result = AgentMemoryRepository.recall(request)
        val snapshot = AgentMemoryRepository.snapshot()
        return JSONObject()
            .put("ok", true)
            .put("mode", "recall")
            .put("revision", snapshot.revision)
            .put("bytes", snapshot.byteSize)
            .put("line_count", snapshot.lineCount)
            .put("query", query)
            .put("filters", JSONArray(result.filters))
            .put("considered_entries", result.consideredEntries)
            .put("matched_entries", result.matchedEntries)
            .put("truncated", result.truncated)
            .put("layers", layerStats(snapshot.content))
            .put("hits", hitsJson(result))
            .toString()
    }

    private fun hitsJson(result: MemoryRecallResult): JSONArray {
        val array = JSONArray()
        result.hits.forEach { hit ->
            array.put(
                JSONObject()
                    .put("heading", hit.heading)
                    .put("section", hit.parentHeading)
                    .put("layer", hit.layer.name.lowercase())
                    .put("start_line", hit.startLine)
                    .put("end_line", hit.endLine)
                    .put("score", hit.score)
                    .put("matched_terms", JSONArray(hit.matchedTerms))
                    .put("excerpt", hit.excerpt),
            )
        }
        return array
    }

    /**
     * 写入落在哪一层。
     *
     * 无 `section` 的 append 是「追加到文件末尾」，但末尾若已处于某个 `# ` 分类内，
     * 新块在结构上就归那个分类 —— 落在可淘汰层（情境记忆 / 检索档案）时会被容量策略回收。
     * 这层歧义不写出来，用户会以为「加到末尾」等于「安全保存」。所以回执里显式给出落层，
     * 可淘汰时再带一条 warning。
     */
    private fun landingInfo(content: String, requestedSection: String?): JSONObject {
        if (requestedSection != null) {
            return JSONObject()
                .put("section", requestedSection)
                .put("explicit", true)
        }
        val layout = AgentMemoryLayers.parse(content)
        val last = layout.entries.lastOrNull()
            ?: return JSONObject().put("section", JSONObject.NULL).put("explicit", false)
        val info = JSONObject()
            .put("section", last.parentHeading)
            .put("layer", last.layer.name.lowercase())
            .put("start_line", last.startLine)
            .put("explicit", false)
        if (last.layer.prunable) {
            info.put(
                "warning",
                "append 未指定 section，新内容落在可淘汰层「${last.layer.title}」；" +
                    "容量策略超限时会从这一层最旧的开始回收，长期内容请改用 section=核心记忆",
            )
        }
        return info
    }

    private fun layerStats(content: String): JSONObject {
        val layout = AgentMemoryLayers.parse(content)
        val objectValue = JSONObject()
        layout.stats.forEach { stat ->
            objectValue.put(
                stat.layer.name.lowercase(),
                JSONObject()
                    .put("entries", stat.entries)
                    .put("chars", stat.chars),
            )
        }
        return objectValue
            .put("total_chars", layout.totalChars)
            .put("prune_hint", PRUNE_HINT)
    }

    private fun dateOrNull(name: String, value: String?): String? {
        if (value == null) return null
        if (!AgentMemoryLayers.isValidDate(value)) {
            throw AgentMemoryException(
                code = "MEMORY_DATE_INVALID",
                message = "$name 必须是合法的 yyyy-MM-dd（月份 01-12、日期 01-31），收到「$value」",
            )
        }
        return value
    }

    private fun memoryWrite(args: JSONObject): String {
        if (args.optString("mode") != "prune") return writeMutation(args)
        return try {
            prune(args.optString("revision").trim(), args.optBoolean("dry_run", true))
        } catch (failure: AgentMemoryException) {
            providerError(failure.code, failure.message ?: "记忆淘汰失败")
        }
    }

    private fun writeMutation(args: JSONObject): String = try {
        val revision = args.getString("revision")
        val mode = args.getString("mode")
        val section = args.optString("section").takeIf(String::isNotBlank)
        if (section != null && mode != "append") {
            throw AgentMemoryException(
                code = "MEMORY_SECTION_MODE_INVALID",
                message = "section 只用于 mode=append；改行区间请用 replace_range",
            )
        }
        val mutation = when (mode) {
            "replace_range" -> AgentMemoryMutation.ReplaceRange(
                revision = revision,
                startLine = args.getInt("start_line"),
                endLine = args.getInt("end_line"),
                content = args.requiredText("content"),
            )
            "append" -> if (section == null) {
                AgentMemoryMutation.Append(
                    revision = revision,
                    content = args.requiredText("content"),
                )
            } else {
                AgentMemoryMutation.AppendSection(
                    revision = revision,
                    section = section,
                    content = args.requiredText("content"),
                )
            }
            "clear" -> AgentMemoryMutation.Clear(revision)
            else -> error("不支持的记忆写入模式")
        }
        when (val result = AgentMemoryRepository.mutate(mutation)) {
            is AgentMemoryWriteResult.Success -> JSONObject()
                .put("ok", true)
                .put("revision", result.snapshot.revision)
                .put("bytes", result.snapshot.byteSize)
                .put("line_count", result.snapshot.lineCount)
                .put("landing", landingInfo(result.snapshot.content, section))
                .put("layers", layerStats(result.snapshot.content))
                .toString()
            is AgentMemoryWriteResult.Conflict -> JSONObject()
                .put("ok", false)
                .put("code", "MEMORY_CONFLICT")
                .put("message", "记忆已发生变化，请先调用 memory_get 获取最新内容")
                .put("revision", result.snapshot.revision)
                .put("bytes", result.snapshot.byteSize)
                .put("line_count", result.snapshot.lineCount)
                .toString()
        }
    } catch (failure: AgentMemoryException) {
        providerError(failure.code, failure.message ?: "记忆写入失败")
    }

    private fun prune(revision: String, dryRun: Boolean): String {
        if (revision.isBlank()) {
            throw AgentMemoryException(
                code = "MEMORY_REVISION_REQUIRED",
                message = "mode=prune 需要 revision；先调用 memory_get 取一次当前 revision",
            )
        }
        val snapshot = AgentMemoryRepository.snapshot()
        if (snapshot.revision != revision) {
            throw AgentMemoryException(
                code = "MEMORY_CONFLICT",
                message = "记忆已发生变化，请先调用 memory_get 获取最新内容",
            )
        }
        val result = AgentMemoryRepository.prune(MemoryBudgetPolicy(), dryRun)
        val steps = JSONArray()
        result.plan.steps.forEach { step ->
            steps.put(
                JSONObject()
                    .put("layer", step.layer.name.lowercase())
                    .put("heading", step.heading)
                    .put("date", step.date ?: JSONObject.NULL)
                    .put("start_line", step.startLine)
                    .put("end_line", step.endLine)
                    .put("chars", step.charCount)
                    .put("reason", step.reason),
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("mode", "prune")
            .put("dry_run", dryRun)
            .put("applied", result.applied)
            .put("chars_before", result.plan.charsBefore)
            .put("chars_after", result.plan.charsAfter)
            .put("bytes_after", result.plan.bytesAfter)
            .put("over_budget_after", result.plan.overBudgetAfter)
            .put("evicted", steps)
            .put("notes", JSONArray(result.plan.notes))
            .put("revision", result.snapshot.revision)
            .put("line_count", result.snapshot.lineCount)
            .toString()
    }

    companion object {
        private const val DEFAULT_TOP_K = 5
        private const val PRUNE_HINT = "超出软上限时由容量策略回收情境记忆与检索档案，核心记忆不参与"
    }
}
