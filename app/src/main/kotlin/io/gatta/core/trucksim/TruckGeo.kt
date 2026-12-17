package io.gatta.core.trucksim

import kotlin.math.cos
import kotlin.math.pow

/**
 * 游戏世界坐标 → 真实经纬度。
 *
 * SCS 的坐标系：X 向东，Z 向南（负为北），单位是米。
 * 地图相对现实缩了 19 倍，所以先除 19 还原成真实米，再做等距投影。
 *
 * 原点这次是拿实测数据校准过的：2026-11-07 车停在 Parma，
 * truck.world.placement = (-30095.802, ·, 36874.397)，
 * Parma 真实坐标 44.8015 N / 10.3279 E，反推世界 (0,0) 落在
 * 44.818934 N / 10.347958 E。
 *
 * 上一版用的是社区流传的 Erfurt 原点，实际偏了六百多公里——
 * 所以地图上永远只有一条轨迹，因为车根本不在那条路上。
 *
 * 这仍然是近似投影：局部几十公里内准，跨几百公里会渐渐偏，
 * 因为 SCS 用平面米制，地球是圆的。换到别的城市再拿一次实测值重校原点即可。
 */
object TruckGeo {

    /** 地图相对现实的比例（1:19）。里程和坐标换算都要用它，所以放公开。 */
    const val MAP_SCALE = 19.0

    /** 世界坐标 (0,0) 对应的纬度。Parma 实测反推。 */
    private const val ORIGIN_LAT = 44.818934

    /** 世界坐标 (0,0) 对应的经度。Parma 实测反推。 */
    private const val ORIGIN_LON = 10.347958

    private const val METERS_PER_DEG_LAT = 111320.0

    /** 经度方向每度多少米——按原点纬度取余弦，局部够用。 */
    private val metersPerDegLon = METERS_PER_DEG_LAT * cos(Math.toRadians(ORIGIN_LAT))

    fun toLatLon(worldX: Double, worldZ: Double): Pair<Double, Double> {
        val realX = worldX / MAP_SCALE
        val realZ = worldZ / MAP_SCALE
        val lat = ORIGIN_LAT - realZ / METERS_PER_DEG_LAT
        val lon = ORIGIN_LON + realX / metersPerDegLon
        return lat to lon
    }

    /**
     * 这一级缩放下一个屏幕像素大约多少米。
     *
     * Web 墨卡托：赤道周长 / 2^z / 256 像素，再乘纬度余弦。
     * 画比例尺用，不求导航级精度。
     */
    fun metersPerPixel(lat: Double, zoom: Int): Double {
        val z = zoom.coerceIn(1, 22)
        return 156543.03392804097 * cos(Math.toRadians(lat)) / 2.0.pow(z)
    }
}
