package io.gatta.core.agent.model

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * 根因优先执行守卫（Root-Cause-First Guard）：
 *
 * 从引擎层抑制 AI「只打表象补丁、不修问题根源」的常见短视倾向：
 * 1. 故障态补丁气味嗅探（Band-Aid Smell Detector）：
 *    在当前 run 经历过编译/构建/工具失败后，对 edit_file / write_file 新增代码做毫秒级静态扫描，
 *    识别空 catch 吞异常、硬塞 delay/Thread.sleep 掩盖竞态、弱化校验断言、消费端 "null" 特判等气味，
 *    在工具回执中附带 `_gatta_root_cause_review` 提醒（零额外模型 Token 消耗）。
 * 2. 强制「先诊断、再动手」与语义震荡（鬼打墙）检测：
 *    若某文件在失败后未经上游源码读取/检索即被反复编辑，或同一文件反复修改 ≥ 3 次仍持续报错，
 *    向下一轮注入临时运行时根因诊断约束（不写入持久历史，保护 Prompt Cache）。
 * 3. 改前基线快照登记：
 *    在每次修改常规本地文本文件前留存最初内容快照（单文件 ≤ 512 KiB），供后续核对与一键回滚。
 */
internal class AgentRootCauseGuard {

    data class FileBaseline(
        val path: String,
        val existedBefore: Boolean,
        val originalContent: String?,
        val editCount: Int,
    )

    private val lock = Any()
    private var hasSeenFailure = false
    private var lastFailureSummary = ""
    private var readsSinceLastEdit = 0
    private val fileEditCounts = linkedMapOf<String, Int>()
    private val fileBaselines = linkedMapOf<String, FileBaseline>()
    private var lastEditedPath: String? = null
    private var blindEditStreakOnSameFile = 0
    private var nextHint: String? = null

    fun pendingHint(): String? = synchronized(lock) { nextHint }

    fun baselinesSnapshot(): List<FileBaseline> = synchronized(lock) { fileBaselines.values.toList() }

    /**
     * 在文件修改工具执行前留存基线（可选调用）；即便未预先调用，observe 也会按路径记账。
     */
    fun captureBaselineIfNeeded(path: String) {
        val clean = path.trim()
        if (clean.isEmpty() || !clean.startsWith("/")) return
        synchronized(lock) {
            if (clean in fileBaselines) return
            val file = File(clean)
            val baseline = runCatching {
                when {
                    !file.exists() -> FileBaseline(clean, existedBefore = false, originalContent = null, editCount = 0)
                    file.isFile && file.canRead() && file.length() <= MAX_BASELINE_BYTES ->
                        FileBaseline(clean, existedBefore = true, originalContent = file.readText(Charsets.UTF_8), editCount = 0)
                    else -> FileBaseline(clean, existedBefore = true, originalContent = null, editCount = 0)
                }
            }.getOrDefault(FileBaseline(clean, existedBefore = true, originalContent = null, editCount = 0))
            fileBaselines[clean] = baseline
        }
    }

    /**
     * 审视单条工具调用回执：更新故障/探索状态，并在发现「治标补丁气味」时向回执附加轻量提醒。
     */
    fun inspectAndAnnotate(
        call: AgentModelClient.ToolCall,
        executedArgsJson: String,
        result: AgentModelClient.ToolResult,
    ): AgentModelClient.ToolResult {
        if (result.sensitive) return result
        val toolName = call.name.lowercase()
        val args = runCatching { JSONObject(executedArgsJson.ifBlank { "{}" }) }.getOrNull() ?: JSONObject()

        // 1. 探索 / 读取类工具：模型正在主动追查上下文与上游调用链，解除盲改警报
        if (toolName in EXPLORE_TOOLS) {
            synchronized(lock) {
                readsSinceLastEdit++
                blindEditStreakOnSameFile = 0
                if (readsSinceLastEdit >= 2) nextHint = null
            }
            return result
        }

        // 2. 判定本条工具结果是否呈现编译/构建/执行失败
        val failed = isFailureOutcome(toolName, result.content)
        if (failed) {
            synchronized(lock) {
                hasSeenFailure = true
                lastFailureSummary = extractShortFailure(result.content)
                if (lastEditedPath != null && (fileEditCounts[lastEditedPath] ?: 0) >= 2) {
                    nextHint = buildRootCauseHint(
                        targetPath = lastEditedPath!!,
                        edits = fileEditCounts[lastEditedPath] ?: 2,
                        failureHint = lastFailureSummary,
                        smells = emptyList(),
                    )
                }
            }
            return result
        }

        // 3. 若终端/构建命令明确成功（例如 gradle BUILD SUCCESSFUL），清掉旧故障态
        if (toolName in VERIFY_TOOLS && looksLikeVerificationSuccess(result.content)) {
            synchronized(lock) {
                hasSeenFailure = false
                blindEditStreakOnSameFile = 0
                nextHint = null
            }
            return result
        }

        // 4. 代码修改工具：检测盲改震荡 + 扫描治标补丁气味
        if (toolName in CODE_EDIT_TOOLS) {
            val path = args.optString("path").trim()
            val addedText = extractAddedCode(toolName, args)
            val smells = synchronized(lock) {
                if (path.isNotEmpty()) {
                    val count = (fileEditCounts[path] ?: 0) + 1
                    fileEditCounts[path] = count
                    fileBaselines[path]?.let { b -> fileBaselines[path] = b.copy(editCount = count) }
                    if (path == lastEditedPath && readsSinceLastEdit == 0) {
                        blindEditStreakOnSameFile++
                    } else {
                        blindEditStreakOnSameFile = 1
                    }
                    lastEditedPath = path
                    readsSinceLastEdit = 0
                }
                val detected = if (hasSeenFailure && addedText.isNotBlank()) detectBandAidSmells(addedText) else emptyList()
                val currentEdits = fileEditCounts[path] ?: 1
                if (detected.isNotEmpty() || (hasSeenFailure && (blindEditStreakOnSameFile >= 2 || currentEdits >= 3))) {
                    nextHint = buildRootCauseHint(
                        targetPath = path.ifBlank { "当前文件" },
                        edits = currentEdits,
                        failureHint = lastFailureSummary,
                        smells = detected,
                    )
                }
                detected
            }

            if (smells.isNotEmpty()) {
                val enriched = runCatching {
                    JSONObject(result.content).apply {
                        put(
                            "_gatta_root_cause_review",
                            JSONObject()
                                .put("warning", "检测到疑似「打表象补丁」写法，请核对是否真正修复了上游根源。")
                                .put("smells", JSONArray(smells))
                                .put("rule", "优先定位并修复数据/状态的生产者根源，避免用吞异常、硬延时或消费端特判掩盖问题。"),
                        )
                    }.toString()
                }.getOrNull()
                if (enriched != null) {
                    return result.copy(content = enriched)
                }
            }
        }
        return result
    }

    private fun extractAddedCode(toolName: String, args: JSONObject): String = when (toolName) {
        "edit_file" -> {
            val oldText = args.optString("old_text")
            val newText = args.optString("new_text")
            if (oldText.isBlank()) newText
            else newText.lines().filterNot { line -> oldText.contains(line.trim()) && line.trim().length > 4 }
                .joinToString("\n")
        }
        "write_file" -> args.optString("content").take(32_000)
        else -> ""
    }

    private fun detectBandAidSmells(addedCode: String): List<String> {
        val smells = mutableListOf<String>()
        if (EMPTY_CATCH_REGEX.containsMatchIn(addedCode)) {
            smells += "新增空 catch/onFailure 块吞掉异常，可能掩盖真实崩溃根因"
        }
        if (RUN_CATCHING_NULL_REGEX.containsMatchIn(addedCode)) {
            smells += "新增 runCatching{}.getOrNull()/getOrDefault 静默降级，请确认不是在遮蔽上游 Bug"
        }
        if (HARDCODED_SLEEP_REGEX.containsMatchIn(addedCode)) {
            smells += "新增硬编码 delay/Thread.sleep，若为竞态或时序问题应从同步/状态机根源修复"
        }
        if (SUPPRESS_OR_IGNORE_REGEX.containsMatchIn(addedCode)) {
            smells += "新增 @Suppress/@Ignore 跳过检查或测试，请优先修复问题本身"
        }
        if (NULL_STRING_PATCH_REGEX.containsMatchIn(addedCode)) {
            smells += "新增字面量 \"null\" 字符串兜底判断，请检查上游序列化写入端为何产出了脏数据"
        }
        return smells
    }

    private fun buildRootCauseHint(
        targetPath: String,
        edits: Int,
        failureHint: String,
        smells: List<String>,
    ): String = buildString {
        append("根因优先提醒：")
        if (smells.isNotEmpty()) {
            append("你刚刚在 ").append(targetPath).append(" 中引入了疑似表象补丁（")
                .append(smells.joinToString("；")).append("）。")
        } else {
            append("文件 ").append(targetPath).append(" 在故障状态下已被连续修改 ").append(edits).append(" 次。")
        }
        if (failureHint.isNotBlank()) {
            append("最近报错特征：").append(failureHint).append("。")
        }
        append("请先停下局部修补：")
        append("1) 用 grep_files / read_file 向上游追查调用链与数据生产者，确认当前报错点是「受害者」还是「根源」；")
        append("2) 若先前修改未生效，先清理无效改动回到干净基线，再从根源一次性修复；")
        append("3) 若该 Bug 属于共性缺陷，顺手检索全仓同类调用点一并治理。")
    }

    private fun isFailureOutcome(toolName: String, content: String): Boolean {
        val json = AgentToolRetryPolicy.parse(content)
        if (json != null) {
            if (json.opt("ok") == false) return true
            val exitCode = json.optInt("exit_code", 0)
            if (exitCode != 0) return true
            if (AgentToolRetryPolicy.isFailure(toolName, json)) return true
        }
        if (toolName !in VERIFY_TOOLS) return false
        val sample = content.take(1_200)
        return FAILURE_OUTPUT_REGEX.containsMatchIn(sample)
    }

    private fun looksLikeVerificationSuccess(content: String): Boolean {
        val json = AgentToolRetryPolicy.parse(content)
        if (json != null && json.opt("ok") == true && json.optInt("exit_code", 0) == 0) {
            return VERIFICATION_SUCCESS_REGEX.containsMatchIn(content.take(2_400))
        }
        return false
    }

    private fun extractShortFailure(content: String): String {
        val json = AgentToolRetryPolicy.parse(content)
        val msg = json?.optString("message")?.takeIf { it.isNotBlank() }
            ?: json?.optString("stderr")?.lineSequence()?.firstOrNull { it.isNotBlank() }
            ?: content.lineSequence().firstOrNull { FAILURE_OUTPUT_REGEX.containsMatchIn(it) }
            ?: ""
        return msg.trim().take(120)
    }

    companion object {
        private const val MAX_BASELINE_BYTES = 512L * 1024L
        private val EXPLORE_TOOLS = setOf("read_file", "grep_files", "glob_files", "list_directory", "stat_file", "conversation_history")
        private val CODE_EDIT_TOOLS = setOf("edit_file", "write_file")
        private val VERIFY_TOOLS = setOf("terminal", "terminal_job", "pc_act")

        private val EMPTY_CATCH_REGEX = Regex("""\bcatch\s*\([^)]*\)\s*\{\s*\}|\bonFailure\s*\{\s*\}""")
        private val RUN_CATCHING_NULL_REGEX = Regex("""runCatching\s*\{[^}]{0,260}\}\s*\.(?:getOrNull|getOrDefault)\s*\(""")
        private val HARDCODED_SLEEP_REGEX = Regex("""\b(?:Thread\.sleep|SystemClock\.sleep)\s*\(\s*\d+|\bdelay\s*\(\s*[5-9]\d{2,}L?\s*\)""")
        private val SUPPRESS_OR_IGNORE_REGEX = Regex("""@(?:Suppress|Ignore|SuppressWarnings)\b""")
        private val NULL_STRING_PATCH_REGEX = Regex("""[!=]=\s*"null"|"null"\s*[!=]=""")
        private val FAILURE_OUTPUT_REGEX = Regex(
            """BUILD FAILED|Unresolved reference|Compilation error|Exception:|AssertionError|exit_code"?\s*:\s*[1-9]""",
            RegexOption.IGNORE_CASE,
        )
        private val VERIFICATION_SUCCESS_REGEX = Regex(
            """BUILD SUCCESSFUL|\b\d+\s+passed\b|tests?\s+passed|\bOK\s*\(\d+\s+tests?\)|All tests passed""",
            RegexOption.IGNORE_CASE,
        )
    }
}
