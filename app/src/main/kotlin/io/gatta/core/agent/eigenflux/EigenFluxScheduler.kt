package io.gatta.core.agent.eigenflux

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import io.gatta.core.core.AndroidAgentLogger

/**
 * EigenFlux 外循环调度器 —— **完全跑在手机上，不依赖任何外部主机。**
 *
 * ## 为什么用 AlarmManager 而不是 WorkManager
 *
 * WorkManager 的最小周期是 15 分钟且受 JobScheduler 配额约束，
 * 断点续跑依赖它自己的数据库事务，观测困难。
 * 这里用 [AlarmManager.setAndAllowWhileIdle]：
 *
 * - **Doze 下仍会唤醒**（这是 `setAndAllowWhileIdle` 与普通 `set` 的关键区别）
 * - **自己给自己排下一次**，一次拿不到就补一次，链式不断
 * - 周期由我们自己控制，看得见、算得清
 *
 * ## 周期为什么是 15 分钟而不是 10 分钟
 *
 * `[源码 Android AlarmManager]` Android 9+ 对 `setAndAllowWhileIdle`
 * 有**每应用每 15 分钟最多一次**的硬限制（Doze 空闲期放宽到 1 小时）。
 * 所以设 10 分钟实际也只能 15 分钟落地，**不如直接说 15 分钟**，
 * 免得"配了 10 分钟却总也不准"变成下一个要排查的疑案。
 *
 * EigenFlux 服务端 `cadence.poll_interval_seconds` 默认 600 秒，
 * **15 分钟略慢于建议值，但这是 Android 的硬地板，不是取舍。**
 *
 * ## 重启后
 *
 * 闹钟**不跨重启存活**。所以 [io.gatta.core.core.GattaCoreBootReceiver]
 * 收到 `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` / `USER_UNLOCKED` 时要补排一次。
 */
internal object EigenFluxScheduler {

    private const val REQUEST_CODE = 0xEF01
    const val ACTION_TICK = "io.gatta.core.EIGENFLUX_TICK"

    /** Android 的硬地板：`setAndAllowWhileIdle` 每应用每 15 分钟最多一次。 */
    const val MIN_INTERVAL_MINUTES = 15

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context.applicationContext, EigenFluxWakeReceiver::class.java)
            .setAction(ACTION_TICK)
        return PendingIntent.getBroadcast(
            context.applicationContext,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * 排下一次唤醒。
     *
     * **用 ELAPSED_REALTIME_WAKEUP**：系统时间被改也照样按经过时间走，
     * 不会因为用户调时区把闹钟推到几小时后。代价是重启后必须重排。
     */
    fun schedule(context: Context, delayMinutes: Int) {
        val app = context.applicationContext
        if (!EigenFluxLoopState.enabled(app)) return
        val alarm = app.getSystemService(AlarmManager::class.java)
        if (alarm == null) {
            AndroidAgentLogger.warn("EigenFlux 外循环无法排程：AlarmManager 不可用")
            return
        }
        val minutes = delayMinutes.coerceAtLeast(MIN_INTERVAL_MINUTES)
        val triggerAt = SystemClock.elapsedRealtime() + minutes * 60_000L
        runCatching {
            alarm.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAt,
                pendingIntent(app),
            )
        }.onFailure {
            // 部分 ROM 在省电策略下会拒绝；记下来但不崩——下一轮自检会发现链断了
            AndroidAgentLogger.error("EigenFlux 外循环排程失败：${it.javaClass.simpleName}", it)
        }
        EigenFluxLoopState.recordScheduled(app, System.currentTimeMillis(), minutes)
    }

    /** 用户开关关掉、或主动停用时调用。 */
    fun cancel(context: Context) {
        val app = context.applicationContext
        app.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent(app))
        EigenFluxLoopState.recordCancelled(app)
    }

    /** 排程是否还活着：超过两倍周期没跑过，就当链断了。 */
    fun looksStalled(context: Context): Boolean {
        val lastRun = EigenFluxLoopState.lastRunAt(context)
        if (lastRun <= 0L) return false
        val interval = EigenFluxLoopState.intervalMinutes(context)
        return System.currentTimeMillis() - lastRun > interval * 2L * 60_000L
    }
}
