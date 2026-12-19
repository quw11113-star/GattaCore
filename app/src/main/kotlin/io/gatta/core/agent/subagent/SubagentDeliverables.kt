package io.gatta.core.agent.subagent

import io.gatta.core.agent.model.AgentModelClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * 子智能体「交付物」：最终报告 + 运行时核实过的产出文件清单。
 *
 * 以前主 Agent 只能拿到子智能体最后一条回复的自由文本：
 * - 模型常常以工具调用收尾、输出空白，或只回一句「已完成」，主 Agent 不知道产物在哪；
 * - 文件路径写成相对路径、漏写 `environment=linux` / `identity=root`，主 Agent 找不到文件；
 * - 任务失败或超时时，已经写好的阶段性文件与部分输出会被一并丢弃。
 *
 * 这里在执行器层面如实记录写文件类工具的成功回执（规范化路径、环境、身份、大小），
 * 与文字报告一起落盘，主 Agent 读到的是结构化的 `files` 数组，不再只靠模型自觉。
 */
internal data class SubagentArtifact(
    val path: String,
    val tool: String,
    val environment: String = "",
    val identity: String = "",
    val sizeBytes: Long? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("path", path)
        .put("tool", tool)
        .apply {
            if (environment.isNotBlank()) put("environment", environment)
            if (identity.isNotBlank()) put("identity", identity)
            sizeBytes?.let { put("size_bytes", it) }
        }

    /** 人类可读的一行，同时是 [SubagentDelivery.split] 的解析格式。 */
    fun toLine(): String = buildString {
        append("- ").append(path)
        append(" | ").append(tool)
        append(" | ").append(environment.ifBlank { "-" })
        append(" | ").append(identity.ifBlank { "-" })
        append(" | ").append(sizeBytes?.toString() ?: "-")
    }

    companion object {
        fun fromJson(json: JSONObject): SubagentArtifact? {
            val path = json.optString("path").trim()
            if (path.isEmpty()) return null
            val tool = json.optString("tool").trim().ifEmpty { "write_file" }
            val size = if (json.has("size_bytes") && !json.isNull("size_bytes")) json.optLong("size_bytes") else null
            return SubagentArtifact(
                path = path,
                tool = tool,
                environment = json.optString("environment").trim(),
                identity = json.optString("identity").trim(),
                sizeBytes = size,
            )
        }

        fun fromLine(line: String): SubagentArtifact? {
            val body = line.trim().removePrefix("-").trim()
            if (body.isEmpty()) return null
            val parts = body.split(" | ")
            val path = parts.getOrNull(0)?.trim().orEmpty()
            if (path.isEmpty()) return null
            fun field(index: Int) = parts.getOrNull(index)?.trim()?.takeUnless { it == "-" }.orEmpty()
            return SubagentArtifact(
                path = path,
                tool = field(1).ifEmpty { "write_file" },
                environment = field(2),
                identity = field(3),
                sizeBytes = field(4).toLongOrNull(),
            )
        }
    }
}

/** 线程安全地收集子智能体真实写过的文件；同一环境下同一路径只保留最后一次。 */
internal class SubagentArtifactRecorder {
    private val lock = Any()
    private val artifacts = linkedMapOf<String, SubagentArtifact>()

    fun record(toolCall: AgentModelClient.ToolCall, result: AgentModelClient.ToolResult) {
        val body = runCatching { JSONObject(result.content) }.getOrNull() ?: return
        if (!body.optBoolean("ok", false)) return
        val args = runCatching { JSONObject(toolCall.argumentsJson) }.getOrNull()
        when (toolCall.name) {
            "write_file", "edit_file" -> {
                val path = body.optString("path").trim().ifEmpty { args?.optString("path")?.trim().orEmpty() }
                if (path.isEmpty()) return
                val environment = body.optString("environment").trim()
                    .ifEmpty { args?.optString("environment")?.trim().orEmpty() }
                val identity = body.optString("identity").trim()
                val size = when {
                    body.has("size_bytes") && !body.isNull("size_bytes") -> body.optLong("size_bytes")
                    body.has("bytes_written") && !body.isNull("bytes_written") -> body.optLong("bytes_written")
                    else -> null
                }
                put(
                    SubagentArtifact(
                        path = path,
                        tool = toolCall.name,
                        environment = environment,
                        identity = identity,
                        sizeBytes = size,
                    ),
                )
            }

            "generate_image" -> {
                val paths = body.optJSONArray("paths")
                if (paths != null && paths.length() > 0) {
                    for (index in 0 until paths.length()) {
                        val path = paths.optString(index).trim()
                        if (path.isNotEmpty()) {
                            put(SubagentArtifact(path = path, tool = "generate_image", environment = "android"))
                        }
                    }
                } else {
                    val uri = body.optString("uri").trim()
                    if (uri.isNotEmpty()) {
                        put(SubagentArtifact(path = uri, tool = "generate_image", environment = "android"))
                    }
                }
            }

            "pc_file" -> {
                val op = args?.optString("op")?.trim()?.lowercase().orEmpty()
                if (op != "write") return
                val path = body.optString("path").trim().ifEmpty { args?.optString("path")?.trim().orEmpty() }
                if (path.isEmpty()) return
                val size = when {
                    body.has("bytes_written") && !body.isNull("bytes_written") -> body.optLong("bytes_written")
                    body.has("size_bytes") && !body.isNull("size_bytes") -> body.optLong("size_bytes")
                    else -> null
                }
                put(SubagentArtifact(path = path, tool = "pc_file", environment = "pc", sizeBytes = size))
            }

            "pc_edit" -> {
                val path = body.optString("path").trim().ifEmpty { args?.optString("path")?.trim().orEmpty() }
                if (path.isEmpty()) return
                put(SubagentArtifact(path = path, tool = "pc_edit", environment = "pc"))
            }

            "pc_patch" -> {
                val updated = body.optJSONArray("updated_files") ?: return
                for (i in 0 until updated.length()) {
                    val item = updated.optJSONObject(i) ?: continue
                    if (item.optString("action").equals("delete", ignoreCase = true)) continue
                    val path = item.optString("path").trim()
                    if (path.isNotEmpty()) {
                        put(SubagentArtifact(path = path, tool = "pc_patch", environment = "pc"))
                    }
                }
            }

            "pc_act" -> {
                val action = args?.optString("action")?.trim()?.lowercase().orEmpty()
                if (action != "write_text" && action != "edit_text") return
                val actArgs = args?.optJSONObject("args")
                val path = body.optString("path").trim().ifEmpty { actArgs?.optString("path")?.trim().orEmpty() }
                if (path.isEmpty()) return
                val size = when {
                    body.has("bytes_written") && !body.isNull("bytes_written") -> body.optLong("bytes_written")
                    body.has("size_bytes") && !body.isNull("size_bytes") -> body.optLong("size_bytes")
                    else -> null
                }
                put(SubagentArtifact(path = path, tool = "pc_act:$action", environment = "pc", sizeBytes = size))
            }
        }
    }

    private fun put(artifact: SubagentArtifact) {
        synchronized(lock) {
            val env = artifact.environment.ifEmpty { "android" }
            val key = "$env::${artifact.path}"
            // 先 write 后 edit 的文件仍然报告为 write_file，避免主 Agent 误以为只是局部修改了旧文件。
            val previous = artifacts.remove(key)
            artifacts[key] = if (previous?.tool == "write_file" && artifact.tool == "edit_file") {
                artifact.copy(tool = "write_file")
            } else {
                artifact
            }
        }
    }

    fun snapshot(): List<SubagentArtifact> = synchronized(lock) { artifacts.values.toList() }

    companion object {
        val FILE_PRODUCING_TOOLS = setOf("write_file", "edit_file", "generate_image", "pc_file", "pc_edit", "pc_patch", "pc_act")
    }
}

/**
 * 子智能体向主智能体发起的结构化请示。
 * 子智能体严禁直接向终端用户弹卡片，有疑问时统一通过 `ask_parent` 上报给主智能体裁决或转问用户。
 */
internal data class SubagentParentQuestion(
    val question: String,
    val context: String = "",
    val options: List<String> = emptyList(),
    val urgency: String = URGENCY_NORMAL,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("question", question)
        .put("urgency", urgency)
        .apply {
            if (context.isNotBlank()) put("context", context)
            if (options.isNotEmpty()) put("options", JSONArray(options))
        }

    fun toBlock(): String = toJson().toString()

    companion object {
        const val URGENCY_NORMAL = "normal"
        const val URGENCY_BLOCKING = "blocking"

        fun fromJson(json: JSONObject): SubagentParentQuestion? {
            val question = json.optString("question").trim()
            if (question.isEmpty()) return null
            val optionsArray = json.optJSONArray("options")
            val options = if (optionsArray == null) {
                emptyList()
            } else {
                (0 until optionsArray.length())
                    .mapNotNull { idx -> optionsArray.optString(idx)?.trim()?.takeIf(String::isNotEmpty) }
            }
            val rawUrgency = json.optString("urgency").trim().lowercase()
            val urgency = if (rawUrgency == URGENCY_BLOCKING) URGENCY_BLOCKING else URGENCY_NORMAL
            return SubagentParentQuestion(
                question = question,
                context = json.optString("context").trim(),
                options = options,
                urgency = urgency,
            )
        }

        fun fromBlock(block: String): SubagentParentQuestion? {
            val trimmed = block.trim()
            if (trimmed.isEmpty()) return null
            val jsonParsed = runCatching { JSONObject(trimmed) }.getOrNull()?.let(::fromJson)
            if (jsonParsed != null) return jsonParsed
            return SubagentParentQuestion(question = trimmed)
        }
    }
}

/** 线程安全地记录子智能体本次执行向主智能体发起的请示。 */
internal class SubagentQuestionRecorder {
    private val lock = Any()
    private var latestQuestion: SubagentParentQuestion? = null

    fun record(question: SubagentParentQuestion) {
        synchronized(lock) {
            latestQuestion = question
        }
    }

    fun latest(): SubagentParentQuestion? = synchronized(lock) { latestQuestion }

    fun hasQuestion(): Boolean = synchronized(lock) { latestQuestion != null }
}

/** 报告、请示与文件清单的落盘格式：存在 subagent_tasks.output 一列里，不需要数据库迁移。 */
internal object SubagentDelivery {
    const val FILES_HEADER = "【子智能体产出文件】"
    const val QUESTION_HEADER = "【子智能体向主智能体请示】"
    private const val FILES_LEGEND = "（路径 | 工具 | 环境 | 身份 | 字节数；由运行时根据工具回执自动记录）"
    private const val MAX_FILES = 64

    data class Parsed(
        val report: String,
        val files: List<SubagentArtifact>,
        val parentQuestion: SubagentParentQuestion? = null,
    )

    fun compose(
        report: String,
        files: List<SubagentArtifact>,
        parentQuestion: SubagentParentQuestion? = null,
    ): String {
        val cleanReport = report.trim()
        if (files.isEmpty() && parentQuestion == null) return cleanReport
        return buildString {
            if (cleanReport.isNotEmpty()) append(cleanReport)
            if (parentQuestion != null) {
                if (isNotEmpty()) append("\n\n")
                append(QUESTION_HEADER).append('\n')
                append(parentQuestion.toBlock())
            }
            if (files.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append(FILES_HEADER).append('\n')
                append(FILES_LEGEND).append('\n')
                files.take(MAX_FILES).forEach { append(it.toLine()).append('\n') }
                if (files.size > MAX_FILES) append("- …另有 ${files.size - MAX_FILES} 个文件未列出\n")
            }
        }.trimEnd()
    }

    fun fallbackReport(
        partial: String,
        files: List<SubagentArtifact>,
        parentQuestion: SubagentParentQuestion? = null,
    ): String {
        val cleanPartial = partial.trim()
        if (cleanPartial.isNotEmpty()) return cleanPartial
        if (parentQuestion != null) {
            return "子智能体暂停并向主智能体请示：${parentQuestion.question}"
        }
        if (files.isNotEmpty()) {
            return "子智能体未输出文字总结，但已实际写入 ${files.size} 个文件（路径见下方产出文件清单），请主 Agent 核验文件内容。"
        }
        return "子智能体已完成执行，但未输出文字摘要。"
    }

    fun split(output: String): Parsed {
        val filesIndex = output.lastIndexOf(FILES_HEADER)
        val beforeFiles = if (filesIndex >= 0) output.substring(0, filesIndex) else output
        val files = if (filesIndex >= 0) {
            output.substring(filesIndex + FILES_HEADER.length)
                .lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("- ") && !it.startsWith("- …") }
                .mapNotNull(SubagentArtifact::fromLine)
                .toList()
        } else {
            emptyList()
        }

        val questionIndex = beforeFiles.lastIndexOf(QUESTION_HEADER)
        val report = if (questionIndex >= 0) {
            beforeFiles.substring(0, questionIndex).trim()
        } else {
            beforeFiles.trim()
        }
        val parentQuestion = if (questionIndex >= 0) {
            SubagentParentQuestion.fromBlock(beforeFiles.substring(questionIndex + QUESTION_HEADER.length))
        } else {
            null
        }
        return Parsed(report = report, files = files, parentQuestion = parentQuestion)
    }

    fun filesJson(files: List<SubagentArtifact>): JSONArray =
        JSONArray().also { array -> files.forEach { array.put(it.toJson()) } }

    fun filesFromJson(array: JSONArray?): List<SubagentArtifact> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val obj = array.optJSONObject(index) ?: continue
                SubagentArtifact.fromJson(obj)?.let(::add)
            }
        }
    }

    /**
     * 所有子智能体共享的交付约定。主 Agent 只能看到最后一条回复和运行时记录的文件清单，
     * 这里把「怎样才算交付可用文件与结论」写进系统提示，不再指望每个预设自己提醒。
     */
    const val CONTRACT =
        "【交付约定】\n" +
            "1. 你的最后一条回复是唯一交付报告：必须以清晰文字结束，不能以工具调用结束，也不能只写「已完成」。\n" +
            "2. 报告开头先给结论（成功 / 部分完成 / 失败），再列关键结果与证据。\n" +
            "3. 产出文本、代码、数据或文档文件时，优先使用 write_file / edit_file 写入明确的文件路径（运行时会自动登记绝对路径、环境、身份与大小交给主 Agent）；若通过 terminal 生成文件，写完后用 stat_file 或 ls 核实存在且非空，并在报告中逐个写出绝对路径及对应的 environment/identity。\n" +
            "4. 大段内容（完整代码、长文档、大表格）写进文件再给路径和要点，不要整段堆在回复里以免截断。\n" +
            "5. 严禁向终端用户提问；遇到需求歧义、缺少前置决策或需要确认的关键取舍，优先调用 `ask_parent` 工具向主智能体请示（附带已查事实与候选方案），然后停止后续工具调用、简短说明进度与阻塞点并结束本轮，等待主智能体回复后通过 resume 续跑。"

    /** 子智能体结束时没有给出任何文字报告时，追问一次用的提示。 */
    const val HANDOFF_PROMPT =
        "你刚才没有给出最终文字交接报告，主 Agent 目前收不到结论。" +
            "现在禁止再调用任何工具，直接用文字回复：先一句话说明任务是否完成，" +
            "再列出关键结果、你创建或修改过的全部文件的绝对路径（含 environment/identity），以及未完成或需要核验的部分。"
}
