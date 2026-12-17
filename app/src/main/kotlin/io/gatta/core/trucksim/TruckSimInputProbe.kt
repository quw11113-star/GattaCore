package io.gatta.core.trucksim

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 探测 PC 那边实际注册了哪些输入通道。
 *
 * 为什么需要它：输入通道是**用户自己在 config.yaml 里注册**的，
 * 没注册的通道发过去只会静默返回 `false`，界面看不出区别。
 * 与其猜，不如直接问 `/api/rest/input/list` 拿真实注册表。
 *
 * 实测语义：
 * - `GET /api/rest/input/list` → `{"lblinker":"binary", ...}`，没注册就是空对象
 * - `GET /api/rest/input/press/<没注册的>` → body `false`，HTTP 200
 * - `GET /api/rest/input/press/<已注册的>` → body `true`，HTTP 200
 */
object TruckSimInputProbe {

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .callTimeout(3000, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 拉的清单：通道 id → 类型（binary / float）。 */
    data class Result(
        val channels: Map<String, String>,
        val error: String? = null,
    ) {
        val ok: Boolean get() = error == null
        fun has(id: String): Boolean = channels.containsKey(id)
    }

    suspend fun list(): Result = withContext(Dispatchers.IO) {
        val endpoint = TruckSimRuntime.currentEndpoint()
        if (endpoint.host.isBlank()) {
            return@withContext Result(emptyMap(), "还没连接过，没有地址")
        }
        runCatching {
            val request = Request.Builder()
                .url("http://${endpoint.host}:${endpoint.port}/api/rest/input/list")
                .header("Accept", "application/json")
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@use Result(emptyMap(), "HTTP ${response.code}")
                }
                val obj = runCatching {
                    json.parseToJsonElement(body) as? JsonObject
                }.getOrNull() ?: return@use Result(emptyMap(), "返回的不是 JSON：$body")

                val map = obj.entries.mapNotNull { (k, v) ->
                    val type = (v as? JsonPrimitive)?.content ?: return@mapNotNull null
                    k to type
                }.toMap()
                Result(map)
            }
        }.getOrElse { t ->
            Result(emptyMap(), t.message ?: "连不上")
        }
    }
}
