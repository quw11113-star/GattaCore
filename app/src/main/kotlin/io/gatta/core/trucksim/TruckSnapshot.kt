package io.gatta.core.trucksim

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 一帧游戏遥测的快照。
 *
 * 键名、类型、单位全部对照 TruckTel 官方文档 doc/api.md 逐个核对过
 * （备份里留了一份 api.md）。单位保持 SCS 原样，绝不在这里偷偷改数——
 * 上一版就是把 m/s 当 km/h 显示，你开到 100 它非说 30。
 *
 * 换算只在 [TruckSnapshot] 的派生属性里做，一眼能看出来。
 */
data class TruckSnapshot(
    val gameName: String? = null,
    val paused: Boolean = false,
    val connectedOnce: Boolean = false,

    // ── 动力总成 ──────────────────────────────
    /** m/s，SCS 原始单位；倒车为负 */
    val speedMs: Double? = null,
    /** 转速，rpm */
    val rpm: Double? = null,
    /** 最大转速，仪表盘红区用 */
    val rpmLimit: Double? = null,
    /** 变速箱当前档；>0 前进、0 空挡、<0 倒挡 */
    val gear: Int? = null,
    /** 仪表盘显示档位，和 [gear] 可能不同（自动挡会显示 A 之类） */
    val displayedGear: Int? = null,

    // ── 资源 ─────────────────────────────────
    /** 升 */
    val fuel: Double? = null,
    /** 升 */
    val fuelCapacity: Double? = null,
    /** km */
    val fuelRangeKm: Double? = null,
    /** L/km */
    val consumptionLpKm: Double? = null,
    val fuelWarning: Boolean = false,

    /** 升 */
    val adBlue: Double? = null,
    val adBlueCapacity: Double? = null,
    val adBlueWarning: Boolean = false,

    /** 机油压力，psi */
    val oilPressure: Double? = null,
    val oilPressureWarning: Boolean = false,
    /** 机油温度，℃ */
    val oilTemperature: Double? = null,

    /** 水温，℃ */
    val waterTemperature: Double? = null,
    val waterTemperatureWarning: Boolean = false,
    /** 水温报警阈值，℃（静态配置） */
    val waterTemperatureThreshold: Double? = null,

    /** 刹车气罐气压，psi */
    val brakeAirPressure: Double? = null,
    val brakeAirPressureWarning: Boolean = false,
    val brakeAirPressureEmergency: Boolean = false,
    /** 气压报警阈值，psi（静态配置） */
    val brakeAirPressureThreshold: Double? = null,
    /** 刹车温度，℃ */
    val brakeTemperature: Double? = null,

    /** 电瓶电压，V */
    val batteryVoltage: Double? = null,
    val batteryVoltageWarning: Boolean = false,

    // ── 灯光与开关 ────────────────────────────
    val lightParking: Boolean = false,
    val lightLowBeam: Boolean = false,
    val lightHighBeam: Boolean = false,
    val lightBrake: Boolean = false,
    val lightReverse: Boolean = false,
    val blinkerLeft: Boolean = false,
    val blinkerRight: Boolean = false,
    val hazardWarning: Boolean = false,
    val beacon: Boolean = false,
    val wipers: Boolean = false,
    val brakeParking: Boolean = false,

    /** 定速巡航设定速度，m/s；0 表示没开 */
    val cruiseControlMs: Double? = null,

    // ── 磨损（0..1，越大越坏） ──────────────────
    val wearEngine: Double? = null,
    val wearTransmission: Double? = null,
    val wearCabin: Double? = null,

    /** 里程表，km */
    val odometerKm: Double? = null,

    // ── 导航 ─────────────────────────────────
    /** 到导航终点的剩余距离，米 */
    val navDistanceM: Double? = null,
    /** 预计到达剩余时间，秒 */
    val navTimeS: Double? = null,
    /** 限速，m/s */
    val navSpeedLimitMs: Double? = null,

    // ── 活儿 ─────────────────────────────────
    val cargo: String? = null,
    val cargoMassKg: Double? = null,
    val srcCity: String? = null,
    val srcCompany: String? = null,
    val dstCity: String? = null,
    val dstCompany: String? = null,
    val plannedKm: Double? = null,
    val income: Long? = null,

    // ── 世界 ─────────────────────────────────
    val worldX: Double? = null,
    val worldY: Double? = null,
    val worldZ: Double? = null,
    /** 单位制的朝向，0..1 对应 0..360 度 */
    val headingUnit: Double? = null,

    /** 滤波后的帧率 */
    val fps: Double? = null,

    /** 最近一次收到数据的系统时间戳，毫秒 */
    val updatedAt: Long = 0L,
) {
    /** 速度换算成 km/h —— 这是给人看的那一个。 */
    val speedKmh: Double? get() = speedMs?.let { kotlin.math.abs(it) * 3.6 }

    /** 带方向的 km/h：倒车为负，仪表盘要显示 R。 */
    val signedSpeedKmh: Double? get() = speedMs?.let { it * 3.6 }

    val headingDeg: Double?
        get() = headingUnit?.let { ((it * 360.0) % 360.0 + 360.0) % 360.0 }

    val fuelPercent: Double?
        get() {
            val f = fuel ?: return null
            val cap = fuelCapacity ?: return null
            if (cap <= 0.0) return null
            return (f / cap * 100.0).coerceIn(0.0, 100.0)
        }

    val adBluePercent: Double?
        get() {
            val a = adBlue ?: return null
            val cap = adBlueCapacity ?: return null
            if (cap <= 0.0) return null
            return (a / cap * 100.0).coerceIn(0.0, 100.0)
        }

    /** 转速占比 0..1，用来画指针弧。 */
    val rpmRatio: Double?
        get() {
            val r = rpm ?: return null
            val lim = rpmLimit?.takeIf { it > 0.0 } ?: 2500.0
            return (r / lim).coerceIn(0.0, 1.0)
        }

    /** 水温在仪表盘上的占比：以 40℃ 为底、阈值顶满。 */
    val waterRatio: Double?
        get() {
            val t = waterTemperature ?: return null
            val top = waterTemperatureThreshold?.takeIf { it > 40.0 } ?: 120.0
            return ((t - 40.0) / (top - 40.0)).coerceIn(0.0, 1.0)
        }

    /** 气压占比：以紧急阈值为 0、正常约为 120% 报警阈值。 */
    val airPressureRatio: Double?
        get() {
            val p = brakeAirPressure ?: return null
            val low = brakeAirPressureThreshold?.takeIf { it > 0.0 } ?: 69.6
            val span = low * 1.2
            return ((p - low * 0.4) / span).coerceIn(0.0, 1.0)
        }

    val cruiseControlKmh: Double? get() = cruiseControlMs?.let { it * 3.6 }

    val navSpeedLimitKmh: Double? get() = navSpeedLimitMs?.let { it * 3.6 }

    /** 有没有真的在跑（有车数据）。主菜单里只有 game.* 和 frame.*。 */
    val hasVehicle: Boolean get() = rpm != null || worldX != null

    /** 三类告警合并成一个列表，抬头那排指示灯直接照着点亮。 */
    val warnings: List<String>
        get() = buildList {
            if (fuelWarning) add("油量低")
            if (adBlueWarning) add("尿素低")
            if (waterTemperatureWarning) add("水温高")
            if (oilPressureWarning) add("机油压力低")
            if (brakeAirPressureWarning) add("气压低")
            if (brakeAirPressureEmergency) add("紧急制动")
            if (batteryVoltageWarning) add("电瓶")
        }

    companion object {
        /**
         * 把一帧 JSON 合并进旧快照。缺失的键保持原值——
         * TruckTel 的 delta 通道只推变化的键，不能整份覆盖。
         */
        fun merge(old: TruckSnapshot, obj: JsonObject, now: Long = System.currentTimeMillis()): TruckSnapshot {
            fun d(key: String): Double? =
                (obj[key] as? JsonPrimitive)?.doubleOrNull

            fun i(key: String): Int? =
                (obj[key] as? JsonPrimitive)?.intOrNull

            fun b(key: String): Boolean? =
                (obj[key] as? JsonPrimitive)?.booleanOrNull

            fun s(key: String): String? =
                (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

            val placement = (obj["truck.world.placement"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }

            var next = old.copy(
                gameName = s("game.name") ?: old.gameName,
                paused = b("frame.paused") ?: old.paused,

                speedMs = d("truck.speed") ?: old.speedMs,
                rpm = d("truck.engine.rpm") ?: old.rpm,
                rpmLimit = d("truck.rpm.limit") ?: old.rpmLimit,
                gear = i("truck.engine.gear") ?: old.gear,
                displayedGear = i("truck.displayed.gear") ?: old.displayedGear,

                fuel = d("truck.fuel.amount") ?: old.fuel,
                fuelCapacity = d("truck.fuel.capacity") ?: old.fuelCapacity,
                fuelRangeKm = d("truck.fuel.range") ?: old.fuelRangeKm,
                consumptionLpKm = d("truck.fuel.consumption.average") ?: old.consumptionLpKm,
                fuelWarning = b("truck.fuel.warning") ?: old.fuelWarning,

                adBlue = d("truck.adblue") ?: old.adBlue,
                adBlueCapacity = d("truck.adblue.capacity") ?: old.adBlueCapacity,
                adBlueWarning = b("truck.adblue.warning") ?: old.adBlueWarning,

                oilPressure = d("truck.oil.pressure") ?: old.oilPressure,
                oilPressureWarning = b("truck.oil.pressure.warning") ?: old.oilPressureWarning,
                oilTemperature = d("truck.oil.temperature") ?: old.oilTemperature,

                waterTemperature = d("truck.water.temperature") ?: old.waterTemperature,
                waterTemperatureWarning = b("truck.water.temperature.warning") ?: old.waterTemperatureWarning,
                waterTemperatureThreshold = d("truck.water.temperature.warning.threshold")
                    ?: old.waterTemperatureThreshold,

                brakeAirPressure = d("truck.brake.air.pressure") ?: old.brakeAirPressure,
                brakeAirPressureWarning = b("truck.brake.air.pressure.warning") ?: old.brakeAirPressureWarning,
                brakeAirPressureEmergency = b("truck.brake.air.pressure.emergency")
                    ?: old.brakeAirPressureEmergency,
                brakeAirPressureThreshold = d("truck.brake.air.pressure.warning.threshold")
                    ?: old.brakeAirPressureThreshold,
                brakeTemperature = d("truck.brake.temperature") ?: old.brakeTemperature,

                batteryVoltage = d("truck.battery.voltage") ?: old.batteryVoltage,
                batteryVoltageWarning = b("truck.battery.voltage.warning") ?: old.batteryVoltageWarning,

                lightParking = b("truck.light.parking") ?: old.lightParking,
                lightLowBeam = b("truck.light.beam.low") ?: old.lightLowBeam,
                lightHighBeam = b("truck.light.beam.high") ?: old.lightHighBeam,
                lightBrake = b("truck.light.brake") ?: old.lightBrake,
                lightReverse = b("truck.light.reverse") ?: old.lightReverse,
                blinkerLeft = b("truck.light.lblinker") ?: old.blinkerLeft,
                blinkerRight = b("truck.light.rblinker") ?: old.blinkerRight,
                hazardWarning = b("truck.hazard.warning") ?: old.hazardWarning,
                beacon = b("truck.light.beacon") ?: old.beacon,
                wipers = b("truck.wipers") ?: old.wipers,
                brakeParking = b("truck.brake.parking") ?: old.brakeParking,

                cruiseControlMs = d("truck.cruise_control") ?: old.cruiseControlMs,

                wearEngine = d("truck.wear.engine") ?: old.wearEngine,
                wearTransmission = d("truck.wear.transmission") ?: old.wearTransmission,
                wearCabin = d("truck.wear.cabin") ?: old.wearCabin,
                odometerKm = d("truck.odometer") ?: old.odometerKm,

                navDistanceM = d("truck.navigation.distance") ?: old.navDistanceM,
                navTimeS = d("truck.navigation.time") ?: old.navTimeS,
                navSpeedLimitMs = d("truck.navigation.speed.limit") ?: old.navSpeedLimitMs,

                cargo = s("job.cargo") ?: old.cargo,
                cargoMassKg = d("job.cargo.mass") ?: old.cargoMassKg,
                srcCity = s("job.source.city") ?: old.srcCity,
                srcCompany = s("job.source.company") ?: old.srcCompany,
                dstCity = s("job.destination.city") ?: old.dstCity,
                dstCompany = s("job.destination.company") ?: old.dstCompany,
                plannedKm = d("job.planned_distance.km") ?: old.plannedKm,
                income = d("job.income")?.toLong() ?: old.income,

                fps = d("frame.fps_filtered") ?: old.fps,
                updatedAt = now,
            )

            if (placement != null && placement.size >= 4) {
                next = next.copy(
                    worldX = placement[0],
                    worldY = placement[1],
                    worldZ = placement[2],
                    headingUnit = placement[3],
                )
            }
            return next
        }
    }
}
