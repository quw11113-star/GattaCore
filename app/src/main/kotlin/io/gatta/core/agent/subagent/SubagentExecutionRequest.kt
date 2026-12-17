package io.gatta.core.agent.subagent

import org.json.JSONObject

/** Immutable, validated input for one subagent invocation; contains no parent-run resources. */
internal data class SubagentExecutionRequest(
    val prompt: String,
    val description: String,
    val resumeId: String,
    val requestedType: String,
    val customRole: String,
    val customTools: List<String>,
    /** 0 表示用调度器的默认截止时间；否则是本任务的超时秒数。 */
    val timeoutSeconds: Int = 0,
    /** 续跑一条已落盘的历史任务时，源任务 id。 */
    val resumeTaskId: String = "",
) {
    val isResume: Boolean get() = resumeId.isNotEmpty()
    val hasTimeout: Boolean get() = timeoutSeconds > 0
    val continuesDurableTask: Boolean get() = resumeTaskId.isNotEmpty()

    sealed interface ParseResult {
        data class Valid(val request: SubagentExecutionRequest) : ParseResult
        data class Invalid(val code: String, val message: String) : ParseResult
    }

    companion object {
        private const val MAX_TIMEOUT_SECONDS = 21_600

        fun parse(argumentsJson: String): ParseResult {
            val args = runCatching { JSONObject(argumentsJson) }.getOrNull()
                ?: return ParseResult.Invalid("INVALID_ARGUMENTS", "subagent 参数必须是合法的 JSON 对象")
            val prompt = args.optString("prompt").trim()
            if (prompt.isEmpty()) return ParseResult.Invalid("INVALID_ARGUMENTS", "prompt 不能为空")
            val description = args.optString("description").trim()
                .replace(Regex("\\s+"), " ")
                .take(120)
            if (description.isEmpty()) return ParseResult.Invalid("INVALID_ARGUMENTS", "description 不能为空")
            val resumeId = args.optString("resume").trim()
            val resumeTaskId = args.optString("resume_task_id").trim()
            val timeoutSeconds = args.optInt("timeout_seconds", 0)
            if (timeoutSeconds < 0 || timeoutSeconds > MAX_TIMEOUT_SECONDS) {
                return ParseResult.Invalid(
                    "INVALID_ARGUMENTS",
                    "timeout_seconds 必须在 0–$MAX_TIMEOUT_SECONDS 秒之间（0 表示使用默认截止时间）",
                )
            }
            if (resumeTaskId.isNotEmpty() && resumeId.isNotEmpty()) {
                return ParseResult.Invalid(
                    "RESUME_CONFLICT",
                    "resume_task_id 与 resume 不能同时使用：前者按落盘历史重启任务，后者续接本进程内仍活着的 Subagent。",
                )
            }
            val requestedType = args.optString("subagent_type").trim().lowercase()
            if (resumeId.isNotEmpty() && requestedType.isNotEmpty()) {
                return ParseResult.Invalid(
                    "RESUME_WITH_TYPE_UNAVAILABLE",
                    "resume 续接已有 Subagent 时不得同时指定 subagent_type；请仅传递 resume 与 prompt。",
                )
            }
            // Legacy `tools` arguments are ignored. Profiles no longer define a second
            // permission system; the parent runtime config and global gates are authoritative.
            return ParseResult.Valid(
                SubagentExecutionRequest(
                    prompt = prompt,
                    description = description,
                    resumeId = resumeId,
                    requestedType = requestedType,
                    customRole = args.optString("role").trim(),
                    customTools = emptyList(),
                    timeoutSeconds = timeoutSeconds,
                    resumeTaskId = resumeTaskId,
                ),
            )
        }
    }
}
