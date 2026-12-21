package io.gatta.core.agent.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * 压缩免疫的结构化工作记忆槽位（Pinned Working State）。
 *
 * 长任务或大型代码库重构经历多轮 85% 压缩 / 溢出压缩后，纯文本摘要极易丢失
 * “已修改文件清单、接口契约约定、已验证事实、已证伪的死胡同”。
 * 把这些高价值工程事实固定在独立结构化状态里，压缩时强制保留，防止长程漂移与重复踩坑。
 */
internal class PinnedWorkingState(
    initialGoal: String = "",
) {
    private val lock = Any()
    private var goal: String = initialGoal.trim()
    private val modifiedFiles = LinkedHashMap<String, String>()
    private val verifiedFacts = LinkedHashSet<String>()
    private val deadEnds = LinkedHashSet<String>()
    private val contractNotes = LinkedHashSet<String>()

    fun setGoal(value: String) = synchronized(lock) {
        val clean = value.trim()
        if (clean.isNotEmpty()) goal = clean
    }

    fun recordModifiedFile(path: String, summary: String = "") = synchronized(lock) {
        val cleanPath = path.trim()
        if (cleanPath.isEmpty()) return@synchronized
        val cleanSummary = summary.trim().take(MAX_ITEM_CHARS)
        val existing = modifiedFiles[cleanPath]
        modifiedFiles[cleanPath] = if (cleanSummary.isNotEmpty()) cleanSummary else (existing ?: "modified")
        trimMap(modifiedFiles, MAX_MODIFIED_FILES)
    }

    fun recordVerifiedFact(fact: String) = synchronized(lock) {
        addBounded(verifiedFacts, fact, MAX_FACTS)
    }

    fun recordDeadEnd(deadEnd: String) = synchronized(lock) {
        addBounded(deadEnds, deadEnd, MAX_DEAD_ENDS)
    }

    fun recordContractNote(note: String) = synchronized(lock) {
        addBounded(contractNotes, note, MAX_CONTRACTS)
    }

    fun isEmpty(): Boolean = synchronized(lock) {
        goal.isEmpty() && modifiedFiles.isEmpty() && verifiedFacts.isEmpty() &&
            deadEnds.isEmpty() && contractNotes.isEmpty()
    }

    fun modifiedFileCount(): Int = synchronized(lock) { modifiedFiles.size }

    fun toPromptBlock(maxChars: Int = DEFAULT_MAX_PROMPT_CHARS): String = synchronized(lock) {
        if (isEmpty()) return@synchronized ""
        val sb = StringBuilder()
        sb.appendLine("[Pinned Working State - 压缩保留区，禁止忽略]")
        if (goal.isNotEmpty()) {
            sb.append("- 目标：").append(goal.take(400)).append('\n')
        }
        if (contractNotes.isNotEmpty()) {
            sb.appendLine("- 接口与契约约束：")
            contractNotes.forEach { sb.append("  * ").append(it).append('\n') }
        }
        if (modifiedFiles.isNotEmpty()) {
            sb.appendLine("- 已修改文件（${modifiedFiles.size}）：")
            modifiedFiles.forEach { (path, note) ->
                sb.append("  * ").append(path)
                if (note.isNotBlank() && note != "modified") sb.append(" — ").append(note)
                sb.append('\n')
            }
        }
        if (verifiedFacts.isNotEmpty()) {
            sb.appendLine("- 已验证事实：")
            verifiedFacts.forEach { sb.append("  * ").append(it).append('\n') }
        }
        if (deadEnds.isNotEmpty()) {
            sb.appendLine("- 已证伪路径（禁止重复尝试）：")
            deadEnds.forEach { sb.append("  * ").append(it).append('\n') }
        }
        val rendered = sb.toString().trimEnd()
        if (rendered.length <= maxChars) rendered else rendered.take(maxChars - 3) + "..."
    }

    fun toJson(): JSONObject = synchronized(lock) {
        val filesObj = JSONObject()
        modifiedFiles.forEach { (k, v) -> filesObj.put(k, v) }
        JSONObject()
            .put("goal", goal)
            .put("modified_files", filesObj)
            .put("verified_facts", JSONArray(verifiedFacts.toList()))
            .put("dead_ends", JSONArray(deadEnds.toList()))
            .put("contract_notes", JSONArray(contractNotes.toList()))
    }

    private fun addBounded(target: LinkedHashSet<String>, raw: String, limit: Int) {
        val clean = raw.trim().take(MAX_ITEM_CHARS)
        if (clean.isEmpty()) return
        target.remove(clean)
        target.add(clean)
        while (target.size > limit) {
            val first = target.iterator().next()
            target.remove(first)
        }
    }

    private fun trimMap(target: LinkedHashMap<String, String>, limit: Int) {
        while (target.size > limit) {
            val firstKey = target.keys.iterator().next()
            target.remove(firstKey)
        }
    }

    companion object {
        private const val MAX_ITEM_CHARS = 240
        private const val MAX_MODIFIED_FILES = 64
        private const val MAX_FACTS = 24
        private const val MAX_DEAD_ENDS = 16
        private const val MAX_CONTRACTS = 24
        private const val DEFAULT_MAX_PROMPT_CHARS = 3_200

        fun fromJson(json: JSONObject): PinnedWorkingState {
            val state = PinnedWorkingState(json.optString("goal", ""))
            json.optJSONObject("modified_files")?.let { files ->
                val keys = files.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    state.recordModifiedFile(key, files.optString(key, ""))
                }
            }
            json.optJSONArray("verified_facts")?.let { arr ->
                for (i in 0 until arr.length()) state.recordVerifiedFact(arr.optString(i))
            }
            json.optJSONArray("dead_ends")?.let { arr ->
                for (i in 0 until arr.length()) state.recordDeadEnd(arr.optString(i))
            }
            json.optJSONArray("contract_notes")?.let { arr ->
                for (i in 0 until arr.length()) state.recordContractNote(arr.optString(i))
            }
            return state
        }
    }
}
