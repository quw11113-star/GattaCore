package io.gatta.core.agent.refactor

import io.gatta.core.agent.model.PinnedWorkingState
import org.json.JSONArray
import org.json.JSONObject

internal enum class RefactorPhase(val wireName: String) {
    DISCOVERY("discovery"),
    BLUEPRINT("blueprint"),
    EXECUTING_WAVES("executing_waves"),
    REVIEWING("reviewing"),
    COMPLETED("completed"),
    FAILED("failed");

    companion object {
        fun fromWire(value: String): RefactorPhase =
            entries.firstOrNull { it.wireName == value } ?: DISCOVERY
    }
}

internal enum class WaveStatus(val wireName: String) {
    PENDING("pending"),
    RUNNING("running"),
    COMPLETED("completed"),
    FAILED("failed");

    companion object {
        fun fromWire(value: String): WaveStatus =
            entries.firstOrNull { it.wireName == value } ?: PENDING
    }
}

internal data class ContractChange(
    val symbol: String,
    val beforeSignature: String,
    val afterSignature: String,
    val notes: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("symbol", symbol)
        .put("before_signature", beforeSignature)
        .put("after_signature", afterSignature)
        .put("notes", notes)

    companion object {
        fun fromJson(json: JSONObject): ContractChange = ContractChange(
            symbol = json.optString("symbol"),
            beforeSignature = json.optString("before_signature"),
            afterSignature = json.optString("after_signature"),
            notes = json.optString("notes"),
        )
    }
}

internal data class RefactorWave(
    val id: String,
    val title: String,
    val objective: String,
    val targetFiles: List<String>,
    val dependsOn: List<String> = emptyList(),
    val verifyCommand: List<String> = emptyList(),
    val status: WaveStatus = WaveStatus.PENDING,
    val checkpointSha: String? = null,
    val attempts: Int = 0,
    val summary: String = "",
    val lastError: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("objective", objective)
        .put("target_files", JSONArray(targetFiles))
        .put("depends_on", JSONArray(dependsOn))
        .put("verify_command", JSONArray(verifyCommand))
        .put("status", status.wireName)
        .put("checkpoint_sha", checkpointSha ?: JSONObject.NULL)
        .put("attempts", attempts)
        .put("summary", summary)
        .put("last_error", lastError)

    companion object {
        fun fromJson(json: JSONObject): RefactorWave = RefactorWave(
            id = json.getString("id"),
            title = json.optString("title"),
            objective = json.optString("objective"),
            targetFiles = json.optJSONArray("target_files").toStringList(),
            dependsOn = json.optJSONArray("depends_on").toStringList(),
            verifyCommand = json.optJSONArray("verify_command").toStringList(),
            status = WaveStatus.fromWire(json.optString("status")),
            checkpointSha = json.optString("checkpoint_sha").takeIf { !json.isNull("checkpoint_sha") && it.isNotBlank() },
            attempts = json.optInt("attempts", 0),
            summary = json.optString("summary"),
            lastError = json.optString("last_error"),
        )
    }
}

/**
 * 大型代码库重构的结构化蓝图（Blueprint）。
 *
 * 把跨几十个文件的重构拆成可验证的拓扑波次（Waves）：
 * 每个波次只消费“全局契约 + 前序波次摘要 + 本波次目标文件 + PinnedWorkingState”，
 * 用干净的新上下文（Fresh Context per Wave）杜绝长对话压缩降智。
 */
internal data class RefactorBlueprint(
    val taskId: String,
    val title: String,
    val goal: String,
    val repoRoot: String,
    val baseRef: String = "HEAD",
    val contracts: List<ContractChange> = emptyList(),
    val affectedFiles: List<String> = emptyList(),
    val waves: List<RefactorWave> = emptyList(),
    val phase: RefactorPhase = RefactorPhase.BLUEPRINT,
    val sandboxPath: String? = null,
    val sandboxBranch: String? = null,
    val lastGoodCommitSha: String? = null,
    val revision: Long = 1L,
) {
    /** 校验波次依赖图：禁止重复 ID、未知依赖或环依赖。 */
    fun validateAcyclic() {
        val byId = LinkedHashMap<String, RefactorWave>()
        for (wave in waves) {
            require(wave.id.isNotBlank()) { "波次 ID 不能为空" }
            require(byId.put(wave.id, wave) == null) { "存在重复波次 ID：${wave.id}" }
        }
        for (wave in waves) {
            for (dep in wave.dependsOn) {
                require(dep in byId) { "波次 ${wave.id} 依赖了不存在的波次：$dep" }
            }
        }
        val state = HashMap<String, Int>() // 0=unvisited, 1=visiting, 2=visited
        fun dfs(id: String) {
            when (state[id] ?: 0) {
                1 -> throw IllegalArgumentException("重构波次存在循环依赖：$id")
                2 -> return
            }
            state[id] = 1
            byId.getValue(id).dependsOn.forEach(::dfs)
            state[id] = 2
        }
        waves.forEach { dfs(it.id) }
    }

    /** 返回下一个所有前置依赖均已 COMPLETED 的待执行波次。 */
    fun nextRunnableWave(): RefactorWave? {
        val completedIds = waves.asSequence().filter { it.status == WaveStatus.COMPLETED }.map { it.id }.toSet()
        return waves.firstOrNull { wave ->
            (wave.status == WaveStatus.PENDING || wave.status == WaveStatus.RUNNING) &&
                wave.dependsOn.all { it in completedIds }
        }
    }

    fun allWavesCompleted(): Boolean = waves.isNotEmpty() && waves.all { it.status == WaveStatus.COMPLETED }

    fun withUpdatedWave(updated: RefactorWave): RefactorBlueprint = copy(
        waves = waves.map { if (it.id == updated.id) updated else it },
        revision = revision + 1,
    )

    /**
     * 为单个波次构建“全新干净上下文”提示词（Fresh Context per Wave），
     * 避免把前几十轮的冗余工具输出继续拖进当前波次。
     */
    fun buildFreshWavePrompt(
        wave: RefactorWave,
        pinnedState: PinnedWorkingState? = null,
        priorDiagnostics: String = "",
    ): String = buildString {
        appendLine("# 重构波次执行任务 [${wave.id}] ${wave.title}")
        appendLine("总目标：$goal")
        appendLine()
        if (contracts.isNotEmpty()) {
            appendLine("## 全局接口契约变更（所有波次必须严格一致）")
            contracts.forEach { c ->
                append("- `").append(c.symbol).append("`: `")
                    .append(c.beforeSignature).append("` -> `")
                    .append(c.afterSignature).append('`')
                if (c.notes.isNotBlank()) append("（").append(c.notes).append('）')
                append('\n')
            }
            appendLine()
        }
        val doneWaves = waves.filter { it.status == WaveStatus.COMPLETED }
        if (doneWaves.isNotEmpty()) {
            appendLine("## 前序已完成波次摘要")
            doneWaves.forEach { done ->
                append("- [").append(done.id).append("] ").append(done.title)
                if (done.summary.isNotBlank()) append("：").append(done.summary)
                append('\n')
            }
            appendLine()
        }
        val pinned = pinnedState?.takeUnless { it.isEmpty() }?.toPromptBlock().orEmpty()
        if (pinned.isNotEmpty()) {
            appendLine(pinned)
            appendLine()
        }
        appendLine("## 当前波次目标")
        appendLine(wave.objective)
        if (wave.targetFiles.isNotEmpty()) {
            appendLine("重点目标文件：${wave.targetFiles.joinToString(", ")}")
        }
        if (priorDiagnostics.isNotBlank()) {
            appendLine()
            appendLine("## 上一次验证失败的精准诊断（请针对根因修复，禁止删测试或敷衍兜底）")
            appendLine(priorDiagnostics.trim())
        }
        appendLine()
        append("要求：只完成当前波次范围内的修改，保持编译和测试可验证；完成后简明总结改了哪些文件及关键变更。")
    }.trimEnd()

    fun toJson(): JSONObject = JSONObject()
        .put("task_id", taskId)
        .put("title", title)
        .put("goal", goal)
        .put("repo_root", repoRoot)
        .put("base_ref", baseRef)
        .put("contracts", JSONArray().also { arr -> contracts.forEach { arr.put(it.toJson()) } })
        .put("affected_files", JSONArray(affectedFiles))
        .put("waves", JSONArray().also { arr -> waves.forEach { arr.put(it.toJson()) } })
        .put("phase", phase.wireName)
        .put("sandbox_path", sandboxPath ?: JSONObject.NULL)
        .put("sandbox_branch", sandboxBranch ?: JSONObject.NULL)
        .put("last_good_commit_sha", lastGoodCommitSha ?: JSONObject.NULL)
        .put("revision", revision)

    companion object {
        fun fromJson(json: JSONObject): RefactorBlueprint {
            val contractsArr = json.optJSONArray("contracts")
            val contracts = buildList {
                if (contractsArr != null) {
                    for (i in 0 until contractsArr.length()) {
                        contractsArr.optJSONObject(i)?.let { add(ContractChange.fromJson(it)) }
                    }
                }
            }
            val wavesArr = json.optJSONArray("waves")
            val waves = buildList {
                if (wavesArr != null) {
                    for (i in 0 until wavesArr.length()) {
                        wavesArr.optJSONObject(i)?.let { add(RefactorWave.fromJson(it)) }
                    }
                }
            }
            return RefactorBlueprint(
                taskId = json.getString("task_id"),
                title = json.optString("title"),
                goal = json.optString("goal"),
                repoRoot = json.optString("repo_root"),
                baseRef = json.optString("base_ref", "HEAD"),
                contracts = contracts,
                affectedFiles = json.optJSONArray("affected_files").toStringList(),
                waves = waves,
                phase = RefactorPhase.fromWire(json.optString("phase")),
                sandboxPath = json.optString("sandbox_path").takeIf { !json.isNull("sandbox_path") && it.isNotBlank() },
                sandboxBranch = json.optString("sandbox_branch").takeIf { !json.isNull("sandbox_branch") && it.isNotBlank() },
                lastGoodCommitSha = json.optString("last_good_commit_sha").takeIf { !json.isNull("last_good_commit_sha") && it.isNotBlank() },
                revision = json.optLong("revision", 1L),
            )
        }
    }
}

private fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    return buildList(length()) {
        for (i in 0 until length()) {
            val value = optString(i).trim()
            if (value.isNotEmpty()) add(value)
        }
    }
}
