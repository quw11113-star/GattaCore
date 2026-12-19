package io.gatta.core.data.repository

import io.gatta.core.agent.model.AgentHttpClient
import io.gatta.core.data.model.ProviderAuthModes
import io.gatta.core.data.model.ProviderSetting
import io.gatta.core.data.model.ProviderTypes
import io.gatta.core.data.model.runtimeProviderType
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.json.JSONTokener

/** 额度入口的三种形态：NONE 不渲染，SUPPORTED 正常查，NO_VENDOR_API 渲染但只说明没有接口。 */
internal enum class ApiQuotaMode { NONE, SUPPORTED, NO_VENDOR_API }

/**
 * 一次额度查询的快照。金额统一按 CNY 元显示，币种由 currency 决定符号，
 * 中转站把美元额度按汇率 1 记成人民币，这里不做换算。
 */
internal data class ApiQuotaSnapshot(
    val providerId: String,
    val providerName: String,
    val accountLimit: Double?,
    val accountUsed: Double?,
    val accountRemaining: Double?,
    val keyRemaining: Double?,
    val keyName: String?,
    val keyUnlimited: Boolean,
    val fetchedAt: Long,
    val error: String?,
    val currency: String = "CNY",
    val note: String? = null,
) {
    val hasAccount: Boolean get() = accountRemaining != null
    val hasKey: Boolean get() = keyRemaining != null && !keyUnlimited
    val displayable: Boolean get() = hasAccount || hasKey
}

/**
 * 按厂商分派的只读额度查询。
 *
 * 官方直连（路径与字段都取自各家文档，2026-11 实测存在）：
 * - DeepSeek    `GET /user/balance`           -> balance_infos[].total_balance，CNY 优先
 * - Kimi/Moonshot `GET /v1/users/me/balance`  -> data.available_balance，附 voucher/cash
 * - 硅基流动    `GET /v1/user/info`           -> data.balance，附 chargeBalance
 * - 阶跃星辰    `GET /v1/accounts/balance`    -> data 内 balance/available/remaining
 * - OpenRouter  `GET /api/v1/credits`         -> data.total_credits - data.total_usage（美元）
 *
 * 中转站（one-api / new-api 系）走原有三件套：
 * - `GET /v1/dashboard/billing/subscription` -> hard_limit_usd 是总额度
 * - `GET /v1/dashboard/billing/usage`        -> total_usage 是已用 × 100
 * - `GET /api/usage/token/`                  -> total_available 是额度点，500000 = 1 元
 *
 * baseUrl 常常自带 `/v1`，拼接口会撞成 `/v1/v1/...`，所以根地址先去尾 `/v1` 试一次，
 * 不成立再用原样地址兜底，两种部署都能命中。
 *
 * 智谱、MiniMax、阿里百炼、美团 LongCat、小米 MiMo 没有公开余额接口，
 * 这些厂商照常渲染入口，明细里直说要去控制台看，不假装查得到。
 */
internal object ApiQuotaRepository {
    const val AUTO_REFRESH_MS = 5 * 60_000L
    private const val MIN_INTERVAL_MS = 20_000L
    private const val POINTS_PER_YUAN = 500_000.0

    private val mutex = Mutex()
    private val _state = MutableStateFlow<ApiQuotaSnapshot?>(null)
    val state: StateFlow<ApiQuotaSnapshot?> = _state.asStateFlow()

    private val client: OkHttpClient by lazy {
        AgentHttpClient.client.newBuilder()
            .callTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    @Volatile private var lastKey = ""
    @Volatile private var lastAttemptAt = 0L
    @Volatile private var lastFailure: String? = null

    private enum class Vendor {
        RELAY, DEEPSEEK, MOONSHOT, SILICONFLOW, STEPFUN, OPENROUTER,
        BIGMODEL, MINIMAX, BAILIAN, LONGCAT, MIMO,
    }

    /** 入口的显示策略：只有 API key 模式的 OpenAI 兼容站点才有余额可查。 */
    fun quotaMode(provider: ProviderSetting?): ApiQuotaMode {
        if (provider == null) return ApiQuotaMode.NONE
        if (provider.authMode != ProviderAuthModes.API_KEY) return ApiQuotaMode.NONE
        if (provider.apiKey.isBlank()) return ApiQuotaMode.NONE
        if (provider.runtimeProviderType != ProviderTypes.OPENAI_COMPATIBLE) return ApiQuotaMode.NONE
        return when (vendorOf(provider)) {
            Vendor.BIGMODEL, Vendor.MINIMAX, Vendor.BAILIAN, Vendor.LONGCAT, Vendor.MIMO ->
                ApiQuotaMode.NO_VENDOR_API
            else -> ApiQuotaMode.SUPPORTED
        }
    }

    fun supports(provider: ProviderSetting?): Boolean = quotaMode(provider) == ApiQuotaMode.SUPPORTED

    suspend fun refresh(provider: ProviderSetting?, force: Boolean = false): ApiQuotaSnapshot? {
        if (quotaMode(provider) == ApiQuotaMode.NONE) {
            _state.value = null
            return null
        }
        val target = provider!!
        val key = target.id + "|" + target.baseUrl + "|" + target.apiKey.hashCode()
        val now = System.currentTimeMillis()
        if (!force && key == lastKey && now - lastAttemptAt < MIN_INTERVAL_MS) return _state.value
        return mutex.withLock {
            val again = System.currentTimeMillis()
            if (!force && key == lastKey && again - lastAttemptAt < MIN_INTERVAL_MS) return@withLock _state.value
            lastKey = key
            lastAttemptAt = again
            val snapshot = withContext(Dispatchers.IO) { fetch(target) }
            _state.value = snapshot
            snapshot
        }
    }

    private class Raw {
        var limit: Double? = null
        var used: Double? = null
        var remaining: Double? = null
        var keyRemaining: Double? = null
        var keyName: String? = null
        var unlimited: Boolean = false
        var currency: String = "CNY"
        var note: String? = null
        var error: String? = null
        val hasValue: Boolean get() = remaining != null || keyRemaining != null
    }

    private fun fetch(provider: ProviderSetting): ApiQuotaSnapshot {
        val vendor = vendorOf(provider)
        val notice = noVendorApiNotice(vendor)
        if (notice != null) {
            return ApiQuotaSnapshot(
                providerId = provider.id,
                providerName = provider.name,
                accountLimit = null,
                accountUsed = null,
                accountRemaining = null,
                keyRemaining = null,
                keyName = null,
                keyUnlimited = false,
                fetchedAt = System.currentTimeMillis(),
                error = notice,
            )
        }

        val roots = rootsOf(provider.baseUrl)
        val apiKey = provider.apiKey
        val primary = when (vendor) {
            Vendor.DEEPSEEK -> probeDeepSeek(roots, apiKey)
            Vendor.MOONSHOT -> probeMoonshot(roots, apiKey)
            Vendor.SILICONFLOW -> probeSiliconFlow(roots, apiKey)
            Vendor.STEPFUN -> probeStepFun(roots, apiKey)
            Vendor.OPENROUTER -> probeOpenRouter(provider.baseUrl, apiKey)
            else -> Raw()
        }
        val relay = if (primary.hasValue) null else probeRelay(roots, apiKey)
        val chosen = when {
            primary.hasValue -> primary
            relay != null && relay.hasValue -> relay
            primary.error != null -> primary
            relay != null && relay.error != null -> relay
            else -> Raw().apply { error = "额度接口无数据" }
        }

        return ApiQuotaSnapshot(
            providerId = provider.id,
            providerName = provider.name,
            accountLimit = chosen.limit,
            accountUsed = chosen.used,
            accountRemaining = chosen.remaining,
            keyRemaining = chosen.keyRemaining,
            keyName = chosen.keyName,
            keyUnlimited = chosen.unlimited,
            fetchedAt = System.currentTimeMillis(),
            error = chosen.error,
            currency = chosen.currency,
            note = chosen.note,
        )
    }

    private fun probeDeepSeek(roots: List<String>, apiKey: String): Raw {
        val json = firstJson(roots, "/user/balance", apiKey)
            ?: return Raw().apply { error = "余额接口不可用：" + failureText() }
        val infos = json.optJSONArray("balance_infos")
        if (infos == null || infos.length() == 0) return Raw().apply { error = "余额接口无数据" }
        val entries = (0 until infos.length()).mapNotNull { infos.optJSONObject(it) }
        val picked = entries.firstOrNull { it.optString("currency").equals("CNY", true) }
            ?: entries.firstOrNull()
            ?: return Raw().apply { error = "余额接口无数据" }
        val cur = picked.optString("currency").ifBlank { "CNY" }.uppercase(Locale.US)
        val granted = picked.numberByAny("granted_balance")
        val topped = picked.numberByAny("topped_up_balance")
        return Raw().apply {
            remaining = picked.numberByAny("total_balance")
            currency = cur
            note = listOfNotNull(
                granted?.let { "赠金 " + formatMoney(it, cur) },
                topped?.let { "充值 " + formatMoney(it, cur) },
            ).joinToString(" · ").ifBlank { null }
            if (remaining == null) error = "余额字段缺失：" + picked.toString().take(80)
        }
    }

    private fun probeMoonshot(roots: List<String>, apiKey: String): Raw {
        val json = firstJson(roots, "/v1/users/me/balance", apiKey)
            ?: return Raw().apply { error = "余额接口不可用：" + failureText() }
        val data = json.optJSONObject("data") ?: json
        val available = data.numberByAny("available_balance", "balance")
        val voucher = data.numberByAny("voucher_balance")
        val cash = data.numberByAny("cash_balance")
        return Raw().apply {
            remaining = available
            note = listOfNotNull(
                voucher?.let { "代金券 " + formatMoney(it, "CNY") },
                cash?.let { "现金 " + formatMoney(it, "CNY") },
            ).joinToString(" · ").ifBlank { null }
            if (available == null) error = "余额字段缺失：" + data.toString().take(80)
        }
    }

    private fun probeSiliconFlow(roots: List<String>, apiKey: String): Raw {
        val json = firstJson(roots, "/v1/user/info", apiKey)
            ?: return Raw().apply { error = "余额接口不可用：" + failureText() }
        val data = json.optJSONObject("data") ?: json
        val balance = data.numberByAny("balance", "totalBalance", "total_balance")
        val charge = data.numberByAny("chargeBalance", "charge_balance")
        return Raw().apply {
            remaining = balance
            note = charge?.let { "充值 " + formatMoney(it, "CNY") }
            if (balance == null) error = "余额字段缺失：" + data.toString().take(80)
        }
    }

    private fun probeStepFun(roots: List<String>, apiKey: String): Raw {
        val json = firstJson(roots, "/v1/accounts/balance", apiKey)
            ?: return Raw().apply { error = "余额接口不可用：" + failureText() }
        val data = json.optJSONObject("data") ?: json
        val available = data.numberByAny(
            "available", "balance", "remaining", "remainingBalance", "available_balance",
        )
        return Raw().apply {
            remaining = available
            if (available == null) error = "余额字段缺失：" + data.toString().take(80)
        }
    }

    private fun probeOpenRouter(baseUrl: String, apiKey: String): Raw {
        val origin = originOf(baseUrl)
        if (origin.isEmpty()) return Raw().apply { error = "无法解析 baseUrl" }
        val json = safe<JSONObject> { getJson(origin + "/api/v1/credits", apiKey) }
            ?: return Raw().apply { error = "余额接口不可用：" + failureText() }
        val data = json.optJSONObject("data") ?: json
        val total = data.numberByAny("total_credits", "totalCredits")
        val used = data.numberByAny("total_usage", "totalUsage")
        return Raw().apply {
            limit = total
            this.used = used
            remaining = if (total != null && used != null) total - used else null
            currency = "USD"
            if (remaining == null) error = "余额字段缺失：" + data.toString().take(80)
        }
    }

    private fun probeRelay(roots: List<String>, apiKey: String): Raw {
        val raw = Raw()
        var error: String? = null

        val subscription = firstJson(roots, "/v1/dashboard/billing/subscription", apiKey)
        if (subscription != null) {
            raw.limit = subscription.numberOrNull("hard_limit_usd")
        } else {
            error = "总额度接口不可用：" + failureText()
        }

        firstJson(roots, "/v1/dashboard/billing/usage", apiKey)?.let { json ->
            raw.used = json.numberOrNull("total_usage")?.div(100.0)
        }

        firstJson(roots, "/api/usage/token/", apiKey)?.let { json ->
            val data = json.optJSONObject("data") ?: json
            raw.unlimited = data.optBoolean("unlimited_quota", false)
            raw.keyRemaining = data.numberOrNull("total_available")?.div(POINTS_PER_YUAN)
            raw.keyName = data.optString("name", "").ifBlank { data.optString("token_name", "") }.ifBlank { null }
        }

        raw.remaining = if (raw.limit != null && raw.used != null) raw.limit!! - raw.used!! else null
        if (!raw.hasValue && error != null) raw.error = error
        return raw
    }

    private fun noVendorApiNotice(vendor: Vendor): String? = when (vendor) {
        Vendor.BIGMODEL -> "智谱开放平台没有余额接口，请到 open.bigmodel.cn 控制台查看"
        Vendor.MINIMAX -> "MiniMax 没有余额接口，请到 platform.minimaxi.com 控制台查看"
        Vendor.BAILIAN -> "阿里百炼没有余额接口，请到百炼控制台的资源包页查看"
        Vendor.LONGCAT -> "美团 LongCat 没有余额接口，请到 longcat.chat 控制台查看"
        Vendor.MIMO -> "小米 MiMo 没有余额接口，请到开放平台控制台查看"
        else -> null
    }

    private fun vendorOf(provider: ProviderSetting): Vendor {
        val host = hostOf(provider.baseUrl)
        val source = provider.sourceType.lowercase(Locale.US)
        return when {
            source == "deepseek" || host.contains("deepseek") -> Vendor.DEEPSEEK
            source == "moonshot" || host.contains("moonshot") || host.contains("kimi") -> Vendor.MOONSHOT
            source == "siliconflow" || host.contains("siliconflow") -> Vendor.SILICONFLOW
            source == "stepfun" || host.contains("stepfun") -> Vendor.STEPFUN
            source == "openrouter" || host.contains("openrouter") -> Vendor.OPENROUTER
            source == "bigmodel" || host.contains("bigmodel") || host.contains("zhipu") -> Vendor.BIGMODEL
            source == "minimax" || host.contains("minimax") -> Vendor.MINIMAX
            source == "bailian" || host.contains("dashscope") || host.contains("aliyuncs") -> Vendor.BAILIAN
            host.contains("longcat") || source.contains("meituan") -> Vendor.LONGCAT
            source == "mimo" || host.contains("xiaomi") || host.contains("mimo") -> Vendor.MIMO
            else -> Vendor.RELAY
        }
    }

    /** 去尾 `/v1` 的裸根优先，原样地址兜底。 */
    private fun rootsOf(baseUrl: String): List<String> {
        val raw = baseUrl.trim().trimEnd('/')
        if (raw.isEmpty()) return emptyList()
        val bare = raw.removeSuffix("/v1")
        return if (bare == raw) listOf(raw) else listOf(bare, raw)
    }

    private fun hostOf(baseUrl: String): String {
        val trimmed = baseUrl.trim()
        if (!trimmed.contains("://")) return trimmed.substringBefore('/').lowercase(Locale.US)
        return trimmed.substringAfter("://").substringBefore('/').substringBefore('?').lowercase(Locale.US)
    }

    private fun originOf(baseUrl: String): String {
        val trimmed = baseUrl.trim()
        val scheme = trimmed.substringBefore("://", "")
        if (scheme.isEmpty()) return ""
        val rest = trimmed.substringAfter("://")
        val authority = rest.substringBefore('/').substringBefore('?')
        if (authority.isEmpty()) return ""
        return scheme + "://" + authority
    }

    private fun firstJson(roots: List<String>, path: String, apiKey: String): JSONObject? {
        for (root in roots) {
            val json = safe<JSONObject?> { getJson(root + path, apiKey) }
            if (json != null) return json
        }
        return null
    }

    private fun getJson(url: String, apiKey: String): JSONObject {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP " + response.code + " " + body.take(120))
            }
            return parseJsonObject(body)
        }
    }

    /**
     * 站点常把数字写成裸 token 或字符串，JSONObject 的 optDouble 遇到字符串会抛异常，
     * 这里先按宽松方式解析一遍，保持原始 token 的形态，取数时再自己转。
     */
    private fun parseJsonObject(raw: String): JSONObject {
        val body = raw.trim()
        if (body.isEmpty()) throw IllegalStateException("空响应")
        var text = body
        if (text.startsWith("data:")) {
            text = text.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("data:") }
                .map { it.removePrefix("data:").trim() }
                .lastOrNull { it != "[DONE]" && it.isNotEmpty() }
                ?: throw IllegalStateException("空响应")
        }
        return JSONTokener(text).nextValue() as? JSONObject
            ?: throw IllegalStateException("响应不是 JSON 对象：" + text.take(60))
    }

    private fun JSONObject.numberOrNull(key: String): Double? {
        if (!has(key) || isNull(key)) return null
        val raw = get(key)
        val value = when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.trim().toDoubleOrNull()
            else -> null
        }
        return value?.takeIf { it.isFinite() }
    }

    /** 字段名各家写法不一：先精确，再忽略大小写与下划线找一遍。 */
    private fun JSONObject.numberByAny(vararg names: String): Double? {
        for (name in names) numberOrNull(name)?.let { return it }
        val keys = keys().asSequence().toList()
        for (name in names) {
            val needle = name.replace("_", "").lowercase(Locale.US)
            val match = keys.firstOrNull { it.replace("_", "").lowercase(Locale.US) == needle }
            if (match != null) numberOrNull(match)?.let { return it }
        }
        return null
    }

    private inline fun <T> safe(block: () -> T): T? =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            lastFailure = describe(error)
            null
        }

    private fun failureText(): String = lastFailure?.takeIf { it.isNotBlank() } ?: "无响应"

    private fun describe(error: Throwable): String {
        val name = error::class.java.simpleName
        val text = error.message.orEmpty().trim()
        return if (text.isEmpty()) name else text.take(140)
    }
}

/** 金额格式化，currency 为 USD 时用 $，其余按元。 */
internal fun formatMoney(value: Double, currency: String = "CNY"): String {
    val symbol = if (currency.equals("USD", ignoreCase = true)) "$" else "¥"
    return if (Math.abs(value) >= 10_000.0) {
        String.format(Locale.US, "%s%.1f万", symbol, value / 10_000.0)
    } else {
        String.format(Locale.US, "%s%.1f", symbol, value)
    }
}
