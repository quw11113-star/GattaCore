package io.gatta.core.ui.screens.trucksim

import io.gatta.core.AppStrings
import io.gatta.core.R
import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.trucksim.TruckGeo
import io.gatta.core.trucksim.TruckSimRuntime
import io.gatta.core.trucksim.TruckSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * OSM 地图。
 *
 * 三件事：底图、车、轨迹。
 *
 * 这一版修的是上次那个洞——上回瓦片的加载范围只按AppStrings.get(R.string.tmap_000)算，
 * 完全不看拖到哪儿了，所以一拖就露出空白而且永远补不上。现在
 * 屏幕中心 = 车的位置减去平移量，加载范围跟着屏幕中心走。
 *
 * 另外加了AppStrings.get(R.string.tmap_001)：默认车钉在屏幕中心，一拖就松手变自由，
 * 右上角给一个AppStrings.get(R.string.tmap_002)，点一下回到钉住状态。
 *
 * 经纬度换算见 [TruckGeo]，已经按 Parma 实测校准过原点。
 */
@Composable
internal fun TruckMap(snapshot: TruckSnapshot) {
    val tileCache = remember { LruCache<String, ImageBitmap>(256) }
    var zoom by remember { mutableFloatStateOf(14f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var follow by remember { mutableStateOf(true) }
    var revision by remember { mutableIntStateOf(0) }
    var tileCount by remember { mutableIntStateOf(0) }
    var tileRound by remember { mutableIntStateOf(0) }
    val trail by TruckSimRuntime.trail.collectAsState()

    val ctx = LocalContext.current
    LaunchedEffect(Unit) { TileNet.init(ctx) }

    val hasPos = snapshot.worldX != null && snapshot.worldZ != null
    val (lat, lon) = if (hasPos) {
        TruckGeo.toLatLon(snapshot.worldX!!, snapshot.worldZ!!)
    } else {
        // 校准过的原点（Parma 实测反推），不是社区流传的 Erfurt 原点。
        // 用错原点会让车偏六百多公里，看起来像AppStrings.get(R.string.tmap_003)。
        44.818934 to 10.347958
    }

    val zoomInt = zoom.roundToInt().coerceIn(3, 17)
    val scale = 2.0.pow((zoom - zoomInt).toDouble())
    val tilePx = 256.0 * scale

    val carPx = lonToTileX(lon, zoomInt) * 256.0
    val carPy = latToTileY(lat, zoomInt) * 256.0

    // pan 是屏幕像素，除以 scale 才是瓦片像素。屏幕中心指向哪儿，决定要拉哪些图。
    val viewPx = carPx - pan.x / scale
    val viewPy = carPy - pan.y / scale

    val baseX = floor(viewPx / 256.0).toInt()
    val baseY = floor(viewPy / 256.0).toInt()

    LaunchedEffect(zoomInt, baseX, baseY) {
        // 由内向外排队：先中心 3×3 立刻出图，再慢慢补到 9×9。
        // 以前只拉 ±2，可屏幕一放大就要 ±4，四边永远空着。
        val offsets = mutableListOf<Pair<Int, Int>>()
        for (dx in -4..4) for (dy in -4..4) {
            offsets.add(dx to dy)
        }
        offsets.sortBy { abs(it.first) + abs(it.second) }

        withContext(Dispatchers.IO) {
            for ((dx, dy) in offsets) {
                val x = baseX + dx
                val y = baseY + dy
                val key = "$zoomInt/$x/$y"
                if (tileCache.get(key) != null) continue
                val bmp = TileNet.fetch(zoomInt, x, y) ?: continue
                withContext(Dispatchers.Main) {
                    tileCache.put(key, bmp)
                    tileCount++
                    revision++
                }
            }
            withContext(Dispatchers.Main) { tileRound++ }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // 圆角 + 边界裁剪。少了这一句，拖动时车标会画到框外面去，
                // 因为 Compose 的 Canvas 默认不裁剪超出自身边界的内容。
                .clip(RoundedCornerShape(10.dp))
                .background(DashPanelHi),
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    .pointerInput(Unit) {
                        detectTransformGestures { _, panChange, zoomChange, _ ->
                            if (panChange.getDistance() > 2f) follow = false
                            pan += panChange
                            zoom = (zoom * zoomChange).coerceIn(3f, 17f)
                        }
                    },
            ) {
                revision // 缓存更新后重绘

                val w = size.width
                val h = size.height

                if (!hasPos) {
                    drawIntoCanvas { c ->
                        val p = android.graphics.Paint().apply {
                            color = android.graphics.Color.argb(120, 138, 148, 166)
                            textSize = 32f
                            isAntiAlias = true
                        }
                        c.nativeCanvas.drawText(AppStrings.get(R.string.tmap_004), w / 2 - 96f, h / 2 + 10f, p)
                    }
                    return@Canvas
                }

                // 车在屏幕上的位置；跟随的时候正好是正中。
                val originX = w / 2 + pan.x
                val originY = h / 2 + pan.y

                val halfTilesX = ceil(w / 2 / tilePx).toInt() + 1
                val halfTilesY = ceil(h / 2 / tilePx).toInt() + 1

                for (dx in -halfTilesX..halfTilesX) {
                    for (dy in -halfTilesY..halfTilesY) {
                        val tx = baseX + dx
                        val ty = baseY + dy
                        val bmp = tileCache.get("$zoomInt/$tx/$ty") ?: continue
                        val sx = (originX + (tx * 256.0 - carPx) * scale).toFloat()
                        val sy = (originY + (ty * 256.0 - carPy) * scale).toFloat()
                        drawImage(
                            image = bmp,
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(bmp.width, bmp.height),
                            dstOffset = IntOffset(sx.roundToInt(), sy.roundToInt()),
                            dstSize = IntSize(tilePx.roundToInt(), tilePx.roundToInt()),
                            filterQuality = FilterQuality.Low,
                            colorFilter = NightTint,
                        )
                    }
                }

                if (tileCount == 0) {
                    drawIntoCanvas { c ->
                        val p = android.graphics.Paint().apply {
                            color = android.graphics.Color.argb(160, 255, 170, 90)
                            textSize = 26f
                            isAntiAlias = true
                        }
                        c.nativeCanvas.drawText(
                            if (tileRound == 0) AppStrings.get(R.string.tmap_005) else AppStrings.get(R.string.tmap_006),
                            20f,
                            h - 36f,
                            p,
                        )
                    }
                }

                // 轨迹
                if (trail.size >= 2) {
                    val path = Path()
                    var started = false
                    for (p in trail) {
                        val (tLat, tLon) = TruckGeo.toLatLon(p.x, p.z)
                        val px = lonToTileX(tLon, zoomInt) * 256.0
                        val py = latToTileY(tLat, zoomInt) * 256.0
                        val sx = (originX + (px - carPx) * scale).toFloat()
                        val sy = (originY + (py - carPy) * scale).toFloat()
                        if (!started) {
                            path.moveTo(sx, sy)
                            started = true
                        } else {
                            path.lineTo(sx, sy)
                        }
                    }
                    drawPath(path = path, color = DashAmber, style = Stroke(width = 3f))
                }

                // 车
                val heading = snapshot.headingDeg ?: 0.0
                val rad = Math.toRadians(heading)
                val len = 24f
                val wing = 10f

                val tipX = originX + (sin(rad) * len).toFloat()
                val tipY = originY - (cos(rad) * len).toFloat()
                val leftX = originX + (sin(rad + 2.5) * wing).toFloat()
                val leftY = originY - (cos(rad + 2.5) * wing).toFloat()
                val rightX = originX + (sin(rad - 2.5) * wing).toFloat()
                val rightY = originY - (cos(rad - 2.5) * wing).toFloat()

                val arrow = Path().apply {
                    moveTo(tipX, tipY)
                    lineTo(leftX, leftY)
                    lineTo(rightX, rightY)
                    close()
                }
                drawPath(arrow, DashBlue)
                drawCircle(color = Color.White, radius = 4f, center = Offset(originX, originY))
            }

            // 限速（左上）
            snapshot.navSpeedLimitKmh?.takeIf { it > 1.0 }?.let { limit ->
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .background(Color(0xFFE8E8E8), RoundedCornerShape(20.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    BasicText(
                        text = AppStrings.get(R.string.tmap_007, limit.roundToInt()),
                        style = TextStyle(
                            fontSize = 11.sp,
                            color = Color(0xFF14181F),
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                }
            }

            // 拖动之后才出现。AppStrings.get(R.string.tmap_008)比AppStrings.get(R.string.tmap_009)两个字直白。
            if (!follow) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .background(DashBlue.copy(alpha = 0.92f), RoundedCornerShape(8.dp))
                        .clickable {
                            follow = true
                            pan = Offset.Zero
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    BasicText(
                        text = AppStrings.get(R.string.tmap_010),
                        style = TextStyle(fontSize = 11.sp, color = Color.White, fontWeight = FontWeight.Medium),
                    )
                }
            }

            // 左下：比例尺。别小看这一行，看不清自己在几级缩放下，就没法判断
            // AppStrings.get(R.string.tmap_011)。
            val mpp = TruckGeo.metersPerPixel(lat, zoomInt) / scale
            val barMeters = mpp * 90.0
            BasicText(
                text = scaleLabel(barMeters) + AppStrings.get(R.string.tmap_012, zoomInt),
                style = TextStyle(fontSize = 9.sp, color = DashInkDim),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp),
            )

            BasicText(
                text = if (trail.isNotEmpty()) AppStrings.get(R.string.tmap_013, trail.size) else AppStrings.get(R.string.tmap_014),
                style = TextStyle(fontSize = 9.sp, color = DashInkDim),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp),
            )
        }
    }
}

private fun scaleLabel(meters: Double): String = when {
    meters >= 1000 -> "${(meters / 1000 * 10).roundToInt() / 10.0} km"
    meters >= 100 -> "${(meters / 100).roundToInt() * 100} m"
    else -> "${(meters / 10).roundToInt() * 10} m"
}

/**
 * 瓦片源。
 *
 * 官方 tile.openstreetmap.org 在国内是 DNS 投毒到 Facebook + Fastly 的 SNI 阻断，
 * 换 DoH 拿真 IP 直连也是 000，这条路救不回来。
 * 改走德国 OSM 分会的独立服务器 tile.openstreetmap.de —— 实测 200、真图、没墙。
 * 几个主机轮着试，谁成功就钉住谁。
 */
private object TileNet {
    private val HOSTS = arrayOf(
        "tile.openstreetmap.de",
        "a.tile.openstreetmap.de",
        "b.tile.openstreetmap.de",
        "c.tile.openstreetmap.de",
    )

    private val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    @Volatile private var withCache: OkHttpClient? = null
    @Volatile private var hostIdx = 0

    /** 32 MB 磁盘缓存，免得每次重进地图都重新下一遍。 */
    fun init(ctx: Context) {
        if (withCache != null) return
        synchronized(this) {
            if (withCache != null) return
            runCatching {
                val dir = File(ctx.cacheDir, "osm_tiles")
                dir.mkdirs()
                withCache = base.newBuilder()
                    .cache(Cache(dir, 32L * 1024 * 1024))
                    .build()
            }
        }
    }

    fun fetch(z: Int, x: Int, y: Int): ImageBitmap? {
        val client = withCache ?: base
        for (i in HOSTS.indices) {
            val idx = (hostIdx + i) % HOSTS.size
            val bmp = tryOne(client, HOSTS[idx], z, x, y)
            if (bmp != null) {
                hostIdx = idx
                return bmp
            }
        }
        return null
    }

    private fun tryOne(client: OkHttpClient, host: String, z: Int, x: Int, y: Int): ImageBitmap? =
        runCatching {
            val req = Request.Builder()
                .url("https://$host/$z/$x/$y.png")
                .header("User-Agent", "GattaCore-TruckSim/1.1 (Android; personal dashboard)")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val bytes = resp.body?.bytes() ?: return@use null
                // 高德那种 124 字节的空白占位图就是这种，别当瓦片用。
                if (bytes.size < 512) return@use null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }
        }.getOrNull()
}

/**
 * OSM 是米白底 + 深色线，直接贴进深色驾驶舱像块灯箱。
 * 反相后变成深底浅线，正好是夜间仪表的观感。
 */
private val NightTint = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            -0.90f, 0f, 0f, 0f, 232f,
            0f, -0.90f, 0f, 0f, 226f,
            0f, 0f, -0.90f, 0f, 214f,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)

private fun lonToTileX(lon: Double, z: Int): Double {
    val n = (1 shl z).toDouble()
    return (lon + 180.0) / 360.0 * n
}

private fun latToTileY(lat: Double, z: Int): Double {
    val n = (1 shl z).toDouble()
    val rad = lat * PI / 180.0
    return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * n
}
