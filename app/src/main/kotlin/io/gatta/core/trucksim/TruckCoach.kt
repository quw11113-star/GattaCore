package io.gatta.core.trucksim

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 副驾驶的嘴，兼记账的账房。
 *
 * 一路吃 10Hz 的快照，做两件事：
 *
 * 一、当场挑毛病。超速、急刹、急加速、转速贴红线、低油、水温高——
 * 该说的立刻说，带冷却，免得同一件事一秒喊十遍变成噪音。
 *
 * 二、把这一趟记下来。里程、时间、均速、最高速、超速次数与秒数、
 * 急刹与急加速次数、怠速时长、油耗，最后折算成一个分数和一句等级。
 *
 * 这里只做判断和记账，不碰界面。界面在 DrivePanel.kt。
 */
enum class CoachLevel { INFO, WARN, SEVERE }

/** 一条提示。[id] 用来做冷却和消隐，不是给用户看的。 */
data class CoachAlert(
    val id: String,
    val text: String,
    val level: CoachLevel,
    val at: Long,
)

/** 一次行程的结算，进历史列表。 */
data class TripRecord(
    val startedAt: Long,
    val minutes: Long,
    val km: Double,
    val avgKmh: Double,
    val maxKmh: Double,
    val overspeed: Int,
    val hardBrake: Int,
    val score: Int,
)

/**
 * 驾驶风格档。
 *
 * 注意：这是对"这一路怎么开的"的描述，不是对人的定性。
 * 分数低说明这一趟急躁，不代表开车的人就是那样的人。
 */
data class DriveProfile(
    val km: Double = 0.0,
    val minutes: Long = 0,
    val movingMinutes: Long = 0,
    val idleMinutes: Long = 0,
    val avgKmh: Double = 0.0,
    val maxKmh: Double = 0.0,
    val overspeed: Int = 0,
    val overspeedSeconds: Long = 0,
    val hardBrake: Int = 0,
    val hardAccel: Int = 0,
    val consumptionLpKm: Double = 0.0,
    val score: Int = 100,
    val lifetimeKm: Double = 0.0,
    val lifetimeTrips: Int = 0,
) {
    /** 等级。越温柔越靠前。 */
    val level: String
        get() = when {
            km < 0.3 -> "还没开始"
            score >= 92 -> "圣徒"
            score >= 82 -> "虔诚"
            score >= 70 -> "凡人"
            score >= 55 -> "顽劣"
            else -> "该告解了"
        }

    /** 一句话点评，给不想看数字的人。 */
    val verdict: String
        get() = when {
            km < 0.3 -> "还没跑起来，先别急着要评价。"
            overspeed >= 10 && avgKmh > 75 -> "油门踩得比祷告还急。限速是给人守的，不是给仪表看的。"
            hardBrake >= 6 -> "刹车踩得太频繁，前面的路你根本没在看，只看到前车的屁股。"
            overspeed == 0 && hardBrake <= 1 -> "一路规矩得让我挑不出话。……哼，别得意，我会继续盯着。"
            avgKmh < 45 -> "开得很稳，稳到有点慢，但稳总比快好。"
            else -> "还行。不算坏，但也没到能让我放心闭眼的地步。"
        }
}

object TruckCoach {

    private const val FILE = "truck_coach"
    private const val COOLDOWN_MS = 20_000L
    private const val EMIT_MS = 800L
    private const val SAVE_MS = 10_000L

    private var prefs: SharedPreferences? = null

    private val _alert = MutableStateFlow<CoachAlert?>(null)
    val alert: StateFlow<CoachAlert?> = _alert.asStateFlow()

    private val _profile = MutableStateFlow(DriveProfile())
    val profile: StateFlow<DriveProfile> = _profile.asStateFlow()

    private val _trips = MutableStateFlow<List<TripRecord>>(emptyList())
    val trips: StateFlow<List<TripRecord>> = _trips.asStateFlow()

    // ── 本次行程 ────────────────────────────
    private var startedAt = 0L
    private var lastAt = 0L
    private var lastSpeed = 0.0
    private var km = 0.0
    private var totalMs = 0L
    private var movingMs = 0L
    private var idleMs = 0L
    private var speedSum = 0.0
    private var speedCount = 0
    private var maxKmh = 0.0
    private var overspeedCount = 0
    private var overspeedMs = 0L
    private var hardBrake = 0
    private var hardAccel = 0
    private var revMs = 0L
    private var overLatch = false

    // ── 累计 ────────────────────────────────
    private var lifetimeKm = 0.0
    private var lifetimeTrips = 0

    private var lastEmitAt = 0L
    private var lastSaveAt = 0L
    private val lastAlertAt = mutableMapOf<String, Long>()

    fun attach(context: Context) {
        if (prefs != null) return
        val sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs = sp
        lifetimeKm = sp.getFloat("life_km", 0f).toDouble()
        lifetimeTrips = sp.getInt("life_trips", 0)
        _trips.value = loadTrips(sp)
        _profile.value = currentProfile()
    }

    /** 界面把提示放完 8 秒后自己收走。只收同一条，别把新来的也吞了。 */
    fun dismiss(id: String, at: Long) {
        if (_alert.value?.let { it.id == id && it.at == at } == true) _alert.value = null
    }

    /**
     * 每帧一次。runtime 在 IO 线程叫它，所以这里不能碰界面。
     */
    fun onFrame(prev: TruckSnapshot, next: TruckSnapshot, now: Long) {
        if (!next.hasVehicle) return

        if (startedAt == 0L) {
            startedAt = now
            lastAt = now
            lastSpeed = next.speedMs ?: 0.0
            return
        }

        val dt = now - lastAt
        if (dt <= 0L) return
        // 断线重连、卡帧之后别一口气把几秒的账全算上。
        val capped = dt.coerceAtMost(1500L)
        val dtSec = capped / 1000.0

        val v = next.speedMs ?: 0.0
        val kmh = abs(v) * 3.6
        val limit = next.navSpeedLimitKmh ?: 0.0
        val moving = kmh >= 3.0

        totalMs += capped
        if (moving) {
            movingMs += capped
            speedSum += kmh
            speedCount++
        } else {
            idleMs += capped
        }
        if (kmh > maxKmh) maxKmh = kmh

        // 里程：按这一帧的实际位移算，别用"上一帧速度 × 时间"凑，
        // 那样上下坡和地图缩放都会偏。
        val dx = (next.worldX ?: 0.0) - (prev.worldX ?: 0.0)
        val dz = (next.worldZ ?: 0.0) - (prev.worldZ ?: 0.0)
        val moved = kotlin.math.sqrt(dx * dx + dz * dz) / TruckGeo.MAP_SCALE

        // 世界坐标偶尔会跳（换视角、读档），跳超过 300 米就不算里程。
        if (moved in 0.05..300.0) km += moved
        else if (moving) km += abs(v) * dtSec / 1000.0

        // ── 超速 ─────────────────────────────
        if (limit > 1.0 && moving) {
            val over = kmh - limit
            if (over > 5.0) {
                overspeedMs += capped
                if (!overLatch) {
                    overLatch = true
                    overspeedCount++
                    fire(
                        "over", now,
                        if (over > 20.0) "限速 ${limit.roundToInt()}，你 ${kmh.roundToInt()}——超这么多，主都替你捏把汗。"
                        else "限速 ${limit.roundToInt()}，已经 ${kmh.roundToInt()} 了，松一点。",
                        if (over > 20.0) CoachLevel.SEVERE else CoachLevel.WARN,
                    )
                }
            } else if (over < 1.0) {
                overLatch = false
            }
        }

        // ── 急刹 / 急加速 ─────────────────────
        if (dtSec > 0.05 && lastSpeed >= 3.0) {
            val decel = (lastSpeed - v) / dtSec
            val accel = (v - lastSpeed) / dtSec
            if (decel >= 4.2) {
                hardBrake++
                fire("brake", now, "这一脚刹车太狠了（${decel.roundToInt()} m/s²）。前面又不是深渊。", CoachLevel.WARN)
            } else if (accel >= 2.6) {
                hardAccel++
                fire("accel", now, "踩这么急，油箱会心疼，我也会。", CoachLevel.INFO)
            }
        }

        // ── 转速贴红线 ────────────────────────
        val rpm = next.rpm ?: 0.0
        val rpmLimit = next.rpmLimit ?: 0.0
        if (rpmLimit > 100.0 && rpm > rpmLimit * 0.93) {
            revMs += capped
            fire("rev", now, "转速 ${rpm.roundToInt()}，快顶到红线了，升挡。", CoachLevel.WARN)
        }

        // ── 车本身的警告，只在跳出那一刻说一次 ──
        val fuelPct = next.fuelPercent
        if (fuelPct != null && fuelPct < 15.0) {
            fire("fuel", now, "油剩 ${fuelPct.roundToInt()}%，前面找加油站吧。", CoachLevel.WARN)
        }
        if (next.waterTemperatureWarning) {
            fire("water", now, "水温告警。靠边停，别硬撑。", CoachLevel.SEVERE)
        }
        if (next.brakeAirPressureWarning) {
            fire("air", now, "气压低。这车现在刹不住，慢下来。", CoachLevel.SEVERE)
        }
        if (next.adBlueWarning) {
            fire("adblue", now, "尿素低了，再开下去要限扭。", CoachLevel.WARN)
        }

        lastAt = now
        lastSpeed = v

        if (now - lastEmitAt >= EMIT_MS) {
            lastEmitAt = now
            _profile.value = currentProfile(next.consumptionLpKm ?: 0.0)
        }
        if (now - lastSaveAt >= SAVE_MS) {
            lastSaveAt = now
            save(false)
        }
    }

    /** 手动收工：把这一趟记进历史。里程太短的不记，免得全是 0.1 公里的记录。 */
    fun finishTrip() {
        val p = currentProfile()
        if (p.km >= 0.3) {
            val rec = TripRecord(
                startedAt = startedAt,
                minutes = totalMs / 60_000L,
                km = round1(p.km),
                avgKmh = round1(p.avgKmh),
                maxKmh = round1(p.maxKmh),
                overspeed = p.overspeed,
                hardBrake = p.hardBrake,
                score = p.score,
            )
            lifetimeKm += p.km
            lifetimeTrips += 1
            _trips.value = (listOf(rec) + _trips.value).take(30)
            save(true)
            fire("trip", System.currentTimeMillis(), "这一趟记下了：${round1(p.km)} km，${p.score} 分。", CoachLevel.INFO)
        }
        resetSession()
    }

    fun resetSession() {
        startedAt = 0L
        lastAt = 0L
        lastSpeed = 0.0
        km = 0.0
        totalMs = 0L
        movingMs = 0L
        idleMs = 0L
        speedSum = 0.0
        speedCount = 0
        maxKmh = 0.0
        overspeedCount = 0
        overspeedMs = 0L
        hardBrake = 0
        hardAccel = 0
        revMs = 0L
        overLatch = false
        _profile.value = currentProfile()
    }

    // ── 内部 ────────────────────────────────

    private fun fire(id: String, now: Long, text: String, level: CoachLevel) {
        val last = lastAlertAt[id] ?: 0L
        if (now - last < COOLDOWN_MS) return
        lastAlertAt[id] = now
        _alert.value = CoachAlert(id = id, text = text, level = level, at = now)
    }

    private fun currentProfile(consumption: Double = 0.0): DriveProfile {
        val avg = if (movingMs > 2000L) km / (movingMs / 3_600_000.0) else 0.0
        return DriveProfile(
            km = round1(km),
            minutes = totalMs / 60_000L,
            movingMinutes = movingMs / 60_000L,
            idleMinutes = idleMs / 60_000L,
            avgKmh = round1(if (avg.isFinite() && avg > 0.0) avg else if (speedCount > 0) speedSum / speedCount else 0.0),
            maxKmh = round1(maxKmh),
            overspeed = overspeedCount,
            overspeedSeconds = overspeedMs / 1000L,
            hardBrake = hardBrake,
            hardAccel = hardAccel,
            consumptionLpKm = round2(consumption),
            score = scoreOf(),
            lifetimeKm = round1(lifetimeKm + km),
            lifetimeTrips = lifetimeTrips,
        )
    }

    private fun scoreOf(): Int {
        if (km < 0.3) return 100
        var s = 100.0
        s -= min(overspeedCount * 2.5, 28.0)
        s -= min(overspeedMs / 1000.0 * 0.06, 18.0)
        s -= min(hardBrake * 2.2, 20.0)
        s -= min(hardAccel * 0.7, 8.0)
        s -= min(revMs / 1000.0 * 0.01, 6.0)
        return s.roundToInt().coerceIn(0, 100)
    }

    private fun save(withTrips: Boolean) {
        val sp = prefs ?: return
        val p = currentProfile()
        val e = sp.edit()
            .putFloat("life_km", (lifetimeKm + km).toFloat())
            .putInt("life_trips", lifetimeTrips)
        if (withTrips) e.putString("trips", encodeTrips(_trips.value))
        e.apply()
    }

    private fun encodeTrips(list: List<TripRecord>): String =
        list.joinToString("\n") { t ->
            listOf(
                t.startedAt, t.minutes, t.km, t.avgKmh, t.maxKmh, t.overspeed, t.hardBrake, t.score,
            ).joinToString("|")
        }

    private fun loadTrips(sp: SharedPreferences): List<TripRecord> {
        val raw = sp.getString("trips", null) ?: return emptyList()
        return raw.split("\n").mapNotNull { line ->
            val f = line.split("|")
            if (f.size < 8) return@mapNotNull null
            runCatching {
                TripRecord(
                    startedAt = f[0].toLong(),
                    minutes = f[1].toLong(),
                    km = f[2].toDouble(),
                    avgKmh = f[3].toDouble(),
                    maxKmh = f[4].toDouble(),
                    overspeed = f[5].toInt(),
                    hardBrake = f[6].toInt(),
                    score = f[7].toInt(),
                )
            }.getOrNull()
        }.take(30)
    }

    private fun round1(v: Double): Double = (v * 10).roundToInt() / 10.0

    private fun round2(v: Double): Double = (v * 100).roundToInt() / 100.0
}
