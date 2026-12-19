package io.gatta.core.data.update

import java.io.IOException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** GitHub 最新 Release 信息，[version] 已去掉 tag 的 v 前缀。 */
internal data class AppLatestRelease(
    val version: String,
    val url: String,
)

/**
 * 应用更新检查：优先通过 GitHub Releases 网页 302 重定向提取最新 tag（不受 REST API
 * 匿名 60 次/小时 IP 限流影响），失败时再回退到 GitHub REST API。
 *
 * 版本号遵循发版流程的 v 前缀 + 点分数字约定（v3.0.6），比较按段进行：两段都是数字时
 * 按数值比较，否则按字符串比较。当前版本的构建类型后缀（-debug）与 CI 构建元数据（+提交号）不参与比较。
 * 所有网络与响应错误统一抛 [IOException]，由调用方提示。
 */
internal object AppUpdateChecker {

    fun fetchLatest(): AppLatestRelease {
        val redirectFailure = runCatching { fetchLatestViaRedirect() }
        redirectFailure.getOrNull()?.let { return it }

        val apiFailure = runCatching { fetchLatestViaApi() }
        apiFailure.getOrNull()?.let { return it }

        val redirectMsg = redirectFailure.exceptionOrNull()?.message ?: "unknown"
        val apiMsg = apiFailure.exceptionOrNull()?.message ?: "unknown"
        throw IOException("检查更新失败（网页重定向：$redirectMsg；API：$apiMsg）", apiFailure.exceptionOrNull())
    }

    internal fun parseReleaseFromRedirectUrl(locationUrl: String): AppLatestRelease? {
        val raw = locationUrl.trim()
        if (raw.isEmpty()) return null
        val fullUrl = when {
            raw.startsWith("https://") || raw.startsWith("http://") -> raw
            raw.startsWith("/") -> "https://github.com$raw"
            else -> return null
        }
        val marker = "/releases/tag/"
        val idx = fullUrl.indexOf(marker)
        if (idx < 0) return null
        val cleanUrl = fullUrl.substringBefore('#').substringBefore('?').trimEnd('/')
        val encodedTag = cleanUrl.substring(idx + marker.length).substringBefore('/').trim()
        if (encodedTag.isEmpty()) return null
        val decodedTag = runCatching {
            URLDecoder.decode(encodedTag, StandardCharsets.UTF_8.name())
        }.getOrDefault(encodedTag).trim()
        val version = decodedTag.removePrefix("v").removePrefix("V").trim()
        if (version.isEmpty()) return null
        return AppLatestRelease(version = version, url = cleanUrl)
    }

    private fun fetchLatestViaRedirect(): AppLatestRelease {
        // 先发 HEAD 请求节省流量；若服务端或代理返回 405/非重定向，再试 GET。
        val headReq = Request.Builder()
            .url(WEB_LATEST_RELEASE_URL)
            .head()
            .header("User-Agent", USER_AGENT)
            .build()
        var lastError = "未返回有效 Release 重定向"
        noRedirectClient.newCall(headReq).execute().use { response ->
            val location = response.header("Location").orEmpty()
            parseReleaseFromRedirectUrl(location)?.let { return it }
            parseReleaseFromRedirectUrl(response.request.url.toString())?.let { return it }
            lastError = "HEAD HTTP ${response.code}"
        }

        val getReq = Request.Builder()
            .url(WEB_LATEST_RELEASE_URL)
            .get()
            .header("User-Agent", USER_AGENT)
            .build()
        noRedirectClient.newCall(getReq).execute().use { response ->
            val location = response.header("Location").orEmpty()
            parseReleaseFromRedirectUrl(location)?.let { return it }
            parseReleaseFromRedirectUrl(response.request.url.toString())?.let { return it }
            throw IOException("GET HTTP ${response.code}（前次：$lastError）")
        }
    }

    private fun fetchLatestViaApi(): AppLatestRelease {
        val request = Request.Builder()
            .url(LATEST_RELEASE_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("GitHub Release 请求失败（HTTP ${response.code}）")
            }
            val json = runCatching { JSONObject(response.body.string()) }
                .getOrElse { throw IOException("GitHub Release 响应不是有效 JSON", it) }
            val tag = json.optString("tag_name").trim()
            val url = json.optString("html_url").trim()
            if (tag.isEmpty() || url.isEmpty()) {
                throw IOException("GitHub Release 响应缺少 tag_name/html_url")
            }
            return AppLatestRelease(version = tag.removePrefix("v").removePrefix("V"), url = url)
        }
    }

    fun isNewer(latest: String, current: String): Boolean {
        val latestParts = latest.removePrefix("v").removePrefix("V").split('.')
        val currentParts =
            current.removePrefix("v").removePrefix("V").substringBefore('+').substringBefore('-').split('.')
        for (index in 0 until maxOf(latestParts.size, currentParts.size)) {
            val latestPart = latestParts.getOrNull(index) ?: "0"
            val currentPart = currentParts.getOrNull(index) ?: "0"
            val latestNumber = latestPart.toIntOrNull()
            val currentNumber = currentPart.toIntOrNull()
            if (latestNumber != null && currentNumber != null) {
                if (latestNumber != currentNumber) return latestNumber > currentNumber
            } else {
                val compared = latestPart.compareTo(currentPart)
                if (compared != 0) return compared > 0
            }
        }
        return false
    }

    private val client by lazy {
        io.gatta.core.agent.model.AgentHttpClient.client.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private val noRedirectClient by lazy {
        client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private const val WEB_LATEST_RELEASE_URL = "https://github.com/quw11113-star/GattaCore/releases/latest"
    private const val LATEST_RELEASE_URL = "https://api.github.com/repos/quw11113-star/GattaCore/releases/latest"
    private const val USER_AGENT = "Gatta-Update-Checker"
}
