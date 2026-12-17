package io.gatta.core.trucksim

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/** 连接状态。UI 只需要知道这四种区别。 */
enum class TruckLinkState { IDLE, CONNECTING, LIVE, LOST }

/** 轨迹上的一个点，世界坐标原始值。 */
data class TrailPoint(val x: Double, val z: Double)

/**
 * 欧卡副驾驶的数据管。
 *
 * 一路开一个 WebSocket 到 TruckTel 的 delta 通道，把每帧的键值变化合并进
 * [TruckSnapshot]。断线自己重连，不吵用户。
 *
 * 节流：游戏 60fps，每帧都往 StateFlow 里塞会把 Compose 重组打满；
 * 这里做成 10Hz 出快照，轨迹照旧逐帧记。
 */
object TruckSimRuntime {

    private const val TAG = "TruckSim"
    private const val EMIT_INTERVAL_MS = 100L
    private const val RECONNECT_DELAY_MS = 3000L
    private const val TRAIL_MIN_STEP = 25.0
    private const val TRAIL_MAX_POINTS = 3000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private var client: OkHttpClient? = null
    private var socket: WebSocket? = null
    private var connectJob: Job? = null
    private var host: String = ""
    private var port: Int = 8080

    private var pending = TruckSnapshot()
    private var lastEmitAt = 0L

    private val _state = MutableStateFlow(TruckSnapshot())
    val state: StateFlow<TruckSnapshot> = _state.asStateFlow()

    private val _link = MutableStateFlow(TruckLinkState.IDLE)
    val link: StateFlow<TruckLinkState> = _link.asStateFlow()

    private val _trail = MutableStateFlow<List<TrailPoint>>(emptyList())
    val trail: StateFlow<List<TrailPoint>> = _trail.asStateFlow()

    /** 当前连接目标，用于 UI 显示。 */
    private val _target = MutableStateFlow("")
    val target: StateFlow<String> = _target.asStateFlow()

    /** 给输入通道用的当前地址；还没连过就是空的。 */
    fun currentEndpoint(): TruckSimEndpoint =
        TruckSimEndpoint(host, port)

    fun attach(context: Context) {
        TruckCoach.attach(context.applicationContext)
        val prefs = TruckSimPrefs.read(context)
        if (host == prefs.host && port == prefs.port && socket != null) return
        reconnectTo(prefs.host, prefs.port)
    }

    fun reconnectTo(newHost: String, newPort: Int) {
        val cleanHost = newHost.trim().ifBlank { "192.168.1.10" }
        val cleanPort = if (newPort in 1..65535) newPort else 8080
        if (cleanHost == host && cleanPort == port && socket != null) return

        host = cleanHost
        port = cleanPort
        _target.value = "ws://$host:$port"
        stopSocket()
        _link.value = TruckLinkState.CONNECTING
        connectJob?.cancel()
        connectJob = scope.launch { connectLoop() }
    }

    fun stop() {
        connectJob?.cancel()
        connectJob = null
        stopSocket()
        _link.value = TruckLinkState.IDLE
    }

    fun clearTrail() {
        _trail.value = emptyList()
    }

    /**
     * 兜底松开某个输入通道。
     *
     * 界面被关掉、旋钮被销毁的时候用——当时候选协程作用域已经没了，
     * 但这个「松手」必须发出去，否则车窗会一直开到底。
     * 走 Runtime 自己的后台作用域，跟界面生命周期无关。
     */
    fun releaseInput(inputId: String) {
        scope.launch {
            runCatching { TruckSimInput.release(inputId) }
        }
    }

    private fun stopSocket() {
        runCatching { socket?.close(1000, "by user") }
        socket = null
    }

    private fun clientOrCreate(): OkHttpClient =
        client ?: OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
            .also { client = it }

    private suspend fun connectLoop() {
        while (true) {
            if (socket != null) {
                _link.value = TruckLinkState.LIVE
                delay(1000)
                continue
            }
            _link.value = TruckLinkState.CONNECTING
            val url = "ws://$host:$port/api/ws/delta/flat/"
            val request = try {
                Request.Builder().url(url).build()
            } catch (t: Throwable) {
                Log.w(TAG, "bad url: $url", t)
                _link.value = TruckLinkState.LOST
                delay(RECONNECT_DELAY_MS)
                continue
            }

            clientOrCreate().newWebSocket(request, listener)
            delay(500)

            // 等握手结果；失败就退避重来。
            var waited = 0L
            while (socket == null && waited < 6000L) {
                delay(200)
                waited += 200
            }
            if (socket == null) {
                _link.value = TruckLinkState.LOST
                delay(RECONNECT_DELAY_MS)
            }
        }
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            socket = webSocket
            _link.value = TruckLinkState.LIVE
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
            ingest(obj)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.w(TAG, "socket failed: ${t.message}")
            if (socket === webSocket) socket = null
            _link.value = TruckLinkState.LOST
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (socket === webSocket) socket = null
            _link.value = TruckLinkState.LOST
        }
    }

    private fun ingest(obj: JsonObject) {
        val now = System.currentTimeMillis()
        val prev = pending
        pending = TruckSnapshot.merge(pending, obj, now)
            .copy(connectedOnce = true)

        // 每一帧都先让教练看一遍：它要算加速度，不能按 10Hz 的出帧节奏采样。
        TruckCoach.onFrame(prev, pending, now)
        appendTrail(pending)

        if (now - lastEmitAt >= EMIT_INTERVAL_MS) {
            lastEmitAt = now
            _state.value = pending
        }
    }

    private fun appendTrail(s: TruckSnapshot) {
        val x = s.worldX ?: return
        val z = s.worldZ ?: return
        val current = _trail.value
        val last = current.lastOrNull()
        if (last != null) {
            val dx = x - last.x
            val dz = z - last.z
            if (dx * dx + dz * dz < TRAIL_MIN_STEP * TRAIL_MIN_STEP) return
        }
        val next = if (current.size >= TRAIL_MAX_POINTS) {
            current.subList(current.size - TRAIL_MAX_POINTS + 1, current.size).toMutableList()
        } else {
            current.toMutableList()
        }
        next.add(TrailPoint(x, z))
        _trail.value = next
    }
}
