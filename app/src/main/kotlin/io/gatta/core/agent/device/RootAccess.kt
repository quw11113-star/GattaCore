package io.gatta.core.agent.device

import android.content.Context
import android.content.SharedPreferences
import io.gatta.core.core.AndroidAgentLogger
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

internal enum class RootAccessStatus { UNKNOWN, UNAVAILABLE, NOT_GRANTED, GRANTED, DENIED, TIMED_OUT }

internal data class RootAccessState(
    val status: RootAccessStatus = RootAccessStatus.UNKNOWN,
    val suPresent: Boolean = false,
    val isChecking: Boolean = false,
) {
    val isGranted: Boolean get() = status == RootAccessStatus.GRANTED
}

/** Root 探测归 App 进程所有；读取能力不会执行 su 或弹出授权。 */
internal object RootAccess {
    private const val PREFERENCES = "gatta_root_access"
    private const val AUTOMATIC_REQUEST_ATTEMPTED = "automatic_request_attempted"
    private const val LAST_GRANTED = "last_granted"
    private const val LAST_ATTEMPT_AT = "last_attempt_at"

    /**
     * 自动探测被拒之后的冷却时长。
     *
     * [实测 2026-11-20] 只有 `attempted` 一个标记时，用户在面具里拒绝过一次，
     * 之后就算把授权放回来，`shouldRequestRoot(false, true, false)` 也永远为 false，
     * 状态卡死在 DENIED，所有 REQUIRED 工具跟着全挂，只有重启进程手动清标记才能恢复。
     * 加时间戳后最多等一个冷却期，就会再实测一次。
     */
    private const val RETRY_COOLDOWN_MILLIS = 5 * 60 * 1000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow(RootAccessState())
    val state: StateFlow<RootAccessState> = mutableState.asStateFlow()

    /**
     * 降级演练计数。大于 0 时 [isGranted] 强制返回 false，模拟「这台机器没有 root」。
     *
     * 用途只有一个：真机有 root 时，验证无 root 分支到底会不会崩。
     * 没有这个开关，`SHELL` / `NONE` 两档的执行路径在开发机上永远走不到。
     *
     * 安全约束（必须全部满足，缺一条就会把用户锁在无 root 状态里）：
     * 1. 只在内存里，不落盘、不改 su、不碰 Magisk。
     * 2. 必须由 try/finally 成对使用，见 [withSimulatedUnavailable]。
     * 3. 有硬超时：超过 [SIMULATION_MAX_MILLIS] 自动失效，防止调用方异常退出后一直降级。
     */
    private val simulationDepth = java.util.concurrent.atomic.AtomicInteger(0)
    private val simulationStartedAt = java.util.concurrent.atomic.AtomicLong(0L)

    private fun simulationActive(): Boolean {
        if (simulationDepth.get() <= 0) return false
        val startedAt = simulationStartedAt.get()
        if (startedAt > 0 && System.currentTimeMillis() - startedAt > SIMULATION_MAX_MILLIS) {
            // 兜底：任何情况下都不允许长时间的假降级。
            simulationDepth.set(0)
            simulationStartedAt.set(0L)
            return false
        }
        return true
    }

    /** 在「假装没有 root」的语义下执行 [block]，结束后一定恢复。 */
    fun <T> withSimulatedUnavailable(block: () -> T): T {
        if (simulationDepth.getAndIncrement() == 0) {
            simulationStartedAt.set(System.currentTimeMillis())
        }
        try {
            return block()
        } finally {
            if (simulationDepth.decrementAndGet() <= 0) {
                simulationDepth.set(0)
                simulationStartedAt.set(0L)
            }
        }
    }

    /** 当前是否处于降级演练中，供界面与日志显示。 */
    val isSimulatingUnavailable: Boolean get() = simulationActive()

    val isGranted: Boolean get() = !simulationActive() && mutableState.value.isGranted
    private var preferences: SharedPreferences? = null
    private var probeJob: Job? = null

    fun initialize(context: Context) {
        synchronized(this) {
            if (preferences != null) return
            preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        }
        refresh(context)
    }

    /** 首次发现 su 时请求一次；拒绝后只有显式 request 才会再次申请。 */
    fun refresh(context: Context): Job = startProbe(context, explicit = false)

    fun request(context: Context): Job = startProbe(context, explicit = true)

    /** 仅由执行器确认 su 拒绝后调用；普通命令失败不代表授权被撤销。 */
    fun markDenied() {
        preferences?.edit()?.putBoolean(LAST_GRANTED, false)?.apply()
        mutableState.value = mutableState.value.copy(status = RootAccessStatus.DENIED)
    }

    private fun startProbe(context: Context, explicit: Boolean): Job = synchronized(this) {
        probeJob?.takeIf { it.isActive }?.let { return@synchronized it }
        val prefs = preferences ?: context.applicationContext
            .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .also { preferences = it }
        mutableState.value = mutableState.value.copy(isChecking = true)
        scope.launch {
            try {
                val present = suExists()
                if (!present && !explicit) {
                    mutableState.value = RootAccessState(RootAccessStatus.UNAVAILABLE)
                    return@launch
                }
                val attempted = prefs.getBoolean(AUTOMATIC_REQUEST_ATTEMPTED, false)
                val wasGranted = prefs.getBoolean(LAST_GRANTED, false)
                val lastAttemptAt = prefs.getLong(LAST_ATTEMPT_AT, 0L)
                val cooledDown = lastAttemptAt <= 0L ||
                    System.currentTimeMillis() - lastAttemptAt >= RETRY_COOLDOWN_MILLIS
                if (!shouldRequestRoot(explicit, attempted, wasGranted, cooledDown)) {
                    mutableState.value = mutableState.value.copy(
                        status = if (mutableState.value.status == RootAccessStatus.UNKNOWN) {
                            RootAccessStatus.NOT_GRANTED
                        } else {
                            mutableState.value.status
                        },
                        suPresent = true,
                    )
                    return@launch
                }
                // 先记住尝试，进程在授权弹窗期间退出也不会在下次启动再次打扰用户。
                // 时间戳与标记必须同一次 commit 落盘，否则冷却判断会漏掉这一轮。
                val stamped = prefs.edit()
                    .putBoolean(AUTOMATIC_REQUEST_ATTEMPTED, true)
                    .putLong(LAST_ATTEMPT_AT, System.currentTimeMillis())
                    .commit()
                if (!stamped) {
                    mutableState.value = RootAccessState(RootAccessStatus.NOT_GRANTED, suPresent = true)
                    AndroidAgentLogger.warn("Root access probe outcome=preferences_unavailable")
                    return@launch
                }
                val result = runInterruptible {
                    BoundedRootCommandExecutor(AndroidAgentLogger, rootAvailable = { true }).use {
                        it.execute("id -u", timeoutMillis = 30_000L, maxOutputBytes = 256)
                    }
                }
                val granted = result.ok && result.stdout.trim() == "0"
                prefs.edit().putBoolean(LAST_GRANTED, granted).apply()
                mutableState.value = RootAccessState(
                    status = when {
                        granted -> RootAccessStatus.GRANTED
                        result.errorCode == "ROOT_UNAVAILABLE" -> RootAccessStatus.UNAVAILABLE
                        result.timedOut -> RootAccessStatus.TIMED_OUT
                        else -> RootAccessStatus.DENIED
                    },
                    suPresent = present || granted,
                )
            } finally {
                mutableState.value = mutableState.value.copy(isChecking = false)
            }
        }.also { probeJob = it }
    }

    private fun suExists(): Boolean = System.getenv("PATH").orEmpty()
        .split(File.pathSeparatorChar)
        .filter(String::isNotBlank)
        .any { path -> File(path, "su").let { it.isFile && it.canExecute() } }

    /** 降级演练的硬超时。超过这个时长无论如何都恢复成真实状态。 */
    private const val SIMULATION_MAX_MILLIS = 120_000L
}

internal fun shouldRequestRoot(
    explicit: Boolean,
    attempted: Boolean,
    wasGranted: Boolean,
    cooledDown: Boolean = false,
): Boolean = explicit || !attempted || wasGranted || cooledDown
