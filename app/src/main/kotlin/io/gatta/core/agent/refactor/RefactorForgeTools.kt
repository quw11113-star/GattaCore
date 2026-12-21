package io.gatta.core.agent.refactor

import android.content.Context
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentToolSchema
import io.gatta.core.agent.model.PinnedWorkingState
import io.gatta.core.ui.components.AgentGoalStore
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * 重型代码库重构引擎的主会话工具入口（`refactor_forge`）。
 *
 * 把 Git Worktree 沙盒、蓝图分波次（Fresh Context per Wave）、编译/单测降噪门控、
 * 独立对抗式 Code Review 与崩溃断点续跑直接开放给主智能体，并实时同步上层 `AgentGoalStore` 状态栏。
 */
internal object RefactorForgeTools {
    const val TOOL_NAME = "refactor_forge"
    const val SNAPSHOT_HEADER = "[重型重构引擎快照 · 持久化状态]"
    val names = setOf(TOOL_NAME)

    fun appendSchemas(tools: JSONArray) {
        tools.put(schema())
    }

    fun schema(): JSONObject {
        val contractSchema = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject()
                    .put("symbol", JSONObject().put("type", "string").put("description", "符号名，如 Client.send"))
                    .put("before_signature", JSONObject().put("type", "string").put("description", "改造前签名"))
                    .put("after_signature", JSONObject().put("type", "string").put("description", "改造后签名"))
                    .put("notes", JSONObject().put("type", "string").put("description", "可选约束说明")),
            )
            .put("required", JSONArray(listOf("symbol", "before_signature", "after_signature")))

        val waveSchema = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject()
                    .put("id", JSONObject().put("type", "string").put("description", "波次 ID，如 w1"))
                    .put("title", JSONObject().put("type", "string").put("description", "波次标题"))
                    .put("objective", JSONObject().put("type", "string").put("description", "本波次具体修改目标"))
                    .put(
                        "target_files",
                        JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                            .put("description", "本波次重点修改的文件路径列表"),
                    )
                    .put(
                        "depends_on",
                        JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                            .put("description", "前置依赖波次 ID 列表"),
                    )
                    .put(
                        "verify_command",
                        JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                            .put("description", "本波次编译或单测校验命令 argv，例如 [\"./gradlew\", \":app:testDebugUnitTest\"]"),
                    ),
            )
            .put("required", JSONArray(listOf("id", "title", "objective")))

        return AgentToolSchema.function(
            name = TOOL_NAME,
            description =
                "管理大型代码库的异步重型重构任务：自动创建隔离 Git Worktree 沙盒、持久化重构蓝图与拓扑波次、" +
                    "为每个波次生成干净上下文（Fresh Context per Wave）、执行编译/单测确定性门控与自动检查点提交、" +
                    "失败一键回滚，并在全部波次跑绿后生成独立对抗式 Code Review 审查任务。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "action",
                            JSONObject()
                                .put("type", "string")
                                .put(
                                    "enum",
                                    JSONArray(
                                        listOf(
                                            "create_blueprint",
                                            "status",
                                            "next_wave",
                                            "verify_and_checkpoint",
                                            "rollback_wave",
                                            "prepare_review",
                                            "record_review",
                                            "cleanup",
                                        ),
                                    ),
                                )
                                .put("description", "重构引擎操作类型。"),
                        )
                        .put("task_id", JSONObject().put("type", "string").put("description", "重构任务 ID（create_blueprint 可选，其余操作必填）。"))
                        .put("title", JSONObject().put("type", "string").put("description", "重构任务标题（create_blueprint 必填）。"))
                        .put("goal", JSONObject().put("type", "string").put("description", "总重构目标与交付标准（create_blueprint 必填）。"))
                        .put("repo_root", JSONObject().put("type", "string").put("description", "Git 仓库根目录绝对路径（create_blueprint 必填）。"))
                        .put("base_ref", JSONObject().put("type", "string").put("description", "基准 Git ref，默认 HEAD。"))
                        .put("contracts", JSONObject().put("type", "array").put("items", contractSchema).put("description", "接口契约变更清单。"))
                        .put("waves", JSONObject().put("type", "array").put("items", waveSchema).put("description", "拓扑执行波次列表（create_blueprint 必填）。"))
                        .put("wave_id", JSONObject().put("type", "string").put("description", "目标波次 ID（verify_and_checkpoint 必填）。"))
                        .put("summary", JSONObject().put("type", "string").put("description", "波次完成摘要或检查点说明。"))
                        .put(
                            "modified_files",
                            JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                                .put("description", "本波次已修改的文件路径，写入压缩免疫工作记忆。"),
                        )
                        .put("commit_sha", JSONObject().put("type", "string").put("description", "可选回滚目标提交 SHA，默认回滚到最近绿灯检查点。"))
                        .put("review_output", JSONObject().put("type", "string").put("description", "独立 Reviewer 返回的原始 JSON 审查结论（record_review 必填）。"))
                        .put("delete_branch", JSONObject().put("type", "boolean").put("default", false).put("description", "cleanup 时是否连带删除隔离分支。")),
                )
                .put("required", JSONArray().put("action"))
                .put("additionalProperties", false),
        )
    }

    fun stateDirFor(context: Context): File = File(context.filesDir, "gatta_refactor_state")

    /** 组装活跃重构任务的精简快照，注入到主对话提示词头部，跨轮次与重启不丢进度。 */
    fun buildPromptSnapshot(context: Context): String = buildPromptSnapshot(stateDirFor(context))

    internal fun buildPromptSnapshot(stateDir: File): String {
        val store = RefactorStateStore(stateDir)
        val activeStates = store.listTaskIds()
            .mapNotNull { store.load(it) }
            .filter { it.blueprint.phase != RefactorPhase.COMPLETED && it.blueprint.phase != RefactorPhase.FAILED }
            .sortedByDescending { it.updatedAtMs }
            .take(2)
        if (activeStates.isEmpty()) return ""
        return buildString {
            appendLine(SNAPSHOT_HEADER)
            activeStates.forEach { state ->
                val bp = state.blueprint
                val done = bp.waves.count { it.status == WaveStatus.COMPLETED }
                append("- 任务 `").append(bp.taskId).append("`（").append(bp.title).append("）")
                append(" · 阶段=").append(bp.phase.wireName)
                append(" · 波次=").append(done).append('/').append(bp.waves.size)
                bp.sandboxBranch?.let { append(" · 沙盒分支=").append(it) }
                bp.sandboxPath?.let { append(" · 沙盒目录=").append(it) }
                append('\n')
                bp.nextRunnableWave()?.let { next ->
                    append("  下一步可运行波次：`").append(next.id).append("` ").append(next.title).append('\n')
                }
            }
            append("请使用 `refactor_forge` 工具按波次推进与校验，避免在主工作区直接零散改动。")
        }.trimEnd()
    }

    fun execute(
        context: Context,
        conversationId: String?,
        call: AgentModelClient.ToolCall,
    ): AgentModelClient.ToolResult = execute(
        stateDir = stateDirFor(context),
        conversationId = conversationId,
        call = call,
        workspaceManager = RefactorWorkspaceManager(),
        verifyGate = RefactorVerifyGate(),
        syncUi = { cid, title, active, round, status ->
            if (!cid.isNullOrBlank()) {
                AgentGoalStore.update(cid) { current ->
                    current.copy(
                        text = title.ifBlank { current.text },
                        active = active,
                        rounds = round.coerceAtLeast(current.rounds),
                        statusText = status,
                    )
                }
            }
        },
    )

    internal fun execute(
        stateDir: File,
        conversationId: String?,
        call: AgentModelClient.ToolCall,
        workspaceManager: RefactorWorkspaceManager = RefactorWorkspaceManager(),
        verifyGate: RefactorVerifyGate = RefactorVerifyGate(),
        syncUi: (String?, String, Boolean, Int, String) -> Unit = { _, _, _, _, _ -> },
    ): AgentModelClient.ToolResult {
        val args = runCatching { JSONObject(call.argumentsJson.ifBlank { "{}" }) }.getOrElse {
            return errorJson("INVALID_ARGUMENT", "refactor_forge 参数不是合法 JSON")
        }
        val action = args.optString("action").trim()
        val store = RefactorStateStore(stateDir)
        return try {
            when (action) {
                "create_blueprint" -> handleCreateBlueprint(args, store, workspaceManager, conversationId, syncUi)
                "status" -> handleStatus(args, store)
                "next_wave" -> handleNextWave(args, store)
                "verify_and_checkpoint" -> handleVerifyAndCheckpoint(args, store, workspaceManager, verifyGate, conversationId, syncUi)
                "rollback_wave" -> handleRollbackWave(args, store, workspaceManager, conversationId, syncUi)
                "prepare_review" -> handlePrepareReview(args, store, workspaceManager, conversationId, syncUi)
                "record_review" -> handleRecordReview(args, store, conversationId, syncUi)
                "cleanup" -> handleCleanup(args, store, workspaceManager, conversationId, syncUi)
                else -> errorJson("UNKNOWN_ACTION", "不支持的 refactor_forge action：$action")
            }
        } catch (error: Exception) {
            errorJson("REFACTOR_FORGE_ERROR", error.message ?: error.javaClass.simpleName)
        }
    }

    private fun handleCreateBlueprint(
        args: JSONObject,
        store: RefactorStateStore,
        workspaceManager: RefactorWorkspaceManager,
        conversationId: String?,
        syncUi: (String?, String, Boolean, Int, String) -> Unit,
    ): AgentModelClient.ToolResult {
        val title = args.optString("title").trim()
        val goal = args.optString("goal").trim()
        val repoRoot = args.optString("repo_root").trim()
        val baseRef = args.optString("base_ref").trim().ifEmpty { "HEAD" }
        val wavesJson = args.optJSONArray("waves")
        if (title.isEmpty() || goal.isEmpty() || repoRoot.isEmpty() || wavesJson == null || wavesJson.length() == 0) {
            return errorJson("MISSING_REQUIRED_FIELDS", "create_blueprint 需要 title、goal、repo_root 以及非空 waves 列表。")
        }
        val taskId = args.optString("task_id").trim().ifEmpty {
            "rf-${java.util.UUID.randomUUID().toString().take(8)}"
        }
        val contracts = buildList {
            val arr = args.optJSONArray("contracts")
            if (arr != null) {
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { add(ContractChange.fromJson(it)) }
            }
        }
        val waves = buildList {
            for (i in 0 until wavesJson.length()) {
                wavesJson.optJSONObject(i)?.let { add(RefactorWave.fromJson(it)) }
            }
        }
        val affectedFiles = waves.flatMap { it.targetFiles }.distinct()
        var blueprint = RefactorBlueprint(
            taskId = taskId,
            title = title,
            goal = goal,
            repoRoot = repoRoot,
            baseRef = baseRef,
            contracts = contracts,
            affectedFiles = affectedFiles,
            waves = waves,
            phase = RefactorPhase.EXECUTING_WAVES,
        )
        blueprint.validateAcyclic()

        val sandbox = workspaceManager.createSandbox(File(repoRoot), taskId, baseRef)
        blueprint = blueprint.copy(
            sandboxPath = sandbox.worktreeDir.absolutePath,
            sandboxBranch = sandbox.branchName,
            lastGoodCommitSha = sandbox.baseCommitSha,
        )
        val pinned = PinnedWorkingState(goal).also { state ->
            contracts.forEach { c -> state.recordContractNote("${c.symbol}: ${c.beforeSignature} -> ${c.afterSignature}") }
        }
        store.save(blueprint, pinned)
        syncUi(conversationId, "重构：$title", true, 1, "沙盒就绪 · 0/${waves.size} 波次 (${sandbox.branchName})")

        return okJson(
            JSONObject()
                .put("action", "create_blueprint")
                .put("task_id", taskId)
                .put("sandbox_path", sandbox.worktreeDir.absolutePath)
                .put("sandbox_branch", sandbox.branchName)
                .put("base_commit_sha", sandbox.baseCommitSha)
                .put("wave_count", waves.size)
                .put("next_wave_id", blueprint.nextRunnableWave()?.id ?: JSONObject.NULL),
        )
    }

    private fun handleStatus(args: JSONObject, store: RefactorStateStore): AgentModelClient.ToolResult {
        val taskId = args.optString("task_id").trim()
        if (taskId.isEmpty()) {
            val tasks = JSONArray()
            store.listTaskIds().mapNotNull { store.load(it) }.forEach { state ->
                val bp = state.blueprint
                tasks.put(
                    JSONObject()
                        .put("task_id", bp.taskId)
                        .put("title", bp.title)
                        .put("phase", bp.phase.wireName)
                        .put("completed_waves", bp.waves.count { it.status == WaveStatus.COMPLETED })
                        .put("total_waves", bp.waves.size)
                        .put("sandbox_branch", bp.sandboxBranch ?: JSONObject.NULL),
                )
            }
            return okJson(JSONObject().put("action", "status").put("tasks", tasks))
        }
        val state = store.load(taskId) ?: return errorJson("TASK_NOT_FOUND", "找不到重构任务：$taskId")
        return okJson(
            JSONObject()
                .put("action", "status")
                .put("blueprint", state.blueprint.toJson())
                .put("pinned_state", state.pinnedState.toJson()),
        )
    }

    private fun handleNextWave(args: JSONObject, store: RefactorStateStore): AgentModelClient.ToolResult {
        val taskId = args.optString("task_id").trim()
        val state = store.load(taskId) ?: return errorJson("TASK_NOT_FOUND", "找不到重构任务：$taskId")
        val next = state.blueprint.nextRunnableWave()
            ?: return okJson(
                JSONObject()
                    .put("action", "next_wave")
                    .put("task_id", taskId)
                    .put("all_waves_completed", state.blueprint.allWavesCompleted())
                    .put("wave", JSONObject.NULL),
            )
        val freshPrompt = state.blueprint.buildFreshWavePrompt(next, state.pinnedState, next.lastError)
        return okJson(
            JSONObject()
                .put("action", "next_wave")
                .put("task_id", taskId)
                .put("sandbox_path", state.blueprint.sandboxPath ?: state.blueprint.repoRoot)
                .put("wave", next.toJson())
                .put("fresh_wave_prompt", freshPrompt),
        )
    }

    private fun handleVerifyAndCheckpoint(
        args: JSONObject,
        store: RefactorStateStore,
        workspaceManager: RefactorWorkspaceManager,
        verifyGate: RefactorVerifyGate,
        conversationId: String?,
        syncUi: (String?, String, Boolean, Int, String) -> Unit,
    ): AgentModelClient.ToolResult {
        val taskId = args.optString("task_id").trim()
        val waveId = args.optString("wave_id").trim()
        val summary = args.optString("summary").trim()
        val state = store.load(taskId) ?: return errorJson("TASK_NOT_FOUND", "找不到重构任务：$taskId")
        val bp = state.blueprint
        val wave = bp.waves.firstOrNull { it.id == waveId }
            ?: return errorJson("WAVE_NOT_FOUND", "找不到波次：$waveId")
        val sandbox = resolveSandbox(bp) ?: return errorJson("SANDBOX_MISSING", "重构任务缺少有效沙盒路径")

        args.optJSONArray("modified_files")?.let { arr ->
            for (i in 0 until arr.length()) state.pinnedState.recordModifiedFile(arr.optString(i), waveId)
        }
        val verification = verifyGate.verify(sandbox.worktreeDir, wave.verifyCommand)
        if (!verification.passed) {
            state.pinnedState.recordDeadEnd("波次 [$waveId] 验证失败：${verification.diagnostics.firstOrNull()?.format() ?: "verify_failed"}")
            val updated = bp.withUpdatedWave(wave.copy(status = WaveStatus.RUNNING, attempts = wave.attempts + 1, lastError = verification.compactReport))
            store.save(updated, state.pinnedState)
            val doneCount = updated.waves.count { it.status == WaveStatus.COMPLETED }
            syncUi(conversationId, "重构：${updated.title}", true, doneCount + 1, "波次 [$waveId] 验证未通过，等待修复")
            return okJson(
                JSONObject()
                    .put("action", "verify_and_checkpoint")
                    .put("passed", false)
                    .put("wave_id", waveId)
                    .put("diagnostics", verification.compactReport),
            )
        }

        val ckpt = workspaceManager.checkpoint(sandbox, waveId, summary.ifBlank { wave.title })
        if (!ckpt.ok) return errorJson("CHECKPOINT_FAILED", ckpt.error)
        state.pinnedState.recordVerifiedFact("波次 [$waveId] 验证通过并打检查点 ${ckpt.commitSha.take(8)}")
        val updated = bp.withUpdatedWave(
            wave.copy(
                status = WaveStatus.COMPLETED,
                checkpointSha = ckpt.commitSha,
                attempts = wave.attempts + 1,
                summary = summary.ifBlank { wave.title },
                lastError = "",
            ),
        ).copy(lastGoodCommitSha = ckpt.commitSha)
        store.save(updated, state.pinnedState)

        val doneCount = updated.waves.count { it.status == WaveStatus.COMPLETED }
        val statusText = if (updated.allWavesCompleted()) {
            "全部 ${updated.waves.size} 波次已验绿 · 待独立审查"
        } else {
            "波次 $doneCount/${updated.waves.size} 已验绿 · 检查点 ${ckpt.commitSha.take(8)}"
        }
        syncUi(conversationId, "重构：${updated.title}", true, doneCount + 1, statusText)

        return okJson(
            JSONObject()
                .put("action", "verify_and_checkpoint")
                .put("passed", true)
                .put("wave_id", waveId)
                .put("checkpoint_sha", ckpt.commitSha)
                .put("all_waves_completed", updated.allWavesCompleted())
                .put("next_wave_id", updated.nextRunnableWave()?.id ?: JSONObject.NULL),
        )
    }

    private fun handleRollbackWave(
        args: JSONObject,
        store: RefactorStateStore,
        workspaceManager: RefactorWorkspaceManager,
        conversationId: String?,
        syncUi: (String?, String, Boolean, Int, String) -> Unit,
    ): AgentModelClient.ToolResult {
        val taskId = args.optString("task_id").trim()
        val state = store.load(taskId) ?: return errorJson("TASK_NOT_FOUND", "找不到重构任务：$taskId")
        val sandbox = resolveSandbox(state.blueprint) ?: return errorJson("SANDBOX_MISSING", "重构任务缺少有效沙盒路径")
        val targetSha = args.optString("commit_sha").trim().ifEmpty {
            state.blueprint.lastGoodCommitSha ?: sandbox.baseCommitSha
        }
        val rolledBack = workspaceManager.rollbackToCheckpoint(sandbox, targetSha)
        if (!rolledBack) return errorJson("ROLLBACK_FAILED", "回滚到 $targetSha 失败")
        syncUi(conversationId, "重构：${state.blueprint.title}", true, 1, "已回滚到绿灯检查点 ${targetSha.take(8)}")
        return okJson(JSONObject().put("action", "rollback_wave").put("rolled_back_to", targetSha))
    }

    private fun handlePrepareReview(
        args: JSONObject,
        store: RefactorStateStore,
        workspaceManager: RefactorWorkspaceManager,
        conversationId: String?,
        syncUi: (String?, String, Boolean, Int, String) -> Unit,
    ): AgentModelClient.ToolResult {
        val taskId = args.optString("task_id").trim()
        val state = store.load(taskId) ?: return errorJson("TASK_NOT_FOUND", "找不到重构任务：$taskId")
        val sandbox = resolveSandbox(state.blueprint) ?: return errorJson("SANDBOX_MISSING", "重构任务缺少有效沙盒路径")
        val diff = workspaceManager.diffSummary(sandbox, sandbox.baseCommitSha)
        val updated = state.blueprint.copy(phase = RefactorPhase.REVIEWING, revision = state.blueprint.revision + 1)
        store.save(updated, state.pinnedState)
        val reviewPrompt = RefactorReviewGate.buildReviewPrompt(
            blueprint = updated,
            diff = diff,
            verifySummary = "已完成 ${updated.waves.count { it.status == WaveStatus.COMPLETED }}/${updated.waves.size} 个波次校验。",
        )
        syncUi(conversationId, "重构：${updated.title}", true, updated.waves.size + 1, "独立对抗式代码审查中…")
        return okJson(
            JSONObject()
                .put("action", "prepare_review")
                .put("changed_files", JSONArray(diff.changedFiles))
                .put("diff_stat", diff.stat)
                .put("review_prompt", reviewPrompt),
        )
    }

    private fun handleRecordReview(
        args: JSONObject,
        store: RefactorStateStore,
        conversationId: String?,
        syncUi: (String?, String, Boolean, Int, String) -> Unit,
    ): AgentModelClient.ToolResult {
        val taskId = args.optString("task_id").trim()
        val rawReview = args.optString("review_output")
        val state = store.load(taskId) ?: return errorJson("TASK_NOT_FOUND", "找不到重构任务：$taskId")
        val verdict = RefactorReviewGate.parseReviewVerdict(rawReview)
        val nextPhase = if (verdict.approved) RefactorPhase.COMPLETED else RefactorPhase.EXECUTING_WAVES
        val updated = state.blueprint.copy(phase = nextPhase, revision = state.blueprint.revision + 1)
        store.save(updated, state.pinnedState)
        if (verdict.approved) {
            syncUi(conversationId, "重构：${updated.title}", false, updated.waves.size + 1, "重构已完成并通过独立审查")
        } else {
            syncUi(conversationId, "重构：${updated.title}", true, updated.waves.size + 1, "审查发现 ${verdict.blockingIssues.size} 项阻塞问题，修复中")
        }
        return okJson(
            JSONObject()
                .put("action", "record_review")
                .put("approved", verdict.approved)
                .put("summary", verdict.summary)
                .put("blocking_count", verdict.blockingIssues.size)
                .put("feedback", if (verdict.approved) "" else verdict.formatBlockingFeedback()),
        )
    }

    private fun handleCleanup(
        args: JSONObject,
        store: RefactorStateStore,
        workspaceManager: RefactorWorkspaceManager,
        conversationId: String?,
        syncUi: (String?, String, Boolean, Int, String) -> Unit,
    ): AgentModelClient.ToolResult {
        val taskId = args.optString("task_id").trim()
        val deleteBranch = args.optBoolean("delete_branch", false)
        val state = store.load(taskId) ?: return errorJson("TASK_NOT_FOUND", "找不到重构任务：$taskId")
        val sandbox = resolveSandbox(state.blueprint)
        val removed = sandbox?.let { workspaceManager.cleanupSandbox(it, deleteBranch = deleteBranch) } ?: false
        store.delete(taskId)
        syncUi(conversationId, "", false, 0, "")
        return okJson(JSONObject().put("action", "cleanup").put("task_id", taskId).put("sandbox_removed", removed))
    }

    private fun resolveSandbox(bp: RefactorBlueprint): RefactorWorkspaceManager.SandboxWorkspace? {
        val path = bp.sandboxPath ?: return null
        val branch = bp.sandboxBranch ?: return null
        return RefactorWorkspaceManager.SandboxWorkspace(
            taskId = bp.taskId,
            repoRoot = File(bp.repoRoot),
            worktreeDir = File(path),
            branchName = branch,
            baseCommitSha = bp.baseRef,
        )
    }

    private fun okJson(payload: JSONObject): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(payload.put("ok", true).put("tool", TOOL_NAME).toString())

    private fun errorJson(code: String, message: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", false)
                .put("tool", TOOL_NAME)
                .put("code", code)
                .put("message", message)
                .toString(),
        )
}
