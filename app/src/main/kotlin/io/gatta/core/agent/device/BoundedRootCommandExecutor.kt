package io.gatta.core.agent.device

import io.gatta.core.agent.privilege.PrivilegeProfileStore
import io.gatta.core.agent.privilege.PrivilegeTier
import io.gatta.core.agent.privilege.ShizukuBridge
import io.gatta.core.agent.shizuku.SelfShizukuController
import io.gatta.core.core.AgentLogger
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 只执行 Gatta 内部构造的固定 Root 命令。调用方不得把模型参数直接拼成脚本。
 *
 * 输出在读取时即截断，但仍持续排空管道，避免子进程因缓冲区写满而挂起。
 */
/**
 * root 通道是否可用——两套状态在这里收敛。
 *
 * 框架里同时存在两个「有没有 root」的来源：
 * - [RootAccess]：App 进程自己发起的探测，带自动授权与拒后冷却，决定是否弹面具。
 * - [PrivilegeProfileStore]：工具执行前用的完整画像，由 [PrivilegeProber] 采集。
 *
 * 两者会分裂，而且分裂是常态而不是例外：
 * PrivilegeProber 通过 `ProcessBuilder("su", "-c", "id -u")` 独立跑 su，
 * 成功了就记 `suGranted = true`，但它**不知道 RootAccess 的存在**；
 * RootAccess 也不会因为外部探测而更新自己的状态。
 *
 * [实测 2026-11-20] 本机在面具里拒掉授权、再放回来之后：
 * - PrivilegeProber 探测成功 → profile 报 `root_persist`
 * - RootAccess 还停在 DENIED（`last_granted=false`，prefs 未更新）
 * - 执行器默认判据读 RootAccess → 认为没 root → 改走 Shizuku 通道
 * - Shizuku 已停 → `ROOT_REQUIRED`
 * 结果就是「探测说能，执行说不能」。
 *
 * 判据顺序有讲究：
 * 1. 演练期间无条件 false —— [RootAccess.withSimulatedUnavailable] 是唯一能让开发机
 *    走到无 root 分支的开关，不能被 profile 绕过，否则降级演练整个失效。
 * 2. RootAccess 说 granted 就信它 —— 它代表面具真的放行了这一步。
 * 3. 否则信 profile —— 它代表实测能跑通 su，即便 RootAccess 还没追上。
 */
internal fun rootChannelAvailable(): Boolean {
    if (RootAccess.isSimulatingUnavailable) return false
    if (RootAccess.isGranted) return true
    // 自有通道：开关打开且实测 uid=0 时，等价于 root 通道可用；uid=2000 只算 shell，不抬这一档。
    if (SelfShizukuController.currentUid() == 0) return true
    return PrivilegeProfileStore.current.tier.atLeast(PrivilegeTier.ROOT_TEMP)
}

/**
 * 特权命令的两条通道。
 *
 * 用枚举而不是布尔，是因为两条路能做的事不一样：root 能写块设备、
 * 能切 SELinux 域；shell 只能改设置、读 dumpsys、跑 pm。
 * 上层拿到的是同一个 [BoundedRootCommandExecutor.Result]，
 * 差异只体现在身份校验与失败码上。
 *
 * 刻意不带 expectedUid 参数：Shizuku 的身份在运行时会变
 * （ADB 模式 2000 / root 模式 0），把 uid 固化进枚举成员，
 * 就等于把「用哪种身份」写死在编译期。
 */
internal enum class PrivilegedChannel {
    ROOT,
    SHIZUKU,
    ;

    fun start(script: String): Process = when (this) {
        ROOT -> ProcessBuilder("su", "-c", script).redirectErrorStream(false).start()
        SHIZUKU -> ShizukuBridge.newProcess(arrayOf("sh", "-c", script))
    }
}

/**
 * 「这条通道该用哪个身份」——纯函数，可单测。
 *
 * 抽出来的理由只有一条：这段判断原先埋在 execute() 里，先声明后赋值、
 * 依赖 ShizukuBridge.status() 的实时结果，除了真机没有别的验法。
 * 而它恰好是缺陷 2 的现场：expectedUid 写死 2000 时，
 * Shizuku root 模式（uid 0）的每条命令都会在 envelope 那一步 exit 77，
 * 上层看到的是「授权被撤销」，通道其实是通的。
 *
 * 现在只看入参，不看全局状态；Shizuku uid=0 与 uid=2000 两种分支各有断言。
 */
internal object PrivilegedChannelPolicy {
    const val ROOT_UID: Int = 0

    sealed interface Decision {
        /** 通道已定，身份已定，可以执行。 */
        data class Run(val channel: PrivilegedChannel, val expectedUid: Int) : Decision

        /** 通道不可用；[code] 是给上层的失败码。 */
        data class Fail(val code: String) : Decision
    }

    /**
     * root 优先，其次 Shizuku 借到的身份。
     *
     * 身份不符不能伪报成「授权被撤销」：binder 死或未授权回 ROOT_REQUIRED，
     * 已授权但借到的 uid 既不是 0 也不是 2000 回 SHIZUKU_UNAVAILABLE。
     */
    fun select(
        rootAvailable: Boolean,
        allowRoot: Boolean,
        binderAlive: Boolean,
        permissionGranted: Boolean,
        uid: Int,
    ): Decision {
        if (rootAvailable && allowRoot) return Decision.Run(PrivilegedChannel.ROOT, ROOT_UID)
        if (!binderAlive || !permissionGranted) return Decision.Fail("ROOT_REQUIRED")
        if (uid != ROOT_UID && uid != ShizukuBridge.SHELL_UID) {
            return Decision.Fail("SHIZUKU_UNAVAILABLE")
        }
        return Decision.Run(PrivilegedChannel.SHIZUKU, uid)
    }
}

// __P02_CHANNEL_POLICY__


internal class BoundedRootCommandExecutor(
    private val logger: AgentLogger,
    private val rootAvailable: () -> Boolean = { rootChannelAvailable() },
) : AutoCloseable {
    private val activeProcesses = ConcurrentHashMap.newKeySet<Process>()
    private val closed = AtomicBoolean(false)

    fun execute(
        command: String,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MS,
        maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES,
        input: ByteArray? = null,
        allowRoot: Boolean = true,
    ): Result {
        if (input != null && input.size > 128 * 1024) return Result.failed("ROOT_INPUT_LIMIT")
        if (closed.get()) return Result.failed("ROOT_EXECUTOR_CLOSED")
        // 通道选择：root 优先，其次 Shizuku 借到的身份，都没有才拒绝。
        // [实测 2026-11-20] 只用 root 判据时，没 root 的设备上这个执行器对
        // 全部 REQUIRED 工具一律返回 ROOT_REQUIRED，即使 Shizuku 已装好并授权。
        //
        // Shizuku 有两种身份：ADB 模式借 uid 2000，root 模式借 uid 0。
        // 期望 uid 必须取当场实测值。写死 2000 时，root 模式的每条命令都会在
        // envelope 那一步 exit 77，上层看到的是 SHELL_DENIED「授权被撕销」，
        // 而通道其实是通的——本机 root 模式实测 uid=0，就是这个现场。
        if (rootAvailable() && allowRoot) {
            val rootAttempt = runOnChannel(
                PrivilegedChannel.ROOT,
                PrivilegedChannelPolicy.ROOT_UID,
                command,
                timeoutMillis,
                maxOutputBytes,
                input,
            )
            // root 被拒、但 Shizuku 还有身份：改走它再跑一次，而不是把一个本来
            // 能做的 SHELL 档命令也一起判死。
            // [实测 2026-11-21] su 授权被撕、Shizuku 借 uid 2000 时，get_logcat 这种
            // 只需要 shell 的命令会先选 root 通道、被拒、带著 ROOT_REQUIRED 返回，
            // 而它本该能成——两个通道的存在意义就是这种时候还有一条路。
            if (rootAttempt.errorCode == "ROOT_REQUIRED") {
                val fallback = ShizukuBridge.status()
                if (fallback.usable) {
                    // 递归一次，allowRoot=false 把 root 通道锁死，不会循环。
                    return execute(
                        command = command,
                        timeoutMillis = timeoutMillis,
                        maxOutputBytes = maxOutputBytes,
                        input = input,
                        allowRoot = false,
                    )
                }
            }
            return rootAttempt
        }
        val status = ShizukuBridge.status()
        return when (
            val decision = PrivilegedChannelPolicy.select(
                rootAvailable = false,
                allowRoot = false,
                binderAlive = status.binderAlive,
                permissionGranted = status.permissionGranted,
                uid = status.uid,
            )
        ) {
            is PrivilegedChannelPolicy.Decision.Fail -> Result.failed(decision.code)
            is PrivilegedChannelPolicy.Decision.Run -> runOnChannel(
                decision.channel,
                decision.expectedUid,
                command,
                timeoutMillis,
                maxOutputBytes,
                input,
            )
        }
    }

    /** 在指定通道上跑一条命令。通道已定，这里只管执行、读输出与判定拒绝。 */
    private fun runOnChannel(
        channel: PrivilegedChannel,
        expectedUid: Int,
        command: String,
        timeoutMillis: Long,
        maxOutputBytes: Int,
        input: ByteArray?,
    ): Result {
        val envelope = RootCommandEnvelope(command, expectedUid)
        val process = runCatching { channel.start(envelope.script) }.getOrElse {
            return Result.failed(if (channel == PrivilegedChannel.ROOT) "ROOT_UNAVAILABLE" else "SHIZUKU_UNAVAILABLE")
        }
        if (!activeProcesses.add(process) || closed.get()) {
            terminate(process)
            return Result.failed("ROOT_EXECUTOR_CLOSED")
        }

        val ioPool = Executors.newFixedThreadPool(if (input == null) 2 else 3)
        return try {
            val stdoutFuture = ioPool.submit<BoundedOutput> {
                process.inputStream.use { it.readBounded(maxOutputBytes) }
            }
            val stderrFuture = ioPool.submit<BoundedOutput> {
                process.errorStream.use {
                    it.readBounded(maxOutputBytes.coerceIn(1, MAX_MAX_OUTPUT_BYTES) + envelope.markerBytes)
                }
            }
            // 正文从 stdin 传递，避免进入 su/app_process 的进程参数。
            val inputFuture = if (input == null) {
                process.outputStream.close()
                null
            } else ioPool.submit { process.outputStream.use { it.write(input) } }
            val completed = runCatching {
                process.waitFor(timeoutMillis.coerceIn(500L, MAX_TIMEOUT_MS), TimeUnit.MILLISECONDS)
            }.getOrDefault(false)
            if (!completed) {
                terminate(process)
            }
            val stdoutRead = runCatching { stdoutFuture.get(IO_JOIN_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
            val stdout = stdoutRead ?: BoundedOutput.EMPTY
            val stderrRead = runCatching { stderrFuture.get(IO_JOIN_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
            val stderr = stderrRead ?: BoundedOutput.EMPTY
            val rootOutput = envelope.inspect(stderr.text)
            val inputWritten = inputFuture == null || runCatching { inputFuture.get(IO_JOIN_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.isSuccess
            if (stderrRead != null && rootOutput.denied(completed)) {
                // 执行层被拒说明缓存里的档位已经过时了。
                // 只标 RootAccess 不够：工具的前置判据读的是 PrivilegeProfileStore，
                // 那里还留着「能达到」的旧结论，下一次调用照样放行、照样失败。
                // [实测 2026-11-20] 本机 su 被拒后返回 ROOT_REQUIRED，
                // 前缀判据全程放行，直到缓存自然过期。
                PrivilegeProfileStore.markDegraded()
                // 只有 root 通道的「拒绝」才代表 su 授权被撕销。
                // Shizuku 通道下 exit 77 是身份不符（例如用户撕销了 Shizuku 授权），
                // 此时去 markDenied 会把 root 状态一起标脏，下次探测白跑一轮。
                if (channel == PrivilegedChannel.ROOT) {
                    RootAccess.markDenied()
                    logger.warn("Agent root access outcome=denied code=ROOT_REQUIRED")
                } else {
                    logger.warn("Agent shell access outcome=denied channel=shizuku code=SHELL_DENIED")
                }
                return Result.failed(if (channel == PrivilegedChannel.ROOT) "ROOT_REQUIRED" else "SHELL_DENIED")
            }
            Result(
                exitCode = if (completed) runCatching { process.exitValue() }.getOrDefault(-1) else -2,
                stdout = stdout.text,
                stderr = rootOutput.stderr,
                timedOut = !completed,
                truncated = stdout.truncated || stderr.truncated,
                errorCode = when {
                    !inputWritten -> "ROOT_INPUT_FAILED"
                    stdoutRead == null || stderrRead == null -> "ROOT_OUTPUT_FAILED"
                    else -> ""
                },
            )
        } finally {
            activeProcesses.remove(process)
            terminate(process)
            ioPool.shutdownNow()
        }.also { result ->
            logger.debug {
                "Agent root command outcome=${if (result.ok) "completed" else "failed"} " +
                    "exit=${result.exitCode} timeout=${result.timedOut} " +
                    "output_chars=${result.stdout.length + result.stderr.length} " +
                    "truncated=${result.truncated}"
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        activeProcesses.toList().forEach(::terminate)
        activeProcesses.clear()
    }

    private fun terminate(process: Process) {
        if (process.isAlive) {
            runCatching { process.destroy() }
            runCatching { process.waitFor(250L, TimeUnit.MILLISECONDS) }
        }
        if (process.isAlive) runCatching { process.destroyForcibly() }
        runCatching { process.outputStream.close() }
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
    }

    private fun InputStream.readBounded(maxBytes: Int): BoundedOutput {
        val limit = maxBytes.coerceIn(1, MAX_MAX_OUTPUT_BYTES)
        val collected = ByteArrayOutputStream(limit.coerceAtMost(32 * 1024))
        val buffer = ByteArray(8 * 1024)
        var truncated = false
        while (true) {
            val read = read(buffer)
            if (read < 0) break
            val remaining = limit - collected.size()
            if (remaining > 0) collected.write(buffer, 0, read.coerceAtMost(remaining))
            if (read > remaining) truncated = true
        }
        return BoundedOutput(
            text = collected.toString(StandardCharsets.UTF_8.name()),
            truncated = truncated,
        )
    }

    data class Result(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val timedOut: Boolean,
        val truncated: Boolean,
        val errorCode: String = "",
    ) {
        val ok: Boolean get() = exitCode == 0 && !timedOut && errorCode.isBlank()

        companion object {
            fun failed(code: String): Result = Result(
                exitCode = -1,
                stdout = "",
                stderr = "",
                timedOut = false,
                truncated = false,
                errorCode = code,
            )
        }
    }

    private data class BoundedOutput(
        val text: String,
        val truncated: Boolean,
    ) {
        companion object {
            val EMPTY = BoundedOutput("", truncated = false)
        }
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 8_000L
        const val MAX_TIMEOUT_MS = 30_000L
        const val DEFAULT_MAX_OUTPUT_BYTES = 256 * 1024
        const val MAX_MAX_OUTPUT_BYTES = 2 * 1024 * 1024
        const val IO_JOIN_TIMEOUT_MS = 2_000L
    }
}
