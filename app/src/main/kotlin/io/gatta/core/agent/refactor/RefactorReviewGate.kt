package io.gatta.core.agent.refactor

import org.json.JSONArray
import org.json.JSONObject

/**
 * 独立对抗式代码审查门控（铁门 2：Fresh Code Review）。
 *
 * 所有波次跑绿后，另起一个完全未参与编写代码的只读 Reviewer 会话，
 * 只看原始目标、重构蓝图、全量 Diff 和验证报告，专门排查：
 * 1. 遗漏调用方/配置文件；
 * 2. 破坏隐式契约或并发/资源释放安全；
 * 3. 为了过测试而删断言、写吞异常兜底等敷衍改动。
 * 解析采用 fail-closed 原则：无法解析出合法结构化结论一律视为未通过。
 */
internal object RefactorReviewGate {

    internal data class ReviewIssue(
        val file: String,
        val severity: String,
        val description: String,
        val suggestion: String = "",
    )

    internal data class ReviewVerdict(
        val approved: Boolean,
        val summary: String,
        val blockingIssues: List<ReviewIssue> = emptyList(),
        val nonBlockingNotes: List<String> = emptyList(),
        val parseError: String? = null,
    ) {
        fun formatBlockingFeedback(): String = buildString {
            appendLine("独立代码审查未通过，请针对以下阻塞问题逐条根治修复：")
            if (summary.isNotBlank()) appendLine("审查摘要：$summary")
            blockingIssues.forEachIndexed { idx, issue ->
                append("${idx + 1}. ")
                if (issue.file.isNotBlank()) append("`${issue.file}` ")
                append("[${issue.severity}] ${issue.description}")
                if (issue.suggestion.isNotBlank()) append(" -> 建议：${issue.suggestion}")
                append('\n')
            }
        }.trimEnd()
    }

    fun buildReviewPrompt(
        blueprint: RefactorBlueprint,
        diff: RefactorWorkspaceManager.DiffSummary,
        verifySummary: String,
    ): String = buildString {
        appendLine("# 独立对抗式代码审查任务（只读审查，禁止妥协）")
        appendLine("任务标题：${blueprint.title}")
        appendLine("原始目标：${blueprint.goal}")
        appendLine()
        if (blueprint.contracts.isNotEmpty()) {
            appendLine("## 蓝图接口契约清单")
            blueprint.contracts.forEach { c ->
                appendLine("- `${c.symbol}`: `${c.beforeSignature}` -> `${c.afterSignature}`")
            }
            appendLine()
        }
        appendLine("## 验证门控结果")
        appendLine(verifySummary.ifBlank { "无" })
        appendLine()
        appendLine("## 变更统计（共 ${diff.changedFiles.size} 个文件）")
        appendLine(diff.stat.ifBlank { "(empty)" })
        appendLine()
        appendLine("## Diff 内容")
        appendLine("```diff")
        appendLine(diff.diff)
        appendLine("```")
        appendLine()
        appendLine("请严格审查以下 4 点：")
        appendLine("1. 是否存在遗漏未更新的调用方、反射/配置引用或接口契约偏差；")
        appendLine("2. 是否引入并发竞态、锁持有阻塞 IO、资源/协程泄漏或空指针隐患；")
        appendLine("3. 是否存在删减测试断言、吞异常兜底或治标不治本的补丁代码；")
        appendLine("4. 是否符合原任务目标且无多余脏改动。")
        appendLine()
        appendLine("仅输出严格 JSON（不要加多余解释），格式如下：")
        appendLine("""{"approved": true/false, "summary": "一句话结论", "blocking_issues": [{"file": "path", "severity": "critical|high", "description": "问题描述", "suggestion": "修复方向"}], "non_blocking_notes": ["可选建议"]}""")
    }.trimEnd()

    fun parseReviewVerdict(rawOutput: String): ReviewVerdict {
        val jsonText = extractJsonObject(rawOutput)
            ?: return ReviewVerdict(
                approved = false,
                summary = "审查输出未包含合法 JSON，按安全原则拒绝放行。",
                blockingIssues = listOf(
                    ReviewIssue("", "high", "Reviewer 输出格式非法，需重新审查。"),
                ),
                parseError = "MISSING_JSON",
            )
        return try {
            val root = JSONObject(jsonText)
            val approvedFlag = root.optBoolean("approved", false)
            val summary = root.optString("summary", "").trim()
            val blocking = parseIssues(root.optJSONArray("blocking_issues"))
            val notes = parseNotes(root.optJSONArray("non_blocking_notes"))
            // 只要存在阻塞项，即使模型误填 approved=true 也强制驳回。
            val effectiveApproved = approvedFlag && blocking.isEmpty()
            ReviewVerdict(
                approved = effectiveApproved,
                summary = summary,
                blockingIssues = blocking,
                nonBlockingNotes = notes,
            )
        } catch (error: Exception) {
            ReviewVerdict(
                approved = false,
                summary = "审查 JSON 解析失败，按安全原则拒绝放行。",
                blockingIssues = listOf(
                    ReviewIssue("", "high", "Reviewer JSON 解析失败：${error.message.orEmpty()}"),
                ),
                parseError = error.javaClass.simpleName,
            )
        }
    }

    private fun parseIssues(array: JSONArray?): List<ReviewIssue> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val desc = obj.optString("description", "").trim()
                if (desc.isEmpty()) continue
                add(
                    ReviewIssue(
                        file = obj.optString("file", "").trim(),
                        severity = obj.optString("severity", "high").trim().ifEmpty { "high" },
                        description = desc,
                        suggestion = obj.optString("suggestion", "").trim(),
                    ),
                )
            }
        }
    }

    private fun parseNotes(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val text = array.optString(i).trim()
                if (text.isNotEmpty()) add(text)
            }
        }
    }

    private fun extractJsonObject(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) return trimmed
        val fenced = Regex("""```(?:json)?\s*(\{[\s\S]*?\})\s*```""").find(trimmed)
        if (fenced != null) return fenced.groupValues[1]
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start >= 0 && end > start) return trimmed.substring(start, end + 1)
        return null
    }
}
