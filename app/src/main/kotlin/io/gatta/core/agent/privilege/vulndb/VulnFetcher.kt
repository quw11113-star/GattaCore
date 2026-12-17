package io.gatta.core.agent.privilege.vulndb

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * 漏洞库网络更新层：从可信源拉取在野利用条目并落到 fetched 层（VulnDb.saveFetched）。
 *
 * 设计纪律（与 OpportunityScanner 同源）：
 * 1. 网络数据永远按「外部数据」处理：只收关键字过滤后的 Android 生态条目，
 *    字段逐项清洗，单条坏数据跳过，不拖垮整批；
 * 2. fetched 层不降级覆盖 builtin/manual：builtin 已有更全资料的同 CVE 直接跳过；
 * 3. 阻塞式实现，调用方必须放 IO 线程（GUI 用 withContext(Dispatchers.IO)）；
 * 4. 匹配层对 fetched(kev) 条目只给 POSSIBLE 不给 EXACT——粗匹配不许吹成精确结论（VulnDb.match）。
 *
 * 自定义 rawlist 源（自有 JSON 清单）暂未开放：等「漏洞库管理」GUI 稳定后在
 * 本 object 加 fetchRawList(url, originTag)，复用 VulnDb 的解码路径，避免两套字段映射漂移。
 */
internal object VulnFetcher {

    private const val KEV_URL =
        "https://www.cisa.gov/sites/default/files/feeds/known_exploited_vulnerabilities.json"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_RESPONSE_BYTES = 16L * 1024 * 1024

    /** 只收 Android 生态相关条目，不往库里灌无关产品。 */
    private val KEYWORDS = arrayOf(
        "android", "samsung", "qualcomm", "mediatek", "snapdragon",
        "exynos", "pixel", "oneplus", "xiaomi", "galaxy",
    )

    private val CVE_ID = Regex("CVE-\\d{4}-\\d{4,}")

    internal data class FetchResult(
        val ok: Boolean,
        /** 如 kev-2026.11.20；失败为 null。 */
        val originTag: String?,
        val saved: Int,
        /** 与 builtin/manual 重复或 id 异常而跳过的条数。 */
        val skipped: Int,
        val totalKev: Int,
        val error: String?,
    )

    /**
     * 拉取 CISA KEV 全量 → 过滤 Android 相关 → 转换为 VulnEntry → 落 fetched 层。
     * 整个 fetched.json 按 originTag 整体替换（VulnDb.saveFetched 语义）。
     */
    fun fetchKev(context: Context): FetchResult = runCatching {
        val text = httpGet(KEV_URL)
        val root = JSONObject(text)
        val catalogVersion = root.optString("catalogVersion").ifBlank { "unknown" }
        val vulns = root.optJSONArray("vulnerabilities") ?: JSONArray()

        val existingIds = VulnDb.all(context).map { it.id }.toHashSet()
        val entries = mutableListOf<VulnDb.VulnEntry>()
        var skipped = 0

        for (i in 0 until vulns.length()) {
            val v = vulns.optJSONObject(i) ?: continue
            val cve = v.optString("cveID").trim()
            if (!CVE_ID.matches(cve)) {
                skipped++
                continue
            }
            val vendor = v.optString("vendorProject").trim()
            val product = v.optString("product").trim()
            val name = v.optString("vulnerabilityName").trim()
            val desc = v.optString("shortDescription").trim()
            val blob = "$vendor $product $name $desc".lowercase()
            if (KEYWORDS.none { it in blob }) continue

            // builtin/manual 已有同 CVE（信息更全、带 PoC 指路）：跳过，不让薄条目覆盖厚条目。
            val bareId = cve.lowercase()
            if ("kev-$bareId" in existingIds || bareId in existingIds) {
                skipped++
                continue
            }

            entries += convert(cve, vendor, product, name, desc, v)
        }

        val originTag = "kev-$catalogVersion"
        VulnDb.saveFetched(context, entries, originTag)
        FetchResult(true, originTag, entries.size, skipped, vulns.length(), null)
    }.getOrElse {
        FetchResult(false, null, 0, 0, 0, it.message ?: it.javaClass.simpleName)
    }

    /** KEV 字段 → VulnEntry。type/severity 按关键词推断，in-wild 条目基础分 critical。 */
    private fun convert(
        cve: String,
        vendor: String,
        product: String,
        name: String,
        desc: String,
        v: JSONObject,
    ): VulnDb.VulnEntry {
        val blob = "$vendor $product $name".lowercase()
        val dateAdded = v.optString("dateAdded").trim().ifBlank { null }
        val requiredAction = v.optString("requiredAction").trim()
        val kevNotes = v.optString("notes").trim()

        val type = when {
            "kernel" in blob -> "kernel_escalation"
            "qualcomm" in blob || "mediatek" in blob || "snapdragon" in blob ||
                "adreno" in blob || "chipset" in blob || "gpu" in blob || "modem" in blob -> "driver_escalation"
            "privilege escalation" in blob || "sandbox" in blob ||
                "framework" in blob || "runtime" in blob -> "sandbox_escape"
            else -> "other"
        }
        val severity = when {
            "information disclosure" in blob || "info disclosure" in blob -> "medium"
            "privilege escalation" in blob || "remote code execution" in blob ||
                "sandbox escape" in blob -> "critical"
            else -> "high"
        }

        val socPlatforms = buildList {
            if ("qualcomm" in blob || "snapdragon" in blob || "adreno" in blob) addAll(listOf("qualcomm", "qcom"))
            if ("mediatek" in blob || "mtk" in blob) addAll(listOf("mediatek", "mtk"))
            if ("exynos" in blob) add("exynos")
        }
        val manufacturers = buildList {
            val vendorLower = vendor.lowercase()
            if (vendorLower.isNotBlank() && vendorLower != "android") add(vendorLower)
            if ("pixel" in blob && "google" !in this) add("google")
        }

        // KEV notes 里通常埋着官方公告/NVD 链接，抽出来做 references。
        val references = Regex("https?://[^\\s\"']+").findAll(kevNotes)
            .map { it.value.trimEnd(',', ';') }
            .distinct()
            .toList()

        return VulnDb.VulnEntry(
            id = "kev-${cve.lowercase()}",
            title = "$cve $vendor $product（KEV 在野利用）",
            type = type,
            severity = severity,
            affected = VulnDb.VulnAffected(
                manufacturers = manufacturers,
                socPlatforms = socPlatforms,
            ),
            prerequisites = "KEV 在野利用（dateAdded ${dateAdded ?: "未知"}）；" +
                "产品 ${vendor.ifBlank { "?" }} / ${product.ifBlank { "?" }}；" +
                "修复状态与适用范围以厂商公告为准",
            description = desc.ifBlank { name },
            exploitHint = if (requiredAction.isBlank()) {
                "CISA KEV 在册条目；无行动细节，查厂商公告。"
            } else {
                "CISA KEV 行动建议：${requiredAction.take(160)}"
            },
            references = references,
            source = "fetched",
            addedAt = dateAdded,
        )
    }

    /** 朴素 HTTP GET，带超时与体积上限；KEV 约 1.6 MB，上限 16 MB 防异常源撑爆内存。 */
    private fun httpGet(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "GattaCore-VulnDb/1.0")
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code from $url")
            val raw = conn.inputStream
            val stream = if (conn.contentEncoding?.contains("gzip", ignoreCase = true) == true) {
                GZIPInputStream(raw)
            } else {
                raw
            }
            val out = StringBuilder()
            val buf = CharArray(8 * 1024)
            var total = 0L
            InputStreamReader(stream, Charsets.UTF_8).use { reader ->
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_RESPONSE_BYTES) throw IllegalStateException("response too large")
                    out.append(buf, 0, n)
                }
            }
            return out.toString()
        } finally {
            conn.disconnect()
        }
    }
}
