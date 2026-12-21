package io.gatta.core.agent.refactor

import io.gatta.core.agent.model.PinnedWorkingState
import java.io.File

/**
 * 持久化分波次重构执行引擎（Deep Async Forge 核心编排器）。
 *
 * 完整串联：
 * 1. Git Worktree 沙盒隔离与断点续跑（[RefactorWorkspaceManager] + [RefactorStateStore]）；
 * 2. 拓扑波次 + 每波次全新上下文（Fresh Context per Wave）；
 * 3. 编译/单测确定性门控 + 精准错误降噪重试 + 失败自动回滚到上个绿灯 Checkpoint（[RefactorVerifyGate]）；
 * 4. 全部波次跑绿后的独立对抗式 Code Review + 阻塞项打回重修闭环（[RefactorReviewGate]）。
 */
internal class RefactorWaveRunner(
    private val workspaceManager: RefactorWorkspaceManager,
    private val verifyGate: RefactorVerifyGate,
    private val stateStore: RefactorStateStore,
    private val maxAttemptsPerWave: Int = 3,
    private val maxReviewCycles: Int = 2,
) {
    internal data class WaveExecutionResult(
        val summary: String,
        val modifiedFiles: List<String> = emptyList(),
        val verifiedFacts: List<String> = emptyList(),
        val deadEnds: List<String> = emptyList(),
    )

    internal fun interface WaveExecutor {
        fun executeWave(sandboxDir: File, wave: RefactorWave, freshPrompt: String): WaveExecutionResult
    }

    internal fun interface ReviewExecutor {
        fun reviewDiff(reviewPrompt: String): String
    }

    internal data class RunResult(
        val succeeded: Boolean,
        val blueprint: RefactorBlueprint,
        val pinnedState: PinnedWorkingState,
        val sandbox: RefactorWorkspaceManager.SandboxWorkspace?,
        val diffSummary: RefactorWorkspaceManager.DiffSummary? = null,
        val reviewVerdict: RefactorReviewGate.ReviewVerdict? = null,
        val failureReason: String = "",
    )

    fun runOrResume(
        initialBlueprint: RefactorBlueprint,
        waveExecutor: WaveExecutor,
        reviewExecutor: ReviewExecutor? = null,
        finalVerifyCommand: List<String> = emptyList(),
        onPhaseChanged: (RefactorPhase, String) -> Unit = { _, _ -> },
    ): RunResult {
        val loaded = stateStore.load(initialBlueprint.taskId)
        var blueprint = loaded?.blueprint ?: initialBlueprint
        val pinnedState = loaded?.pinnedState ?: PinnedWorkingState(blueprint.goal).also { state ->
            blueprint.contracts.forEach { c ->
                state.recordContractNote("${c.symbol}: ${c.beforeSignature} -> ${c.afterSignature}")
            }
        }
        blueprint.validateAcyclic()

        val repoRoot = File(blueprint.repoRoot)
        val sandbox = workspaceManager.createSandbox(repoRoot, blueprint.taskId, blueprint.baseRef)
        val lastGoodSha = blueprint.lastGoodCommitSha ?: sandbox.baseCommitSha
        blueprint = blueprint.copy(
            phase = RefactorPhase.EXECUTING_WAVES,
            sandboxPath = sandbox.worktreeDir.absolutePath,
            sandboxBranch = sandbox.branchName,
            lastGoodCommitSha = lastGoodSha,
        )
        stateStore.save(blueprint, pinnedState)
        onPhaseChanged(RefactorPhase.EXECUTING_WAVES, "已就绪隔离沙盒：${sandbox.branchName}")

        // 1. 按依赖拓扑依次执行未完成波次，每个波次启全新干净上下文。
        while (true) {
            val wave = blueprint.nextRunnableWave() ?: break
            val waveOutcome = runSingleWave(sandbox, blueprint, pinnedState, wave, waveExecutor)
            blueprint = waveOutcome.first
            stateStore.save(blueprint, pinnedState)
            if (!waveOutcome.second) {
                blueprint = blueprint.copy(phase = RefactorPhase.FAILED, revision = blueprint.revision + 1)
                stateStore.save(blueprint, pinnedState)
                onPhaseChanged(RefactorPhase.FAILED, "波次 [${wave.id}] 验证失败并已回滚")
                return RunResult(
                    succeeded = false,
                    blueprint = blueprint,
                    pinnedState = pinnedState,
                    sandbox = sandbox,
                    failureReason = "波次 [${wave.id}] ${wave.title} 在 $maxAttemptsPerWave 次尝试后仍未通过验证，已自动回滚到最近绿灯检查点。",
                )
            }
        }

        if (!blueprint.allWavesCompleted()) {
            blueprint = blueprint.copy(phase = RefactorPhase.FAILED, revision = blueprint.revision + 1)
            stateStore.save(blueprint, pinnedState)
            return RunResult(
                succeeded = false,
                blueprint = blueprint,
                pinnedState = pinnedState,
                sandbox = sandbox,
                failureReason = "存在未完成但无法调度的重构波次（可能因前置依赖失败）。",
            )
        }

        // 2. 全量终验（如配置了跨模块总测命令）。
        var finalVerifyReport = "各波次验证均已通过。"
        if (finalVerifyCommand.isNotEmpty()) {
            val finalVerify = verifyGate.verify(sandbox.worktreeDir, finalVerifyCommand)
            finalVerifyReport = finalVerify.compactReport
            if (!finalVerify.passed) {
                blueprint = blueprint.copy(phase = RefactorPhase.FAILED, revision = blueprint.revision + 1)
                stateStore.save(blueprint, pinnedState)
                return RunResult(
                    succeeded = false,
                    blueprint = blueprint,
                    pinnedState = pinnedState,
                    sandbox = sandbox,
                    diffSummary = workspaceManager.diffSummary(sandbox, sandbox.baseCommitSha),
                    failureReason = "全量终验未通过：\n${finalVerify.compactReport}",
                )
            }
        }

        // 3. 独立对抗式 Code Review + 阻塞项打回重修闭环。
        var diff = workspaceManager.diffSummary(sandbox, sandbox.baseCommitSha)
        var lastVerdict: RefactorReviewGate.ReviewVerdict? = null
        if (reviewExecutor != null) {
            blueprint = blueprint.copy(phase = RefactorPhase.REVIEWING, revision = blueprint.revision + 1)
            stateStore.save(blueprint, pinnedState)
            onPhaseChanged(RefactorPhase.REVIEWING, "正在进行独立对抗式代码审查")

            for (cycle in 1..maxReviewCycles) {
                val reviewPrompt = RefactorReviewGate.buildReviewPrompt(blueprint, diff, finalVerifyReport)
                val rawReview = reviewExecutor.reviewDiff(reviewPrompt)
                val verdict = RefactorReviewGate.parseReviewVerdict(rawReview)
                lastVerdict = verdict
                if (verdict.approved) break

                if (cycle == maxReviewCycles) {
                    blueprint = blueprint.copy(phase = RefactorPhase.FAILED, revision = blueprint.revision + 1)
                    stateStore.save(blueprint, pinnedState)
                    return RunResult(
                        succeeded = false,
                        blueprint = blueprint,
                        pinnedState = pinnedState,
                        sandbox = sandbox,
                        diffSummary = diff,
                        reviewVerdict = verdict,
                        failureReason = "独立代码审查在 $maxReviewCycles 轮后仍有阻塞项：\n${verdict.formatBlockingFeedback()}",
                    )
                }

                // 针对 Reviewer 提出的阻塞项发起定向修复波次 + 重新校验。
                val fixWave = RefactorWave(
                    id = "review-fix-$cycle",
                    title = "修复独立审查阻塞项（第 $cycle 轮）",
                    objective = verdict.formatBlockingFeedback(),
                    targetFiles = verdict.blockingIssues.mapNotNull { it.file.takeIf(String::isNotBlank) }.distinct(),
                    verifyCommand = finalVerifyCommand,
                )
                val fixPrompt = blueprint.buildFreshWavePrompt(fixWave, pinnedState)
                val fixRes = waveExecutor.executeWave(sandbox.worktreeDir, fixWave, fixPrompt)
                recordExecutionIntoPinnedState(pinnedState, fixRes)

                val reverifyCmd = finalVerifyCommand.ifEmpty {
                    blueprint.waves.lastOrNull { it.verifyCommand.isNotEmpty() }?.verifyCommand.orEmpty()
                }
                val reverify = verifyGate.verify(sandbox.worktreeDir, reverifyCmd)
                finalVerifyReport = reverify.compactReport
                if (!reverify.passed) {
                    val rollbackSha = blueprint.lastGoodCommitSha ?: sandbox.baseCommitSha
                    workspaceManager.rollbackToCheckpoint(sandbox, rollbackSha)
                    blueprint = blueprint.copy(phase = RefactorPhase.FAILED, revision = blueprint.revision + 1)
                    stateStore.save(blueprint, pinnedState)
                    return RunResult(
                        succeeded = false,
                        blueprint = blueprint,
                        pinnedState = pinnedState,
                        sandbox = sandbox,
                        diffSummary = workspaceManager.diffSummary(sandbox, sandbox.baseCommitSha),
                        reviewVerdict = verdict,
                        failureReason = "审查修复后校验失败，已回滚到检查点：\n${reverify.compactReport}",
                    )
                }
                val ckpt = workspaceManager.checkpoint(sandbox, fixWave.id, fixRes.summary.ifBlank { "review fix $cycle" })
                if (ckpt.ok && ckpt.commitSha.isNotBlank()) {
                    blueprint = blueprint.copy(lastGoodCommitSha = ckpt.commitSha, revision = blueprint.revision + 1)
                    stateStore.save(blueprint, pinnedState)
                }
                diff = workspaceManager.diffSummary(sandbox, sandbox.baseCommitSha)
            }
        }

        blueprint = blueprint.copy(phase = RefactorPhase.COMPLETED, revision = blueprint.revision + 1)
        stateStore.save(blueprint, pinnedState)
        onPhaseChanged(RefactorPhase.COMPLETED, "全部波次与质量门控已通过")
        return RunResult(
            succeeded = true,
            blueprint = blueprint,
            pinnedState = pinnedState,
            sandbox = sandbox,
            diffSummary = diff,
            reviewVerdict = lastVerdict,
        )
    }

    private fun runSingleWave(
        sandbox: RefactorWorkspaceManager.SandboxWorkspace,
        initialBlueprint: RefactorBlueprint,
        pinnedState: PinnedWorkingState,
        wave: RefactorWave,
        waveExecutor: WaveExecutor,
    ): Pair<RefactorBlueprint, Boolean> {
        var blueprint = initialBlueprint.withUpdatedWave(wave.copy(status = WaveStatus.RUNNING))
        stateStore.save(blueprint, pinnedState)
        var lastDiagnostics = ""
        var lastSummary = ""
        val rollbackTarget = blueprint.lastGoodCommitSha ?: sandbox.baseCommitSha

        for (attempt in 1..maxAttemptsPerWave) {
            val currentWave = wave.copy(status = WaveStatus.RUNNING, attempts = attempt, lastError = lastDiagnostics)
            val freshPrompt = blueprint.buildFreshWavePrompt(currentWave, pinnedState, lastDiagnostics)
            val execResult = waveExecutor.executeWave(sandbox.worktreeDir, currentWave, freshPrompt)
            lastSummary = execResult.summary
            recordExecutionIntoPinnedState(pinnedState, execResult)

            val verification = verifyGate.verify(sandbox.worktreeDir, wave.verifyCommand)
            if (verification.passed) {
                val ckpt = workspaceManager.checkpoint(
                    sandbox = sandbox,
                    waveId = wave.id,
                    summary = execResult.summary.ifBlank { wave.title },
                )
                if (!ckpt.ok) {
                    lastDiagnostics = ckpt.error
                    continue
                }
                pinnedState.recordVerifiedFact("波次 [${wave.id}] 已通过验证并打检查点 ${ckpt.commitSha.take(8)}")
                val completedWave = currentWave.copy(
                    status = WaveStatus.COMPLETED,
                    checkpointSha = ckpt.commitSha,
                    summary = lastSummary,
                    lastError = "",
                )
                blueprint = blueprint
                    .withUpdatedWave(completedWave)
                    .copy(lastGoodCommitSha = ckpt.commitSha)
                return blueprint to true
            }

            lastDiagnostics = verification.compactReport
            pinnedState.recordDeadEnd("波次 [${wave.id}] 第 $attempt 次尝试失败：${verification.diagnostics.firstOrNull()?.format() ?: "verify_failed"}")
        }

        // 重试用尽：自动回滚到上个绿灯检查点，保证沙盒绝不带着残缺代码继续污染。
        workspaceManager.rollbackToCheckpoint(sandbox, rollbackTarget)
        val failedWave = wave.copy(
            status = WaveStatus.FAILED,
            attempts = maxAttemptsPerWave,
            summary = lastSummary,
            lastError = lastDiagnostics,
        )
        return blueprint.withUpdatedWave(failedWave) to false
    }

    private fun recordExecutionIntoPinnedState(
        pinnedState: PinnedWorkingState,
        result: WaveExecutionResult,
    ) {
        result.modifiedFiles.forEach { pinnedState.recordModifiedFile(it) }
        result.verifiedFacts.forEach { pinnedState.recordVerifiedFact(it) }
        result.deadEnds.forEach { pinnedState.recordDeadEnd(it) }
    }
}
