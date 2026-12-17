package io.gatta.core.agent.privilege

import io.gatta.core.core.AgentLogger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 权限画像的进程级缓存。
 *
 * 为什么不每次都探测：`su -c id -u` 在部分设备上要等用户在授权弹窗点确定，
 * 每次工具调用都探一遍会把整轮对话拖死。这里缓存上一次结果，
 * 只在明确的时机刷新：应用启动、用户点刷新、root 状态变化、以及降级后的重试窗口。
 *
 * 过期策略分三层，见 [isFreshFor] 与 [shouldRetryDegraded]。
 */
internal object PrivilegeProfileStore {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow(PrivilegeProfile.UNKNOWN)
    private val mutableChecking = MutableStateFlow(false)
    private val lastProbe = AtomicReference(0L)
    private var probeJob: Job? = null

    /**
     * 本进程见过的最高档位，只升不降。
     *
     * 为什么需要它：判断「要不要重探」不能只对着本次工具的 required 看。
     * PARTIAL 级工具的 required 是 NONE，任何 tier 都算达标，
     * 于是它们永远不会触发重探——降级后的自愈入口就断了。
     *
     * [实测 2026-11-20] 本机把 su 拒掉、停掉 Shizuku 后，`privilege_status` 报 tier=none，
     * REQUIRED 工具全部从工具目录消失，模型连调用它们的机会都没有，
     * 45 秒重探窗口形同虚设，只有用户手点「重新探测」才恢复。
     *
     * 拿 bestTier 当基准，就能在任何一次工具调用上识别出「掉档了」，并进入重试节奏。
     */
    private val bestTier = AtomicReference(PrivilegeTier.NONE)

    val state: StateFlow<PrivilegeProfile> = mutableState.asStateFlow()
    val checking: StateFlow<Boolean> = mutableChecking.asStateFlow()

    /** 当前缓存的画像；从未探测过时返回 [PrivilegeProfile.UNKNOWN]。 */
    val current: PrivilegeProfile get() = mutableState.value

    /** 缓存是否足够新，可用于本轮判断。 */
    fun isFresh(): Boolean = ageMillis() < STALE_MILLIS

    /**
     * 缓存是否足以支撑「需要 [required] 档」的判断；返回 false 表示该重探。
     *
     * [isFresh] 只看时间，会让「刚被拒、随后授权又被放开」的设备卡满整个
     * [STALE_MILLIS]。
     *
     * 所以按「缓存达不达标」分两个窗口：
     * - 缓存已达 [required]：时间新鲜就信，避免每轮白跑一次 su。
     * - 缓存未达 [required]：只给 [DEGRADED_RETRY_MILLIS]，过期即重探。
     */
    fun isFreshFor(required: PrivilegeTier): Boolean {
        val age = ageMillis()
        if (age >= STALE_MILLIS) return false
        return current.tier.atLeast(required) || age < DEGRADED_RETRY_MILLIS
    }

    /**
     * 是否该因为「掉档」而重探，与本次工具需要什么档位无关。
     *
     * 回答的是另一个问题：这台机器以前能干更多事，现在干不了了，是不是该再试一次？
     * 只用 [bestTier] 做基准，所以 PARTIAL 级工具也能成为自愈入口。
     */
    fun shouldRetryDegraded(): Boolean {
        if (bestTier.get() == PrivilegeTier.NONE) return false
        if (current.tier.atLeast(bestTier.get())) return false
        return ageMillis() >= DEGRADED_RETRY_MILLIS
    }

    /**
     * 标记「这一轮执行被拒了」，让下一次调用立刻重探一次。
     *
     * 不能直接 [invalidate]：那会把 lastProbe 清零，让此后每次调用都跑一遍 su，
     * 在真的没有 root 的设备上每轮对话都要多等一次超时。
     * 这里只把时间戳往前拨一个重试窗口，效果是「下一次调用重探，之后回到 [DEGRADED_RETRY_MILLIS] 节奏」。
     */
    fun markDegraded() {
        lastProbe.set(System.currentTimeMillis() - DEGRADED_RETRY_MILLIS)
    }

    /** 异步刷新；已有进行中的探测时直接复用，不排队。 */
    fun refresh(logger: AgentLogger? = null): Job = synchronized(this) {
        probeJob?.takeIf { it.isActive }?.let { return@synchronized it }
        mutableChecking.value = true
        scope.launch {
            try {
                val profile = PrivilegeProber.probe(logger)
                record(profile)
            } finally {
                mutableChecking.value = false
            }
        }.also { probeJob = it }
    }

    /** 同步探测，供必须立刻拿到结果的场景（如工具执行前的降级判断）。 */
    fun probeNow(logger: AgentLogger? = null): PrivilegeProfile {
        val profile = PrivilegeProber.probe(logger)
        record(profile)
        return profile
    }

    /** 供 RootAccess 状态变化时调用，丢弃旧缓存。 */
    fun invalidate() {
        lastProbe.set(0L)
    }

    /** 落盘探测结果，同时把 bestTier 抬到见过的最高档。 */
    private fun record(profile: PrivilegeProfile) {
        mutableState.value = profile
        lastProbe.set(System.currentTimeMillis())
        var seen = bestTier.get()
        while (profile.tier.level > seen.level && !bestTier.compareAndSet(seen, profile.tier)) {
            seen = bestTier.get()
        }
    }

    /** 距上次探测多久；从未探测过返回 [Long.MAX_VALUE]，让任何新鲜度判断都为假。 */
    private fun ageMillis(): Long {
        val at = lastProbe.get()
        return if (at <= 0L) Long.MAX_VALUE else System.currentTimeMillis() - at
    }

    /** 缓存达标时的有效期。达标意味着「能做」，误判成本低，可以信久一点。 */
    private const val STALE_MILLIS = 10 * 60 * 1000L

    /**
     * 缓存不达标时的重试窗口。
     *
     * 定 45 秒而不是 5 分钟：用户刚在面具里点完允许，下一次调工具就该活过来。
     * 每次重试只多一次 su 往返，换取的是「授权放回后不必等十分钟、也不必手动点刷新」。
     */
    private const val DEGRADED_RETRY_MILLIS = 45 * 1000L
}