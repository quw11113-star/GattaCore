package io.gatta.core.trucksim

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * 在局域网里找正在跑 ETS2 + TruckTel 的那台电脑。
 *
 * 为什么需要它：DHCP 给的地址是会变的。今天 192.168.1.205，
 * 明天路由器重启可能就变 192.168.1.157。硬编码一个 IP 迟早连不上，
 * 所以这里扫一遍本机所在的 /24 网段，用 TruckTel 的 REST 接口握手确认。
 *
 * 判定依据不是"端口开着"，而是 `/api/rest/flat/game` 真的返回了
 * 带 `game.id` 的 JSON —— 别的服务恰好占着 8080 也不会被认成游戏。
 */
object TruckSimDiscovery {

    /** 扫描结果。 */
    data class Found(
        val endpoint: TruckSimEndpoint,
        val gameName: String?,
    )

    private val probeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(400, TimeUnit.MILLISECONDS)
            .readTimeout(1200, TimeUnit.MILLISECONDS)
            .callTimeout(1600, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    /** 并发上限，别把家用路由器打懵。 */
    private const val CONCURRENCY = 48

    /**
     * 扫一遍本机所在的局域网。
     *
     * @param preferredPort 上次用过的端口，优先试；再补上 8080。
     */
    suspend fun scan(preferredPort: Int = TruckSimPrefs.DEFAULT_PORT): Found? =
        withContext(Dispatchers.IO) {
            val prefixes = localClassCPrefixes()
            if (prefixes.isEmpty()) return@withContext null

            val ports = buildList {
                if (preferredPort in 1..65535) add(preferredPort)
                if (TruckSimPrefs.DEFAULT_PORT !in this) add(TruckSimPrefs.DEFAULT_PORT)
            }

            val hosts = prefixes.flatMap { prefix -> (1..254).map { "$prefix.$it" } }
            val gate = Semaphore(CONCURRENCY)

            coroutineScope {
                hosts.map { host ->
                    async {
                        gate.withPermit { probe(host, ports) }
                    }
                }.awaitAll().firstOrNull { it != null }
            }
        }

    /** 本机的 IPv4 所在 /24 前缀，例如 `192.168.31`。 */
    private fun localClassCPrefixes(): List<String> {
        return runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces())
                .filter { it.isUp && !it.isLoopback }
                .flatMap { nif -> Collections.list(nif.inetAddresses) }
                .filterIsInstance<Inet4Address>()
                .filter { !it.isLoopbackAddress }
                .mapNotNull { it.hostAddress }
                .mapNotNull { addr ->
                    val parts = addr.split('.')
                    if (parts.size == 4) "${parts[0]}.${parts[1]}.${parts[2]}" else null
                }
                .distinct()
        }.getOrDefault(emptyList())
    }

    private fun probe(host: String, ports: List<Int>): Found? {
        for (port in ports) {
            val found = probeOne(host, port)
            if (found != null) return found
        }
        return null
    }

    private fun probeOne(host: String, port: Int): Found? {
        val result = runCatching {
            val request = Request.Builder()
                .url("http://$host:$port/api/rest/flat/game")
                .header("Accept", "application/json")
                .build()
            probeClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body?.string() ?: return@use null
                if (!body.contains("game.id")) return@use null
                val name = Regex("\"game\\.name\"\\s*:\\s*\"([^\"]*)\"")
                    .find(body)?.groupValues?.getOrNull(1)
                Found(TruckSimEndpoint(host, port), name)
            }
        }
        return result.getOrNull()
    }
}
