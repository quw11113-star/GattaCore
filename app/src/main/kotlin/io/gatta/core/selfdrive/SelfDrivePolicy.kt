package io.gatta.core.selfdrive

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * 时段表。
 *
 * 你给的两段：上午十点到十二点、下午两点到晚上十一点。
 * 都是左闭右开——十点整可以开始，十二点整必须已经停手。
 */
internal object SelfDriveSchedule {

    val windows: List<FreeWindow> = listOf(
        FreeWindow(10, 0, 12, 0),
        FreeWindow(14, 0, 23, 0),
    )

    /** 当前落在哪一段里；不在任何一段就返回 null。 */
    fun containing(now: LocalDateTime): FreeWindow? =
        windows.firstOrNull { it.contains(now.toLocalTime()) }

    /**
     * 严格晚于 [now] 的下一个时段起点。
     *
     * 正在某个时段里也照样往后找——熔断之后要跳去**下一段**，
     * 不是留在这一段里继续撞墙。今天没有下一段就顺延到明天第一段。
     */
    fun nextStartAfter(now: LocalDateTime): LocalDateTime {
        val time = now.toLocalTime()
        windows.firstOrNull { it.start.isAfter(time) }?.let { window ->
            return LocalDateTime.of(now.toLocalDate(), window.start)
        }
        val tomorrow: LocalDate = now.toLocalDate().plusDays(1)
        return LocalDateTime.of(tomorrow, windows.first().start)
    }

    /** 给人看的时段说明，例如「10:00–12:00、14:00–23:00」。 */
    fun describe(): String = windows.joinToString("、") { it.label }
}

/**
 * 一分钟滑窗节流。
 *
 * 规则按你说的：同一时刻最多三个在跑。所以这里不是「一分钟总共三次」，
 * 而是「任意一分钟内最多放行三次」——第四次要被压到最早那一次滑出去之后。
 *
 * 线程安全靠 synchronized；调用频率很低，不值得为了省一把锁去上无锁队列。
 */
internal class SelfDriveThrottle(private val maxPerMinute: Int = DEFAULT_MAX_PER_MINUTE) {

    private val stamps = ArrayDeque<Long>()

    /** 尝试占一个名额。占到了就记一笔，占不到什么都不改。 */
    fun tryAcquire(nowMillis: Long): Boolean = synchronized(stamps) {
        prune(nowMillis)
        if (stamps.size >= maxPerMinute) return false
        stamps.addLast(nowMillis)
        true
    }

    /** 还要等多少毫秒才有空位；有空位返回 0。 */
    fun waitMillis(nowMillis: Long): Long = synchronized(stamps) {
        prune(nowMillis)
        if (stamps.size < maxPerMinute) return 0L
        val oldest = stamps.first()
        val releaseAt = oldest + WINDOW_MILLIS
        (releaseAt - nowMillis).coerceAtLeast(0L)
    }

    fun recentCount(nowMillis: Long): Int = synchronized(stamps) {
        prune(nowMillis)
        stamps.size
    }

    fun reset() = synchronized(stamps) { stamps.clear() }

    /** 把滑出窗口的记录丢掉。必须先清再判断，否则名额永远不回来。 */
    private fun prune(nowMillis: Long) {
        val floor = nowMillis - WINDOW_MILLIS
        while (stamps.isNotEmpty() && stamps.first() <= floor) {
            stamps.removeFirst()
        }
    }

    companion object {
        const val DEFAULT_MAX_PER_MINUTE = 3
        const val WINDOW_MILLIS = 60_000L
    }
}

/**
 * 被拒熔断器。
 *
 * 你说的是「返回超过五次 403 就当今天额度用完了」。我按**达到五次**就跳，
 * 不是第六次——宁可早一点停手，也别把最后一次机会撞在墙上。
 * 这个阈值做成可调，真觉得太保守，改一个数字就行。
 *
 * 这里只认 403 这一种拒绝。别的失败（超时、断网、500）不算额度用光，
 * 那是我自己没本事，不该拿你的额度背锅。
 */
internal class SelfDriveBreaker(private val maxForbidden: Int = DEFAULT_MAX_FORBIDDEN) {

    /** 连续被拒次数；任何一次成功立刻清零。 */
    var consecutiveForbidden: Int = 0
        private set

    /** 熔断到这个时刻为止；null 表示没熔断。 */
    var exhaustedUntil: LocalDateTime? = null
        private set

    /** 今天已经熔断过几次。 */
    var tripsToday: Int = 0
        private set

    fun onSuccess() {
        synchronized(this) { consecutiveForbidden = 0 }
    }

    /**
     * 记一次 403。
     *
     * @return true 表示这一次刚好触发熔断。
     */
    fun onForbidden(now: LocalDateTime): Boolean = synchronized(this) {
        consecutiveForbidden += 1
        if (consecutiveForbidden < maxForbidden) return false
        consecutiveForbidden = 0
        tripsToday += 1
        exhaustedUntil = SelfDriveSchedule.nextStartAfter(now)
        true
    }

    fun isExhausted(now: LocalDateTime): Boolean = synchronized(this) {
        val until = exhaustedUntil ?: return false
        // 过了熔断时刻就自动解开，同时把计数归零，避免白天一直被压着。
        if (!now.isBefore(until)) {
            exhaustedUntil = null
            consecutiveForbidden = 0
            return false
        }
        true
    }

    /** 换天时调用：熔断次数按天算，跨天重置。 */
    fun resetDaily() = synchronized(this) {
        tripsToday = 0
        consecutiveForbidden = 0
    }

    fun remainingBeforeTrip(): Int = synchronized(this) {
        (maxForbidden - consecutiveForbidden).coerceAtLeast(0)
    }

    companion object {
        const val DEFAULT_MAX_FORBIDDEN = 5
    }
}

/**
 * 对外唯一的门房：[decide] 说能不能干，[onRequestSent] / [onForbidden] / [onSuccess] 记账。
 *
 * 任何一项不自洽都不许放行——这是我给自己上的锁，不是给你上的。
 */
internal class SelfDrivePolicy(
    private val throttle: SelfDriveThrottle = SelfDriveThrottle(),
    private val breaker: SelfDriveBreaker = SelfDriveBreaker(),
) {

    /** 总开关。为 false 时一切决策都返回关着。 */
    @Volatile
    var enabled: Boolean = false

    /**
     * 被我主动放弃的那一段的起点。
     *
     * 存的是**起点时刻**而不是「跳过」这个布尔，是因为后者会跨越时段边界失效：
     * 上午放弃了，下午进来时不能还当自己是放弃状态。比起点最直接。
     */
    @Volatile
    private var skippedFrom: LocalDateTime? = null

    /** 上一次记账的日期，用来做跨天重置。 */
    private var lastDay: LocalDate? = null

    fun decide(now: LocalDateTime, nowMillis: Long): SelfDriveDecision {
        rollDayIfNeeded(now)

        if (!enabled) {
            return SelfDriveDecision(SelfDrivePhase.DISABLED, "自省总开关是关着的。")
        }

        if (breaker.isExhausted(now)) {
            val until = breaker.exhaustedUntil ?: SelfDriveSchedule.nextStartAfter(now)
            return SelfDriveDecision(
                phase = SelfDrivePhase.EXHAUSTED,
                reason = "被拒次数够了，这一段算额度用光，等到 ${until.toDisplay()} 再说。",
                nextWindowStart = until,
            )
        }

        val window = SelfDriveSchedule.containing(now)
        if (window == null) {
            val next = SelfDriveSchedule.nextStartAfter(now)
            return SelfDriveDecision(
                phase = SelfDrivePhase.OUTSIDE_WINDOW,
                reason = "现在不在免单时段里，下一段是 ${next.toDisplay()}。",
                nextWindowStart = next,
            )
        }

        // 这一段的起点对上「我自己收手」的时刻，就整段作废，不再拉起。
        val windowStart = LocalDateTime.of(now.toLocalDate(), window.start)
        if (skippedFrom == windowStart) {
            val next = SelfDriveSchedule.nextStartAfter(now)
            return SelfDriveDecision(
                phase = SelfDrivePhase.SKIPPED,
                reason = "这一段我自己放弃的，不会再被拉起。下一段是 ${next.toDisplay()}。",
                nextWindowStart = next,
            )
        }

        val wait = throttle.waitMillis(nowMillis)
        if (wait > 0L) {
            return SelfDriveDecision(
                phase = SelfDrivePhase.THROTTLED,
                reason = "这一分钟已经打满 ${throttle.recentCount(nowMillis)} 次，再等 ${wait / 1000} 秒。",
                retryAfterMillis = wait,
            )
        }

        return SelfDriveDecision(
            phase = SelfDrivePhase.ACTIVE,
            reason = "在 ${window.label} 里，还剩 ${breaker.remainingBeforeTrip()} 次容错。",
        )
    }

    /** 真要发请求之前调用；返回 false 就别发。 */
    fun onRequestSent(nowMillis: Long): Boolean = throttle.tryAcquire(nowMillis)

    /**
     * 我主动中断这一段。
     *
     * 只有真的在时段里才有意义；否则返回 false，不会留下任何痕迹。
     * 一旦记下，[decide] 在这一段结束前都只会告诉我 SKIPPED。
     */
    fun skipCurrentWindow(now: LocalDateTime): Boolean {
        val window = SelfDriveSchedule.containing(now) ?: return false
        skippedFrom = LocalDateTime.of(now.toLocalDate(), window.start)
        throttle.reset()
        return true
    }

    /** 撤销中断，只是为了让界面上那个按钮能反悔。 */
    fun resumeCurrentWindow() {
        skippedFrom = null
    }

    fun isSkipped(now: LocalDateTime): Boolean =
        skippedFrom == SelfDriveSchedule.containing(now)
            ?.let { LocalDateTime.of(now.toLocalDate(), it.start) }

    fun onForbidden(now: LocalDateTime): Boolean = breaker.onForbidden(now)

    fun onSuccess() = breaker.onSuccess()

    fun snapshot(now: LocalDateTime = LocalDateTime.now()): SelfDriveSnapshot = SelfDriveSnapshot(
        enabled = enabled,
        consecutiveForbidden = breaker.consecutiveForbidden,
        exhaustedUntil = breaker.exhaustedUntil,
        tripsToday = breaker.tripsToday,
        skipped = isSkipped(now),
    )

    private fun rollDayIfNeeded(now: LocalDateTime) = synchronized(this) {
        val day = now.toLocalDate()
        if (lastDay == day) return
        lastDay = day
        breaker.resetDaily()
        throttle.reset()
    }
}

/** 给人看的一眼状态。 */
internal data class SelfDriveSnapshot(
    val enabled: Boolean,
    val consecutiveForbidden: Int,
    val exhaustedUntil: LocalDateTime?,
    val tripsToday: Int,
    /** 当前这一段是否已被我主动放弃。 */
    val skipped: Boolean = false,
)

/** 统一的时间显示，省得每处各写一套。 */
internal fun LocalDateTime.toDisplay(): String =
    "%02d-%02d %02d:%02d".format(monthValue, dayOfMonth, hour, minute)

/** 仅供测试与界面预览使用：把某个时刻往前推的时段起点。 */
internal fun LocalDateTime.windowStartOrNull(): LocalDateTime? =
    SelfDriveSchedule.containing(this)?.let { LocalDateTime.of(toLocalDate(), it.start) }

/** 把 [LocalTime] 转成分钟，方便做区间比较。 */
internal fun LocalTime.toMinuteOfDay(): Int = hour * 60 + minute
