package io.gatta.core.agent.refactor

import java.io.File
import java.util.concurrent.TimeUnit

internal data class RefactorCommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
) {
    val ok: Boolean get() = exitCode == 0 && !timedOut
    val combinedOutput: String
        get() = buildString {
            if (stdout.isNotBlank()) append(stdout.trimEnd())
            if (stderr.isNotBlank()) {
                if (isNotEmpty()) append('\n')
                append(stderr.trimEnd())
            }
        }
}

internal fun interface RefactorCommandRunner {
    fun run(workingDir: File, argv: List<String>, timeoutMs: Long): RefactorCommandResult
}

internal object ProcessRefactorCommandRunner : RefactorCommandRunner {
    private const val MAX_STREAM_CHARS = 512_000

    override fun run(workingDir: File, argv: List<String>, timeoutMs: Long): RefactorCommandResult {
        return try {
            val process = ProcessBuilder(argv)
                .directory(workingDir)
                .start()
            val stdoutBuf = StringBuilder()
            val stderrBuf = StringBuilder()
            val outThread = drainAsync(process.inputStream, stdoutBuf)
            val errThread = drainAsync(process.errorStream, stderrBuf)
            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                outThread.join(300)
                errThread.join(300)
                return RefactorCommandResult(-1, stdoutBuf.toString(), stderrBuf.toString(), timedOut = true)
            }
            outThread.join(1_000)
            errThread.join(1_000)
            RefactorCommandResult(process.exitValue(), stdoutBuf.toString(), stderrBuf.toString(), timedOut = false)
        } catch (error: Exception) {
            RefactorCommandResult(-1, "", error.message ?: error.javaClass.simpleName, timedOut = false)
        }
    }

    private fun drainAsync(stream: java.io.InputStream, target: StringBuilder): Thread =
        Thread {
            runCatching {
                stream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buf = CharArray(4096)
                    var total = 0
                    while (total < MAX_STREAM_CHARS) {
                        val read = reader.read(buf)
                        if (read <= 0) break
                        val take = minOf(read, MAX_STREAM_CHARS - total)
                        target.append(buf, 0, take)
                        total += take
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
}

/**
 * 重型代码库重构隔离沙盒管理器。
 *
 * 通过独立 Git Worktree + 专用分支承载长周期重构，彻底隔离用户主工作区；
 * 每个波次验证通过即自动打内部 Checkpoint Commit，失败时可在沙盒内直接 `reset --hard`
 * 回退到上一个绿灯提交，绝不在半成品上反复打补丁。
 */
internal class RefactorWorkspaceManager(
    private val runner: RefactorCommandRunner = ProcessRefactorCommandRunner,
    private val gitTimeoutMs: Long = 30_000L,
) {
    internal data class SandboxWorkspace(
        val taskId: String,
        val repoRoot: File,
        val worktreeDir: File,
        val branchName: String,
        val baseCommitSha: String,
    )

    internal data class CheckpointResult(
        val ok: Boolean,
        val commitSha: String,
        val noChanges: Boolean = false,
        val error: String = "",
    )

    internal data class DiffSummary(
        val stat: String,
        val diff: String,
        val truncated: Boolean,
        val changedFiles: List<String>,
    )

    fun createSandbox(
        repoRoot: File,
        taskId: String,
        baseRef: String = "HEAD",
    ): SandboxWorkspace {
        val safeId = sanitizeId(taskId)
        val baseShaResult = runner.run(repoRoot, listOf("git", "rev-parse", "--verify", baseRef), gitTimeoutMs)
        if (!baseShaResult.ok) {
            throw IllegalStateException("无法解析基准提交 $baseRef：${baseShaResult.combinedOutput}")
        }
        val baseSha = baseShaResult.stdout.trim()
        val branchName = "gatta/refactor-$safeId"
        val worktreeParent = File(repoRoot, ".gatta/worktrees")
        worktreeParent.mkdirs()
        val worktreeDir = File(worktreeParent, safeId)

        if (worktreeDir.exists()) {
            // 断点恢复场景：若对应 worktree 已存在且分支一致，直接复用。
            val existingBranch = runner.run(worktreeDir, listOf("git", "rev-parse", "--abbrev-ref", "HEAD"), gitTimeoutMs)
            if (existingBranch.ok && existingBranch.stdout.trim() == branchName) {
                return SandboxWorkspace(taskId, repoRoot, worktreeDir, branchName, baseSha)
            }
            throw IllegalStateException("沙盒目录已存在但分支不匹配：${worktreeDir.path}")
        }

        val addResult = runner.run(
            repoRoot,
            listOf("git", "worktree", "add", "-b", branchName, worktreeDir.absolutePath, baseSha),
            gitTimeoutMs,
        )
        if (!addResult.ok) {
            throw IllegalStateException("创建重构隔离 worktree 失败：${addResult.combinedOutput}")
        }
        return SandboxWorkspace(taskId, repoRoot, worktreeDir, branchName, baseSha)
    }

    fun checkpoint(sandbox: SandboxWorkspace, waveId: String, summary: String): CheckpointResult {
        val status = runner.run(sandbox.worktreeDir, listOf("git", "status", "--porcelain"), gitTimeoutMs)
        if (!status.ok) {
            return CheckpointResult(false, "", error = "检查沙盒状态失败：${status.combinedOutput}")
        }
        if (status.stdout.isBlank()) {
            val head = currentHead(sandbox) ?: sandbox.baseCommitSha
            return CheckpointResult(true, head, noChanges = true)
        }
        val add = runner.run(sandbox.worktreeDir, listOf("git", "add", "-A"), gitTimeoutMs)
        if (!add.ok) {
            return CheckpointResult(false, "", error = "暂存改动失败：${add.combinedOutput}")
        }
        val cleanSummary = summary.replace('\n', ' ').trim().take(120).ifEmpty { "wave completed" }
        val message = "[gatta-checkpoint][$waveId] $cleanSummary"
        val commit = runner.run(
            sandbox.worktreeDir,
            listOf("git", "commit", "-m", message, "--no-verify"),
            gitTimeoutMs,
        )
        if (!commit.ok) {
            return CheckpointResult(false, "", error = "创建检查点提交失败：${commit.combinedOutput}")
        }
        val sha = currentHead(sandbox) ?: return CheckpointResult(false, "", error = "无法读取检查点提交哈希")
        return CheckpointResult(true, sha, noChanges = false)
    }

    fun rollbackToCheckpoint(sandbox: SandboxWorkspace, commitSha: String): Boolean {
        val target = commitSha.trim()
        if (target.isEmpty()) return false
        val reset = runner.run(sandbox.worktreeDir, listOf("git", "reset", "--hard", target), gitTimeoutMs)
        if (!reset.ok) return false
        val clean = runner.run(sandbox.worktreeDir, listOf("git", "clean", "-fd"), gitTimeoutMs)
        return clean.ok
    }

    fun diffSummary(sandbox: SandboxWorkspace, baseRef: String = sandbox.baseCommitSha, maxDiffChars: Int = 24_000): DiffSummary {
        val namesRes = runner.run(sandbox.worktreeDir, listOf("git", "diff", "--name-only", baseRef), gitTimeoutMs)
        val changedFiles = if (namesRes.ok) {
            namesRes.stdout.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        } else emptyList()
        val statRes = runner.run(sandbox.worktreeDir, listOf("git", "diff", "--stat", baseRef), gitTimeoutMs)
        val diffRes = runner.run(sandbox.worktreeDir, listOf("git", "diff", baseRef), gitTimeoutMs)
        val rawDiff = if (diffRes.ok) diffRes.stdout else diffRes.combinedOutput
        val truncated = rawDiff.length > maxDiffChars
        val boundedDiff = if (truncated) rawDiff.take(maxDiffChars) + "\n... [diff truncated]" else rawDiff
        return DiffSummary(
            stat = statRes.stdout.trim(),
            diff = boundedDiff,
            truncated = truncated,
            changedFiles = changedFiles,
        )
    }

    fun cleanupSandbox(sandbox: SandboxWorkspace, deleteBranch: Boolean = false): Boolean {
        val removed = runner.run(
            sandbox.repoRoot,
            listOf("git", "worktree", "remove", "--force", sandbox.worktreeDir.absolutePath),
            gitTimeoutMs,
        ).ok
        if (deleteBranch) {
            runner.run(sandbox.repoRoot, listOf("git", "branch", "-D", sandbox.branchName), gitTimeoutMs)
        }
        return removed
    }

    fun currentHead(sandbox: SandboxWorkspace): String? {
        val res = runner.run(sandbox.worktreeDir, listOf("git", "rev-parse", "HEAD"), gitTimeoutMs)
        return if (res.ok) res.stdout.trim().takeIf(String::isNotEmpty) else null
    }

    private fun sanitizeId(raw: String): String =
        raw.trim().lowercase().replace(Regex("[^a-z0-9._-]"), "-").take(48).ifEmpty { "task" }
}
