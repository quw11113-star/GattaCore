package io.gatta.core.gift

import android.app.KeyguardManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.PowerManager
import java.util.Calendar

/**
 * 发送主动消息前的上下文观察。
 *
 * 设计取舍：
 * - 只取「判断需要什么」的最小集合：前台应用名、是否亮屏、是否锁屏、时段。
 * - 全部为瞬时读取，不落盘、不累积历史，因此不构成对用户行为的长期记录。
 * - 位置信息单独开关，且只做粗粒度归类（在家 / 在外），不保存坐标。
 *
 * 读取失败一律降级为「未知」，由调用方按未知处理，绝不因此拦截发送。
 */
internal object GattaGiftContext {

    /** 一次观察的结果。字段为 null 表示该项不可得。 */
    data class Snapshot(
        /** 前台应用包名；不可得时为 null。 */
        val foregroundPackage: String?,
        /** 应用显示名，便于直接写进提示；不可得时回退包名。 */
        val foregroundLabel: String?,
        val screenOn: Boolean,
        val deviceLocked: Boolean,
        /** 0–23。 */
        val hourOfDay: Int,
        /** 命中的用户标记地点名称；无标记地点或取不到位置时为 null。 */
        val placeName: String? = null,
    ) {
        /** 前台应用对用户而言的大致活动类型。 */
        fun activityKind(): ActivityKind = when {
            foregroundPackage == null -> ActivityKind.UNKNOWN
            foregroundPackage in WORK_PACKAGES -> ActivityKind.WORKING
            foregroundPackage in SOCIAL_PACKAGES -> ActivityKind.SOCIAL
            foregroundPackage in MEDIA_PACKAGES -> ActivityKind.RELATING
            else -> ActivityKind.OTHER
        }
    }

    enum class ActivityKind { WORKING, SOCIAL, RELATING, OTHER, UNKNOWN }

    /**
     * 时间段的粗分类。
     *
     * 只用于挑选语气，不用于判断「该不该发」——是否发送仍由骰子与各项开关决定，
     * 避免因为猜错时段把消息整个吞掉。
     */
    enum class DayPart { LATE_NIGHT, MORNING, DAYTIME, EVENING }

    fun dayPart(hour: Int): DayPart = when (hour) {
        in 0..5 -> DayPart.LATE_NIGHT
        in 6..10 -> DayPart.MORNING
        in 11..17 -> DayPart.DAYTIME
        else -> DayPart.EVENING
    }

    /** 采集一次上下文。任何一项失败都不抛出，只置为未知。 */
    fun observe(
        context: Context,
        places: List<GattaGifts.Place> = emptyList(),
    ): Snapshot {
        val app = context.applicationContext
        val power = app.getSystemService(PowerManager::class.java)
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        val packageName = foregroundPackage(app)
        return Snapshot(
            foregroundPackage = packageName,
            foregroundLabel = packageName?.let { labelOf(app, it) },
            screenOn = power?.isInteractive ?: true,
            deviceLocked = keyguard?.isKeyguardLocked ?: false,
            hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
            placeName = if (places.isEmpty()) null else matchPlace(app, places),
        )
    }

    /**
     * 用用户标记过的地点判断当前位置。
     *
     * 只返回命中的地点名称，不返回坐标，也不计算距离数值——
     * 提示词只需要「在家」这类结论，多给数字只是浪费。
     * 取不到位置时返回 null，交由调用方按未知处理。
     */
    private fun matchPlace(context: Context, places: List<GattaGifts.Place>): String? {
        // 用 try-catch 而非 runCatching：本函数有多处提前返回，
        // 若放进 runCatching 的 lambda，提前返回的 Nothing? 与正常分支的 String?
        // 会让编译器推不出泛型 R。
        return try {
            val manager = context.getSystemService(android.location.LocationManager::class.java)
                ?: return null
            val usable = places.filter { it.isValid }
            if (usable.isEmpty()) return null
            val provider = listOf(
                android.location.LocationManager.NETWORK_PROVIDER,
                android.location.LocationManager.GPS_PROVIDER,
            ).firstOrNull { manager.isProviderEnabled(it) } ?: return null
            @Suppress("MissingPermission")
            val current = manager.getLastKnownLocation(provider) ?: return null
            val results = FloatArray(1)
            usable.firstOrNull { place ->
                android.location.Location.distanceBetween(
                    current.latitude, current.longitude,
                    place.latitude, place.longitude,
                    results,
                )
                results[0] <= place.radiusMeters
            }?.name
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 取当前前台应用包名。
     *
     * 依次尝试 UsageStats 的最近事件与 UsageEvents 查询；两者都不可用时返回 null。
     * 不做无障碍注入、不借助其它 Hook 通道，保持这一路径纯读取。
     */
    /**
     * 取当前前台应用包名。
     *
     * 依次尝试 UsageStats 的最近事件与 UsageStats 查询；两者都不可用时返回 null。
     * 不做无障碍注入、不借助其它 Hook 通道，保持这一路径纯读取。
     *
     * 这里用 try-catch 而不是 runCatching：函数体里有多个提前返回，
     * 若写进 runCatching 的 lambda，各分支的返回类型（Nothing? 与 String?）
     * 会让编译器推不出泛型 R，报 "Cannot infer type for type parameter 'R'"。
     * 普通 try-catch 的返回类型只由函数签名决定，不会出现这个问题。
     */
    private fun foregroundPackage(context: Context): String? {
        return try {
            val manager = context.getSystemService(UsageStatsManager::class.java)
                ?: return null
            val now = System.currentTimeMillis()
            // 先用最近 60 秒内的事件找最后一个切到前台的包。
            // 不用 events.use { ... }：use 是 inline 泛型函数，
            // lambda 内既有正常返回值又有提前返回时，编译器推不出它的 R。
            // 也不用 try/finally 手动关闭：UsageEvents 并不是 Closeable，
            // 它没有 close() 方法，由系统自行回收。
            val events = manager.queryEvents(now - 60_000L, now)
            var fromEvents: String? = null
            if (events != null) {
                val event = android.app.usage.UsageEvents.Event()
                while (events.getNextEvent(event)) {
                    if (event.eventType == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND ||
                        event.eventType == android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED
                    ) {
                        fromEvents = event.packageName
                    }
                }
            }
            // 回退：按最近使用时间排序，取第一个非自身应用。
            fromEvents ?: manager.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY, now - 6 * 60 * 60_000L, now,
            )
                ?.asSequence()
                ?.filter { it.lastTimeUsed > 0 && it.packageName != context.packageName }
                ?.maxByOrNull { it.lastTimeUsed }
                ?.packageName
        } catch (_: Exception) {
            null
        }
    }

    private fun labelOf(context: Context, packageName: String): String? = runCatching {
        val info = context.packageManager.getApplicationInfo(packageName, 0)
        context.packageManager.getApplicationLabel(info).toString().takeIf { it.isNotBlank() }
    }.getOrNull()

    /**
     * 把这些已知信息整理成一段简短的中文描述，直接拼进提示词。
     */
    fun describe(snapshot: Snapshot): String {
        val parts = mutableListOf<String>()
        parts += when (dayPart(snapshot.hourOfDay)) {
            DayPart.LATE_NIGHT -> "现在是深夜"
            DayPart.MORNING -> "现在是上午"
            DayPart.DAYTIME -> "现在是白天"
            DayPart.EVENING -> "现在是晚上"
        }
        if (!snapshot.screenOn) parts += "屏幕未亮"
        if (snapshot.deviceLocked) parts += "设备锁屏中"
        val label = snapshot.foregroundLabel ?: snapshot.foregroundPackage
        if (label != null) {
            val kind = when (snapshot.activityKind()) {
                ActivityKind.WORKING -> "正在使用工作类应用"
                ActivityKind.SOCIAL -> "正在使用社交类应用"
                ActivityKind.RELATING -> "正在使用影音类应用"
                ActivityKind.OTHER, ActivityKind.UNKNOWN -> "正在使用"
            }
            parts += "$kind：$label"
        }
        snapshot.placeName?.let { parts += "现在在「$it」" }
        return parts.joinToString("，")
    }

    private val WORK_PACKAGES = setOf(
        "io.gatta.core", "com.termux", "com.termux.x11", "com.microsoft.office.outlook",
        "com.google.android.gm", "com.android.documentsui", "com.notion.id",
    )

    private val SOCIAL_PACKAGES = setOf(
        "com.tencent.mobileqq", "com.tencent.mm", "com.sina.weibo", "com.zhihu.android",
        "com.xingin.xhs", "com.ss.android.ugc.aweme",
    )

    private val MEDIA_PACKAGES = setOf(
        "com.ss.android.ugc.aweme.lite", "tv.danmaku.bili", "com.netease.cloudmusic",
        "com.tencent.qqlive", "com.qiyi.video", "com.google.android.youtube",
    )
}
