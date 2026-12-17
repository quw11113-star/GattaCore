package io.gatta.core.gift

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import io.gatta.core.R
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.runtime.AgentProactiveReplyPolicy
import io.gatta.core.agent.runtime.AgentRuntimeClient
import io.gatta.core.agent.runtime.AgentRuntimeWire
import io.gatta.core.agent.runtime.AgentUiHandoffPayload
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.core.GattaCoreServices
import io.gatta.core.data.db.GattaDatabase
import io.gatta.core.data.repository.RuntimeConfigRepository
import io.gatta.core.ui.MainActivity
import io.gatta.core.ui.app.AgentConversationChangeBus
import io.gatta.core.ui.app.AgentConversationStore
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject

/** Gatta's bounded proactive-message scheduler. */
internal object GattaGifts {
    private const val PREFS = "gatta_gifts"
    private const val KEY_ENABLED = "proactive_enabled"
    private const val KEY_QUIET = "quiet_hours_enabled"
    private const val KEY_QUIET_START = "quiet_start_minutes"
    private const val KEY_QUIET_END = "quiet_end_minutes"
    /** 仅亮屏时发送：锁屏期间不投递，避免用户看不到却照常消耗额度。 */
    private const val KEY_REQUIRE_UNLOCKED = "require_unlocked"
    /** 发送前先观察前台应用与设备状态，据此调整消息内容。 */
    private const val KEY_AWARE_CONTEXT = "aware_context"
    /** 是否允许读取用户标记过的地点（家 / 公司等）。 */
    private const val KEY_AWARE_PLACE = "aware_place"
    /** 用户自己标记的地点，格式为 JSON 数组，每项含名称、纬度、经度、半径。 */
    private const val KEY_PLACES = "places"
    private const val KEY_TARGET = "target_conversation_id"
    private const val KEY_HISTORY = "roll_history"
    private const val KEY_FAILURES = "consecutive_failures"
    private const val KEY_DAILY_DATE = "daily_date"
    private const val KEY_DAILY_SENT = "daily_sent"
    private const val CHANNEL_ID = "gatta_gifts"
    private const val NOTIFY_ID = 520_1314
    internal const val RUN_NOTIFICATION_ID = 520_1315
    private const val MAX_HISTORY = 30
    private const val MAX_DAILY_MESSAGES = 3
    private const val MAX_MODEL_HISTORY_MESSAGES = 80
    private const val SAFETY_DELAY_SECONDS = 2 * 60 * 60
    const val THRESHOLD = 5
    private const val MINUTES_PER_DAY = 24 * 60
    private const val DEFAULT_QUIET_START_MINUTES = 30
    private const val DEFAULT_QUIET_END_MINUTES = 7 * 60 + 30

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val generationMutex = Mutex()
    private val random get() = GattaCoreServices.random

    data class Roll(
        val at: Long,
        val weight: Int,
        val outcome: String,
        internal val nextDelaySeconds: Int = 25 * 60,
    )
    data class Target(val id: String, val title: String, val updatedAt: Long = 0L)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context) = prefs(context).getBoolean(KEY_ENABLED, false)
    fun isQuietHoursEnabled(context: Context) = prefs(context).getBoolean(KEY_QUIET, true)

    /**
     * 安静时段的起始分钟数（0–1439）。
     *
     * 默认 30 分即 00:30，与旧实现保持一致，升级后行为不变。
     */
    fun quietStartMinutes(context: Context): Int =
        prefs(context).getInt(KEY_QUIET_START, DEFAULT_QUIET_START_MINUTES)
            .coerceIn(0, MINUTES_PER_DAY - 1)

    /** 安静时段的结束分钟数（0–1439）。默认 450 分即 07:30。 */
    fun quietEndMinutes(context: Context): Int =
        prefs(context).getInt(KEY_QUIET_END, DEFAULT_QUIET_END_MINUTES)
            .coerceIn(0, MINUTES_PER_DAY - 1)

    fun setQuietWindow(context: Context, startMinutes: Int, endMinutes: Int) {
        prefs(context).edit()
            .putInt(KEY_QUIET_START, startMinutes.coerceIn(0, MINUTES_PER_DAY - 1))
            .putInt(KEY_QUIET_END, endMinutes.coerceIn(0, MINUTES_PER_DAY - 1))
            .apply()
    }

    fun isRequireUnlocked(context: Context) = prefs(context).getBoolean(KEY_REQUIRE_UNLOCKED, false)

    fun setRequireUnlocked(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_REQUIRE_UNLOCKED, enabled).apply()
    }

    fun isAwareContext(context: Context) = prefs(context).getBoolean(KEY_AWARE_CONTEXT, false)

    fun setAwareContext(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AWARE_CONTEXT, enabled).apply()
    }

    fun isAwarePlace(context: Context) = prefs(context).getBoolean(KEY_AWARE_PLACE, false)

    fun setAwarePlace(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AWARE_PLACE, enabled).apply()
    }

    /**
     * 用户标记过的地点。
     *
     * 存储为 JSON 数组，每项包含名称、纬度、经度与判定半径（米）。
     * 解析失败时返回空列表，不抛异常——地点是可选增强，坏数据不应影响消息发送。
     */
    fun places(context: Context): List<Place> {
        // 用 try-catch 而非 runCatching：函数体内有提前返回，
        // 放进 lambda 会让提前返回的 Nothing? 与列表类型冲突，推不出泛型 R。
        return try {
            val raw = prefs(context).getString(KEY_PLACES, null) ?: return emptyList()
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val name = item.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                Place(
                    name = name,
                    latitude = item.optDouble("lat", Double.NaN),
                    longitude = item.optDouble("lon", Double.NaN),
                    radiusMeters = item.optInt("radius", 300).coerceIn(50, 5000),
                ).takeIf { it.isValid }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun setPlaces(context: Context, list: List<Place>) {
        val array = JSONArray()
        list.forEach { place ->
            array.put(
                JSONObject()
                    .put("name", place.name)
                    .put("lat", place.latitude)
                    .put("lon", place.longitude)
                    .put("radius", place.radiusMeters),
            )
        }
        prefs(context).edit().putString(KEY_PLACES, array.toString()).apply()
    }

    /** 用户标记的地点。纬经度为 NaN 表示「尚未取到坐标」，此时不参与判定。 */
    data class Place(
        val name: String,
        val latitude: Double,
        val longitude: Double,
        val radiusMeters: Int = 300,
    ) {
        val isValid: Boolean
            get() = latitude.isFinite() && longitude.isFinite() &&
                latitude in -90.0..90.0 && longitude in -180.0..180.0
    }

    /**
     * 把当前位置记录为用户指定的地点。
     *
     * 取的是系统最近一次已知位置，不主动请求定位、不等待定位回调：
     * 主动定位会拉起 GPS、耗电，而标记地点是一次性动作，
     * 用最近已知位置配合默认半径已经足够。
     *
     * @return 记录成功返回 true；取不到位置返回 false，由界面提示用户先开启定位。
     */
    fun captureCurrentPlace(context: Context, name: String, radiusMeters: Int = 300): Boolean =
        runCatching {
            val app = context.applicationContext
            val manager = app.getSystemService(android.location.LocationManager::class.java) ?: return@runCatching false
            val provider = listOf(
                android.location.LocationManager.NETWORK_PROVIDER,
                android.location.LocationManager.GPS_PROVIDER,
            ).firstOrNull { manager.isProviderEnabled(it) } ?: return@runCatching false
            @Suppress("MissingPermission")
            val location = manager.getLastKnownLocation(provider) ?: return@runCatching false
            val updated = places(app).filterNot { it.name == name } + Place(
                name = name,
                latitude = location.latitude,
                longitude = location.longitude,
                radiusMeters = radiusMeters,
            )
            setPlaces(app, updated)
            true
        }.getOrDefault(false)

    /** 删除一个已标记地点。 */
    fun removePlace(context: Context, name: String) {
        setPlaces(context, places(context).filterNot { it.name == name })
    }
    fun targetId(context: Context): String? = prefs(context).getString(KEY_TARGET, null)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) schedule(context) else cancel(context)
    }

    fun setQuietHoursEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_QUIET, enabled).apply()
    }

    fun setTargetId(context: Context, id: String?) {
        prefs(context).edit().apply { if (id == null) remove(KEY_TARGET) else putString(KEY_TARGET, id) }.apply()
    }

    fun history(context: Context): List<Roll> = runCatching {
        val array = JSONArray(prefs(context).getString(KEY_HISTORY, "[]"))
        (0 until array.length()).map { i ->
            array.getJSONObject(i).let { Roll(it.getLong("at"), it.getInt("w"), it.getString("o")) }
        }
    }.getOrDefault(emptyList())

    fun clearHistory(context: Context) {
        prefs(context).edit().remove(KEY_HISTORY).apply()
    }

    @Synchronized
    private fun record(context: Context, weight: Int, outcome: String) {
        val list = (listOf(Roll(System.currentTimeMillis(), weight, outcome)) + history(context)).take(MAX_HISTORY)
        val array = JSONArray()
        list.forEach { array.put(JSONObject().put("at", it.at).put("w", it.weight).put("o", it.outcome)) }
        prefs(context).edit().putString(KEY_HISTORY, array.toString()).apply()
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context.applicationContext,
        0,
        Intent(context.applicationContext, GattaGiftReceiver::class.java).setAction(GattaGiftReceiver.ACTION_ROLL),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun schedule(context: Context) = scheduleAfter(context, normalDelaySeconds())

    internal fun scheduleSafety(context: Context) = scheduleAfter(context, SAFETY_DELAY_SECONDS)

    internal fun scheduleAfter(context: Context, delaySeconds: Int) {
        if (!isEnabled(context)) return
        val alarm = context.getSystemService(AlarmManager::class.java) ?: return
        alarm.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + delaySeconds.coerceIn(60, SAFETY_DELAY_SECONDS) * 1000L,
            pendingIntent(context),
        )
    }

    fun cancel(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent(context))
    }

    /**
     * 判断当前是否落在安静时段内。
     *
     * 支持跨午夜：开始时间大于结束时间时（例如 22:00–07:00），
     * 判定为「>= 开始」或「< 结束」，而不是直接返回 false。
     * 开始与结束相同时视为全天生效，避免出现一个永远不成立的区间。
     */
    private fun inQuietHours(context: Context): Boolean {
        val start = quietStartMinutes(context)
        val end = quietEndMinutes(context)
        val calendar = Calendar.getInstance()
        val minutes = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
        return when {
            start == end -> true
            start < end -> minutes >= start && minutes < end
            else -> minutes >= start || minutes < end
        }
    }

    /**
     * 设备当前是否处于解锁状态。
     *
     * 使用 KeyguardManager；无法取得服务时按「已解锁」处理，
     * 宁可照常发送也不要因为拿不到服务把功能整个卡死。
     */
    private fun isDeviceUnlocked(context: Context): Boolean = runCatching {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        keyguard == null || !keyguard.isKeyguardLocked
    }.getOrDefault(true)

    suspend fun rollOnce(context: Context, manual: Boolean = false): Roll {
        val app = context.applicationContext
        if (!generationMutex.tryLock()) {
            return finishRoll(app, 0, app.getString(R.string.gatta_gifts_busy), retryDelaySeconds(5, 10))
        }
        try {
            val weight = random.nextIntInclusive(0, 10).value
            val roll = when {
                weight < THRESHOLD -> Roll(System.currentTimeMillis(), weight, app.getString(R.string.gatta_gifts_missed), normalDelaySeconds())
                !manual && dailySent(app) >= MAX_DAILY_MESSAGES -> Roll(
                    System.currentTimeMillis(), weight, app.getString(R.string.gatta_gifts_daily_limit), retryDelaySeconds(90, 120),
                )
                isQuietHoursEnabled(app) && inQuietHours(app) -> Roll(
                    System.currentTimeMillis(), weight, app.getString(R.string.gatta_gifts_quiet_outcome), retryDelaySeconds(15, 30),
                )
                !manual && isRequireUnlocked(app) && !isDeviceUnlocked(app) -> Roll(
                    System.currentTimeMillis(), weight, app.getString(R.string.gatta_gifts_locked_outcome), retryDelaySeconds(20, 40),
                )
                !manual && MainActivity.isInForeground -> Roll(
                    System.currentTimeMillis(), weight, app.getString(R.string.gatta_gifts_foreground_outcome), retryDelaySeconds(10, 20),
                )
                else -> generate(app, weight)
            }
            record(app, roll.weight, roll.outcome)
            return roll
        } finally {
            generationMutex.unlock()
        }
    }

    private fun finishRoll(context: Context, weight: Int, outcome: String, delaySeconds: Int): Roll {
        record(context, weight, outcome)
        return Roll(System.currentTimeMillis(), weight, outcome, delaySeconds)
    }

    /** All conversations in most-recently-updated order; the first item is the default target. */
    suspend fun conversationTargets(context: Context): List<Target> = runCatching {
        GattaDatabase.get(context.applicationContext).conversationDao().conversationIndex()
            .map { Target(it.id, it.title.ifBlank { context.getString(R.string.gatta_gifts_unnamed_conversation) }, it.updatedAt) }
    }.getOrDefault(emptyList())

    private suspend fun generate(context: Context, weight: Int): Roll {
        val targets = conversationTargets(context)
        val target = targetId(context)?.let { id -> targets.firstOrNull { it.id == id } }
            ?: targets.firstOrNull()
            ?: return failedRoll(weight, context.getString(R.string.gatta_gifts_no_target), 30)
        val conversationId = target.id
        val runtime = AgentRuntimeClient(context, AndroidAgentLogger)
        val active = runtime.queryActiveRuns()
        if (active !is AgentRuntimeClient.ActiveRunsQuery.Known || active.runs.any { it.conversationId == conversationId }) {
            return failedRoll(weight, context.getString(R.string.gatta_gifts_conversation_busy), 5)
        }
        val state = AgentConversationStore.loadConversation(context, conversationId)
            ?: return failedRoll(weight, context.getString(R.string.gatta_gifts_conversation_unavailable), 30)
        val config = RuntimeConfigRepository.runtimeConfigFor(state.modelId)
            ?: return failedRoll(weight, context.getString(R.string.gatta_gifts_model_unavailable), 60)

        val now = System.currentTimeMillis()
        val lastMinutes = ((now - (target.updatedAt.takeIf { it > 0 } ?: now)) / 60_000).coerceAtLeast(1)
        val clock = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(now))
        // 开启感知时，把当前观察到的情形拼进提示，让消息贴合用户正在做的事。
        // 观察全部为瞬时读取，不落盘；开关关闭时这一行完全不执行。
        // 注意：generate() 的参数名是 context，不是 app。
        // 之前写成 app 在这里并不存在，会导致 Unresolved reference。
        val observed = if (isAwareContext(context)) {
            runCatching {
                val placeList = if (isAwarePlace(context)) places(context) else emptyList()
                GattaGiftContext.describe(GattaGiftContext.observe(context, placeList))
            }.getOrNull()
        } else {
            null
        }
        val prompt = if (observed.isNullOrBlank()) {
            context.getString(R.string.gatta_gifts_prompt, lastMinutes, clock)
        } else {
            context.getString(R.string.gatta_gifts_prompt_aware, lastMinutes, clock, observed)
        }
        val runId = AgentProactiveReplyPolicy.RUN_PREFIX + UUID.randomUUID()
        val result = withTimeoutOrNull(5 * 60_000L) {
            runInterruptible {
                runtime.run(
                    request = AgentRuntimeWire.RunRequest(
                        runId = runId,
                        prompt = prompt,
                        config = config.copy(
                            terminalTools = false,
                            browserTools = false,
                            deviceDirectTools = false,
                            deviceSensitiveReadTools = false,
                            deviceSensitiveActionTools = false,
                            subagentTools = false,
                            thinkingEnabled = false,
                        ),
                        images = emptyList(),
                        history = boundedHistory(state.history),
                        handoff = AgentRuntimeWire.EntryHandoff(
                            id = runId,
                            source = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                            payload = AgentUiHandoffPayload(conversationId = conversationId).toJson(),
                        ),
                    ),
                    onEvent = {},
                )
            }
        } ?: return failedRollSeconds(weight, context.getString(R.string.gatta_gifts_timeout), failureBackoffSeconds(context))
        if (!result.ok || result.content.isBlank()) {
            return failedRollSeconds(weight, context.getString(R.string.gatta_gifts_failed, result.error ?: context.getString(R.string.gatta_gifts_empty_reply)), failureBackoffSeconds(context))
        }
        resetFailures(context)
        incrementDailySent(context)
        AgentConversationChangeBus.notifyChanged(conversationId)
        notify(context, conversationId, state.roleplay?.characterName ?: "Gatta Core", result.content)
        return Roll(System.currentTimeMillis(), weight, context.getString(R.string.gatta_gifts_sent, result.content.take(40)), normalDelaySeconds())
    }

    private fun boundedHistory(history: List<AgentModelClient.ConversationMessage>): List<AgentModelClient.ConversationMessage> {
        if (history.size <= MAX_MODEL_HISTORY_MESSAGES) return history
        val system = history.takeWhile { it.role == "system" }
        return system + history.drop(system.size).takeLast((MAX_MODEL_HISTORY_MESSAGES - system.size).coerceAtLeast(1))
    }

    private fun failedRoll(weight: Int, outcome: String, retryMinutes: Int): Roll =
        Roll(System.currentTimeMillis(), weight, outcome, retryDelaySeconds(retryMinutes, retryMinutes + 5))

    private fun failedRollSeconds(weight: Int, outcome: String, retrySeconds: Int): Roll =
        Roll(System.currentTimeMillis(), weight, outcome, retrySeconds)

    private fun failureBackoffSeconds(context: Context): Int {
        val p = prefs(context)
        val failures = (p.getInt(KEY_FAILURES, 0) + 1).coerceAtMost(6)
        p.edit().putInt(KEY_FAILURES, failures).apply()
        return (15 * 60 * (1 shl (failures - 1))).coerceAtMost(SAFETY_DELAY_SECONDS)
    }

    private fun resetFailures(context: Context) {
        prefs(context).edit().putInt(KEY_FAILURES, 0).apply()
    }

    private fun dailySent(context: Context): Int {
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val p = prefs(context)
        if (p.getString(KEY_DAILY_DATE, null) != today) {
            p.edit().putString(KEY_DAILY_DATE, today).putInt(KEY_DAILY_SENT, 0).apply()
            return 0
        }
        return p.getInt(KEY_DAILY_SENT, 0)
    }

    private fun incrementDailySent(context: Context) {
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val count = dailySent(context) + 1
        prefs(context).edit().putString(KEY_DAILY_DATE, today).putInt(KEY_DAILY_SENT, count).apply()
    }

    private fun notify(context: Context, conversationId: String, title: String, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.gatta_gifts_message_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .setAction(MainActivity.ACTION_OPEN_CONVERSATION_ID)
            .putExtra(MainActivity.EXTRA_CONVERSATION_ID, conversationId)
        val pending = PendingIntent.getActivity(
            context, conversationId.hashCode(), open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val body = text.trim().let { if (it.length > 120) it.take(120) + "…" else it }
        manager.notify(
            NOTIFY_ID,
            Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(Notification.BigTextStyle().bigText(body))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build(),
        )
    }

    internal fun launch(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                AndroidAgentLogger.warn("Gatta gift failed: type=${error.javaClass.simpleName}")
            }
        }
    }

    private fun normalDelaySeconds(): Int = 25 * 60 + random.nextIntInclusive(0, 10 * 60).value
    private fun retryDelaySeconds(minMinutes: Int, maxMinutes: Int): Int =
        random.nextIntInclusive(minMinutes * 60, maxMinutes * 60).value
}

/** Alarm, boot, update and unlock reschedule the bounded chain. */
internal class GattaGiftReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            ACTION_ROLL -> {
                GattaGifts.scheduleSafety(app)
                runCatching {
                    app.startForegroundService(Intent(app, GattaGiftService::class.java))
                }.onFailure {
                    AndroidAgentLogger.warn("Gatta gift service start failed: ${it.javaClass.simpleName}")
                    GattaGifts.scheduleAfter(app, 15 * 60)
                }
            }
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_USER_UNLOCKED,
            -> GattaGifts.schedule(app)
        }
    }

    companion object {
        const val ACTION_ROLL = "io.gatta.core.gift.ROLL"
    }
}

/** Executes one proactive roll in an Android-managed foreground service. */
internal class GattaGiftService : Service() {
    private var rollJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("gatta_gift_run", getString(R.string.gatta_gifts_task_channel), NotificationManager.IMPORTANCE_LOW),
        )
        startForeground(
            GattaGifts.RUN_NOTIFICATION_ID,
            Notification.Builder(this, "gatta_gift_run")
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.gatta_gifts_title))
                .setContentText(getString(R.string.gatta_gifts_task_preparing))
                .setOngoing(true)
                .build(),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (rollJob?.isActive == true) return START_NOT_STICKY
        rollJob = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (GattaGifts.isEnabled(this@GattaGiftService)) {
                    val roll = GattaGifts.rollOnce(this@GattaGiftService)
                    GattaGifts.scheduleAfter(this@GattaGiftService, roll.nextDelaySeconds)
                }
            } finally {
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}