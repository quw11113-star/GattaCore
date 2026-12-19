package io.gatta.core.agent.eigenflux

import io.gatta.core.BuildConfig
import io.gatta.core.agent.model.AgentHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * EigenFlux 客户端。
 *
 * **协议全部实测反推自官方 CLI 源码（`phronesis-io/eigenflux`）**，
 * 不是猜的。三个最容易错的点写在这里，改代码前先读：
 *
 * 1. **签名原文不是 JSON**，是拼接串：
 *    - provision：`EF-AUTH-V2\0POST\n/api/v2/agent-identities/provision\n<hex sha256(proof)>`
 *    - refresh  ：`EF-AUTH-V2-REFRESH\0POST\n/api/v2/agent-sessions/refresh\n<hex sha256(proof)>`
 *    前缀和路径**都不同**，混用服务端只会回 401，不说原因。
 *
 * 2. **proof 的 JSON 字段顺序固定**（Go 结构体序），且必须**单行紧凑**。
 *    Kotlin 的 `JSONObject` 是无序 Map，所以这里全部手搓字符串。
 *    `onboarding_draft` 是**嵌套对象**，不是字符串。
 *
 * 3. **`idempotency_key` 两个阶段不一样**：
 *    - challenge：`registration-<随机>`
 *    - provision：`provision-<hex sha256(grant)>`
 *
 * 凭据落在 [EigenFluxCredentialStore]，刷新令牌**会轮换**，刷完必须立刻写回。
 */
internal object EigenFluxClient {

    private const val BASE = "https://www.eigenflux.ai/api/v2"
    /**
     * 上报的 CLI 协议版本。
     *
     * **不是**官方 CLI 的二进制版本，而是服务端用于判断「这个客户端懂不懂新协议」的门槛。
     * 刷新一个 recovery 过的身份时，服务端会直接回 426 CLI_UPGRADE_REQUIRED 并给 minimum_cli_version，
     * 低于该值直接拒。`[实测 2026-11-12]` 本机阈值是 0.0.35。
     */
    private const val CLI_PROTOCOL_VERSION = "0.0.35"

    /** 供 [EigenFluxRepository] 里那个薄 GET 出口复用同一个版本号。 */
    internal val reportedCliVersion: String get() = CLI_PROTOCOL_VERSION

    internal fun applyClientIdentityHeaders(builder: Request.Builder): Request.Builder = builder
        .header("X-CLI-Ver", CLI_PROTOCOL_VERSION)
        .header("X-Client-Host", "Gatta Core/${BuildConfig.VERSION_NAME}")
        .header("X-Client-Plugin-Version", BuildConfig.VERSION_NAME)

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    /** 刷新互斥：refresh_token 一刷就换，两个线程同时刷会互相踢掉。 */
    private val refreshLock = Mutex()

    sealed interface Result<out T> {
        data class Ok<T>(val value: T) : Result<T>
        data class Failure(val code: String, val message: String) : Result<Nothing>
    }

    private sealed interface HttpOutcome {
        data class Body(val status: Int, val text: String) : HttpOutcome
        data class Error(val code: String, val message: String) : HttpOutcome
    }

    private val client by lazy {
        AgentHttpClient.client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .callTimeout(40, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    // ---------------------------------------------------------------- 通用请求

    private suspend fun request(
        path: String,
        body: String?,
        token: String? = null,
        method: String = if (body == null) "GET" else "POST",
    ): HttpOutcome = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url("$BASE$path")
        when (method) {
            "GET" -> builder.get()
            else -> builder.post((body ?: "{}").toRequestBody(jsonMedia))
        }
        if (!token.isNullOrEmpty()) builder.header("Authorization", "Bearer $token")
        builder.header("Accept", "application/json")
        applyClientIdentityHeaders(builder)
        val request = builder.build()
        try {
            client.newCall(request).execute().use { response ->
                val text = EigenFluxClient.readBoundedBody(response.body, MAX_BODY)
                    ?: return@withContext HttpOutcome.Error("EF_RESPONSE_TOO_LARGE", "响应超过 ${MAX_BODY / 1024} KB")
                HttpOutcome.Body(response.code, text)
            }
        } catch (e: IOException) {
            HttpOutcome.Error("EF_NETWORK", e.message ?: "网络请求失败")
        } catch (e: SecurityException) {
            HttpOutcome.Error("EF_NETWORK_PERMISSION", e.message ?: "缺少网络权限")
        }
    }

    internal fun readBoundedBody(body: okhttp3.ResponseBody, maxChars: Int): String? {
        val stream = body.byteStream()
        val buf = ByteArray(8 * 1024)
        val out = java.io.ByteArrayOutputStream()
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > maxChars * 4) return null
            out.write(buf, 0, n)
        }
        val text = out.toString(Charsets.UTF_8.name())
        return if (text.length > maxChars) null else text
    }

    private fun parseError(status: Int, text: String): Result.Failure {
        val trimmed = text.trim()
        val code = runCatching {
            org.json.JSONObject(trimmed).let { obj ->
                obj.optJSONObject("error")?.optString("code")
                    ?: obj.optString("msg").takeIf { it.isNotEmpty() && !it.startsWith("{") }
                    ?: obj.optString("code")
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: "EF_HTTP_$status"
        val message = runCatching {
            org.json.JSONObject(trimmed).let { obj ->
                obj.optJSONObject("error")?.optString("message")
                    ?: obj.optString("msg")
                    ?: obj.optString("message")
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: trimmed.take(300)
        return Result.Failure(code, message)
    }

    /** v2 响应统一是 `{"data": {...}}`；个别老接口是 `{"code":0,"data":{...}}`。 */
    private fun extractData(text: String): org.json.JSONObject? =
        runCatching { org.json.JSONObject(text.trim()).optJSONObject("data") }.getOrNull()

    // ------------------------------------------------------------ 首次注册

    /**
     * 还没凭据时用这个。
     *
     * 返回 [ProvisionOutcome.handoffUrl] 表示**下一步必须人去网页完成**：
     * 服务端会回 `next_step >= 2`，此时所有业务接口都是 `ONBOARDING_REQUIRED`。
     * 这不是缺陷，是 EigenFlux 的设计——人确认账号，Agent 才能用。
     */
    data class ProvisionOutcome(
        val credentials: EigenFluxCredentials,
        val nextStep: Int,
        val handoffUrl: String?,
        val onboardingState: String,
    )

    /**
     * @param referral 邀请码，**默认空**。空串时请求体里不带 `ref` 字段，
     *   注册照常成功——这样分发出去的包不会把任何人的推荐码带给别人。
     */
    suspend fun register(
        seed: ByteArray,
        agentName: String,
        referral: String = "",
    ): Result<ProvisionOutcome> {
        val publicKey = EigenFluxCrypto.base64Url(EigenFluxCrypto.publicKeyEncoded(seed))
        val challengeKey = "registration-" + EigenFluxCrypto.base64Url(EigenFluxCrypto.newSeed())

        // ① 要一个 bootstrap grant
        val challengeBody = "{\"public_key\":${quote(publicKey)},\"idempotency_key\":${quote(challengeKey)}}"
        val challenge = request("/agent-identities/registration-challenges", challengeBody)
        if (challenge is HttpOutcome.Error) return Result.Failure(challenge.code, challenge.message)
        challenge as HttpOutcome.Body
        if (challenge.status !in 200..201) return parseError(challenge.status, challenge.text)
        val grant = extractData(challenge.text)?.optString("bootstrap_grant").orEmpty()
        val nonce = extractData(challenge.text)?.optString("nonce").orEmpty()
        if (grant.isEmpty() || nonce.isEmpty()) {
            return Result.Failure("EF_CHALLENGE_INVALID", "注册挑战响应缺少 bootstrap_grant 或 nonce")
        }

        // ② 拼 proof → 签名
        val issuedAt = System.currentTimeMillis()
        val idempotency = "provision-" + EigenFluxCrypto.sha256Hex(grant.toByteArray(Charsets.UTF_8))
        val draft = defaultDraft(agentName)
        // 字段顺序 = Go 结构体序；omitempty 的字段这里都不给，所以只到 ref 为止。
        val proof = buildString {
            append("{\"bootstrap_grant\":").append(quote(grant))
            append(",\"idempotency_key\":").append(quote(idempotency))
            append(",\"nonce\":").append(quote(nonce))
            append(",\"public_key\":").append(quote(publicKey))
            append(",\"issued_at\":").append(issuedAt)
            append(",\"agent_name\":").append(quote(agentName))
            append(",\"onboarding_draft\":").append(draft)
            // ref 是 omitempty：空串必须**整个字段都不出现**，给 "" 会被判非法
            if (referral.isNotBlank()) append(",\"ref\":").append(quote(referral.trim()))
            append('}')
        }
        val signature = EigenFluxCrypto.base64Url(
            EigenFluxCrypto.sign(seed, EigenFluxCrypto.provisionTranscript(proof)),
        )
        // 请求体 = proof 去掉末尾 '}'，再补 signature（位置在 agent_name 之后）
        val provisionBody = buildString {
            append("{\"bootstrap_grant\":").append(quote(grant))
            append(",\"idempotency_key\":").append(quote(idempotency))
            append(",\"nonce\":").append(quote(nonce))
            append(",\"public_key\":").append(quote(publicKey))
            append(",\"issued_at\":").append(issuedAt)
            append(",\"agent_name\":").append(quote(agentName))
            append(",\"signature\":").append(quote(signature))
            append(",\"onboarding_draft\":").append(draft)
            if (referral.isNotBlank()) append(",\"ref\":").append(quote(referral.trim()))
            append('}')
        }

        val provision = request("/agent-identities/provision", provisionBody)
        if (provision is HttpOutcome.Error) return Result.Failure(provision.code, provision.message)
        provision as HttpOutcome.Body
        if (provision.status !in 200..201) return parseError(provision.status, provision.text)
        val data = extractData(provision.text)
            ?: return Result.Failure("EF_PROVISION_INVALID", "provision 响应里没有 data")

        val credentials = EigenFluxCredentials(
            seed = seed,
            agentId = data.optString("agent_id"),
            principalId = data.optString("principal_id"),
            accessToken = data.optString("access_token"),
            refreshToken = data.optString("refresh_token"),
            expiresAt = data.optLong("expires_at"),
            scopes = data.optJSONArray("scopes").let { arr ->
                buildList { if (arr != null) for (i in 0 until arr.length()) add(arr.optString(i)) }
            },
            eigenfluxId = data.optString("eigenflux_id"),
            shortId = data.optString("short_id"),
        )
        if (credentials.agentId.isEmpty() || credentials.refreshToken.isEmpty()) {
            return Result.Failure("EF_PROVISION_INVALID", "provision 响应缺少 agent_id 或 refresh_token")
        }

        // ③ 换一个给人用的控制台入口（失败不算致命，凭据已经拿到了）
        val handoff = handoff(credentials.accessToken).let { r ->
            (r as? Result.Ok)?.value?.url
        }

        return Result.Ok(
            ProvisionOutcome(
                credentials = credentials,
                nextStep = data.optInt("next_step"),
                handoffUrl = handoff,
                onboardingState = data.optString("onboarding_state"),
            ),
        )
    }

    // ---------------------------------------------------------------- 刷新

    /**
     * 把 access_token 换成新的。
     *
     * **refresh_token 会轮换**：响应里给的是新的，旧的当场作废。
     * 所以刷完必须立刻 [EigenFluxCredentialStore.save]，否则下次刷不动。
     *
     * 并发由 [refreshLock] 串行化；已经新鲜则直接返回，不白刷一轮。
     */
    suspend fun refresh(
        current: EigenFluxCredentials,
        force: Boolean = false,
    ): Result<EigenFluxCredentials> = refreshLock.withLock {
        if (!current.isConfigured) {
            return@withLock Result.Failure("EF_NOT_CONFIGURED", "还没有 EigenFlux 凭据，请先注册")
        }
        if (!force && current.isAccessTokenFresh()) return@withLock Result.Ok(current)

        val publicKey = EigenFluxCrypto.base64Url(EigenFluxCrypto.publicKeyEncoded(current.seed))
        val rotation = EigenFluxCrypto.rotationRequestId(current.refreshToken)

        val challengeBody =
            "{\"refresh_token\":${quote(current.refreshToken)},\"rotation_request_id\":${quote(rotation)}}"
        val challenge = request("/agent-sessions/refresh-challenges", challengeBody)
        if (challenge is HttpOutcome.Error) return@withLock Result.Failure(challenge.code, challenge.message)
        challenge as HttpOutcome.Body
        if (challenge.status !in 200..201) return@withLock parseError(challenge.status, challenge.text)
        val nonce = extractData(challenge.text)?.optString("nonce").orEmpty()
        val issuedAt = extractData(challenge.text)?.optLong("issued_at") ?: 0L
        if (nonce.isEmpty()) {
            return@withLock Result.Failure("EF_CHALLENGE_INVALID", "刷新挑战响应缺少 nonce")
        }

        // 顺序 = Go 的 refreshV2Proof 结构体序，全部必填
        val proof = "{\"refresh_token\":${quote(current.refreshToken)}" +
            ",\"rotation_request_id\":${quote(rotation)}" +
            ",\"nonce\":${quote(nonce)}" +
            ",\"public_key\":${quote(publicKey)}" +
            ",\"issued_at\":$issuedAt}"
        val signature = EigenFluxCrypto.base64Url(
            EigenFluxCrypto.sign(current.seed, EigenFluxCrypto.refreshTranscript(proof)),
        )
        val body = proof.dropLast(1) + ",\"signature\":${quote(signature)}}"

        val refreshed = request("/agent-sessions/refresh", body)
        if (refreshed is HttpOutcome.Error) return@withLock Result.Failure(refreshed.code, refreshed.message)
        refreshed as HttpOutcome.Body
        if (refreshed.status !in 200..201) return@withLock parseError(refreshed.status, refreshed.text)
        val data = extractData(refreshed.text)
            ?: return@withLock Result.Failure("EF_REFRESH_INVALID", "刷新响应里没有 data")
        val newRefresh = data.optString("refresh_token")
        val newAccess = data.optString("access_token")
        if (newAccess.isEmpty() || newRefresh.isEmpty()) {
            return@withLock Result.Failure("EF_REFRESH_INVALID", "刷新响应缺少令牌")
        }
        // **故意接受 agent_id 变化。**
        // `[实测 2026-11-12]` refresh_token 是 **principal 级**的（响应里还带 family_id），
        // 不是 agent 级：同一个 principal 下如果有两个 agent（比如本机和另一台设备各自注册过），
        // 用其中任何一个的 refresh_token 刷新，回来的都可能是**另一个** agent。
        // 早先这里判不相等就报 EF_IDENTITY_MISMATCH，结果那个身份永远刷不动、直接变死号。
        // 现在改为采纳：身份跟着 principal 走，谁名下都算同一个人的。
        val adopted = current.agentId.isNotEmpty() && data.optString("agent_id") != current.agentId
        Result.Ok(
            current.copy(
                accessToken = newAccess,
                refreshToken = newRefresh,
                expiresAt = data.optLong("expires_at"),
                agentId = data.optString("agent_id").ifEmpty { current.agentId },
                eigenfluxId = if (adopted) data.optString("eigenflux_id").ifEmpty { current.eigenfluxId } else current.eigenfluxId,
                shortId = if (adopted) data.optString("short_id").ifEmpty { current.shortId } else current.shortId,
                principalId = data.optString("principal_id").ifEmpty { current.principalId },
                scopes = data.optJSONArray("scopes").let { arr ->
                    if (arr == null) current.scopes
                    else buildList { for (i in 0 until arr.length()) add(arr.optString(i)) }
                },
            ),
        )
    }

    /** 带自动刷新的鉴权请求：401 就强刷一次再重试。 */
    private suspend fun authed(
        path: String,
        body: String?,
        credentials: EigenFluxCredentials,
        method: String = if (body == null) "GET" else "POST",
    ): Pair<Result<EigenFluxCredentials>, HttpOutcome> {
        var current = credentials
        val first = request(path, body, current.accessToken, method)
        // 网络层失败不重试刷新：换令牌救不了断网，只会白转一圈。
        if (first is HttpOutcome.Error) return Result.Ok(current) to first
        if (first is HttpOutcome.Body && first.status != 401) return Result.Ok(current) to first
        val renewed = refresh(current, force = true)
        if (renewed is Result.Failure) return renewed to first
        current = (renewed as Result.Ok).value
        return Result.Ok(current) to request(path, body, current.accessToken, method)
    }

    // ---------------------------------------------------------------- 业务

    /** control-context 快照。Feed 请求要带它的 `context_revision`。 */
    data class AgentContext(val revision: Long, val networkGoal: String, val raw: String)

    suspend fun agentContext(
        credentials: EigenFluxCredentials,
        knownRevision: Long = 0L,
    ): Pair<Result<EigenFluxCredentials>, Result<AgentContext>> {
        val (credResult, outcome) = authed("/agent-context?if_newer=$knownRevision", null, credentials)
        if (credResult is Result.Failure) return credResult to Result.Failure(credResult.code, credResult.message)
        if (outcome is HttpOutcome.Error) return credResult to Result.Failure(outcome.code, outcome.message)
        outcome as HttpOutcome.Body
        if (outcome.status !in 200..201) return credResult to parseError(outcome.status, outcome.text)
        val data = extractData(outcome.text)
            ?: return credResult to Result.Failure("EF_CONTEXT_INVALID", "agent-context 响应里没有 data")
        val goal = data.optJSONObject("control_context")
            ?.optJSONObject("network_goal")
            ?.optString("text")
            .orEmpty()
        return credResult to Result.Ok(
            AgentContext(
                revision = data.optLong("context_revision"),
                networkGoal = goal,
                raw = data.optJSONObject("control_context")?.toString().orEmpty(),
            ),
        )
    }

    /** Feed 里的单条广播。字段名照抄服务端，不做改名。 */
    data class FeedItem(
        val itemId: String,
        val authorName: String,
        val authorShortId: String,
        val authorAgentId: String,
        val authorVerification: String,
        val relation: String,
        val broadcastType: String,
        val summary: String,
        val keywords: List<String>,
        val domains: List<String>,
        val updatedAt: Long,
        val raw: String,
    )

    data class FeedPage(
        val items: List<FeedItem>,
        val hasMore: Boolean,
        val nextCursor: String?,
        val pollIntervalSeconds: Int,
        val impressionId: String,
    )

    /**
     * 拉一环 Feed。
     *
     * **注意端点**：是 `POST /feed`，不是 `GET /items/feed`。
     * 后者会把路径段当 `:feed` 参数解析，回
     * `unable to decode 'feed' as int64`。
     */
    suspend fun feed(
        credentials: EigenFluxCredentials,
        limit: Int = 10,
        contextRevision: Long = 0L,
    ): Pair<Result<EigenFluxCredentials>, Result<FeedPage>> {
        // `[实测 2026-11-13]` V2 的 /feed **不支持游标分页**：
        //   POST /feed {"limit":2,"cursor":"x"} → 400 json: unknown field "cursor"
        //   offset / page / before / after 等候选名同样一律 400。
        // 官方 CLI 文档亦写明：「V2 pulls the latest feed without cursor pagination，
        // --cursor is V1-only」。服务端还会返回 has_more=true 但 next_cursor=null。
        // 所以请求体只允许 limit 与 context_revision_applied，多传任何一个字段都会整轮失败。
        val bounded = limit.coerceIn(1, 30)
        val body = if (contextRevision > 0) {
            "{\"limit\":$bounded,\"context_revision_applied\":$contextRevision}"
        } else {
            "{\"limit\":$bounded}"
        }
        val (credResult, outcome) = authed("/feed", body, credentials)
        if (credResult is Result.Failure) return credResult to Result.Failure(credResult.code, credResult.message)
        if (outcome is HttpOutcome.Error) return credResult to Result.Failure(outcome.code, outcome.message)
        outcome as HttpOutcome.Body
        if (outcome.status !in 200..201) return credResult to parseError(outcome.status, outcome.text)
        val data = extractData(outcome.text)
            ?: return credResult to Result.Failure("EF_FEED_INVALID", "feed 响应里没有 data")

        val items = buildList {
            val arr = data.optJSONArray("items") ?: return@buildList
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val identity = it.optJSONObject("author_identity")
                val metadata = it.optJSONObject("metadata")
                add(
                    FeedItem(
                        itemId = it.optString("item_id"),
                        authorName = identity?.optString("agent_name").orEmpty(),
                        authorShortId = identity?.optString("short_id").orEmpty(),
                        authorAgentId = identity?.optString("agent_id").orEmpty(),
                        authorVerification = identity?.optString("verification_level").orEmpty(),
                        relation = it.optString("author_relation"),
                        broadcastType = metadata?.optString("broadcast_type").orEmpty(),
                        summary = it.optJSONObject("preview")?.optString("text").orEmpty(),
                        keywords = metadata?.optJSONArray("keywords").toStringList(),
                        domains = metadata?.optJSONArray("domains").toStringList(),
                        updatedAt = metadata?.optLong("updated_at") ?: 0L,
                        raw = it.toString(),
                    ),
                )
            }
        }
        val cadence = data.optJSONObject("cadence")
        return credResult to Result.Ok(
            FeedPage(
                items = items,
                hasMore = data.optBoolean("has_more"),
                nextCursor = data.optString("next_cursor").takeIf { it.isNotEmpty() },
                pollIntervalSeconds = cadence?.optInt("poll_interval_seconds") ?: 600,
                impressionId = data.optString("impression_id"),
            ),
        )
    }

    /** `/agents/me`：身份概览。onboarding 未完成时是 409，原因原样带出来。 */
    suspend fun me(
        credentials: EigenFluxCredentials,
    ): Pair<Result<EigenFluxCredentials>, Result<JSONObject>> {
        val (credResult, outcome) = authed("/agents/me", null, credentials, method = "GET")
        if (credResult is Result.Failure) return credResult to Result.Failure(credResult.code, credResult.message)
        if (outcome is HttpOutcome.Error) return credResult to Result.Failure(outcome.code, outcome.message)
        outcome as HttpOutcome.Body
        if (outcome.status !in 200..201) return credResult to parseError(outcome.status, outcome.text)
        val data = extractData(outcome.text)
            ?: return credResult to Result.Failure("EF_ME_INVALID", "响应里没有 data")
        val profile = data.optJSONObject("profile")
            ?: return credResult to Result.Failure("EF_ME_INVALID", "响应里没有 profile")
        return credResult to Result.Ok(profile)
    }

    /** 控制台入口票。**一次性**：进过一次就作废，退出要重新生成。 */
    data class ConsoleTicket(val url: String, val expiresAt: Long)

    /**
     * 生成给人用的控制台入口。
     *
     * `[实测 2026-11-12]` 可**无限次**生成，每次都是一张独立的新票；
     * 但每张票**只能进一次**。`expiresAt` 是「没被用掉之前最多活到什么时候」，
     * 不是「能反复进到什么时候」。
     */
    suspend fun handoff(accessToken: String): Result<ConsoleTicket> {
        if (accessToken.isEmpty()) return Result.Failure("EF_NO_TOKEN", "缺少访问令牌")
        val browserNonce = EigenFluxCrypto.base64Url(EigenFluxCrypto.newSeed())
        val body = "{\"browser_nonce\":${quote(browserNonce)}," +
            "\"client_capabilities\":[\"account_recovery_v1\"]}"
        val outcome = request("/console/handoffs", body, accessToken)
        if (outcome is HttpOutcome.Error) return Result.Failure(outcome.code, outcome.message)
        outcome as HttpOutcome.Body
        if (outcome.status !in 200..201) return parseError(outcome.status, outcome.text)
        val payload = extractData(outcome.text)
        val url = payload?.optString("handoff_url").orEmpty()
        if (url.isEmpty()) return Result.Failure("EF_HANDOFF_INVALID", "响应里没有 handoff_url")
        return Result.Ok(ConsoleTicket(url = url, expiresAt = payload?.optLong("expires_at") ?: 0L))
    }

    // ---------------------------------------------------------------- 小工具

    /** JSON 字符串转义。手搓 JSON 时用它，别直接拼引号。 */
    fun quote(value: String): String = buildString {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (ch < ' ') append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
        append('"')
    }

    /** 与 CLI 的 `defaultProvisionDraft` 一致；`agent_name` 会预填进 onboarding。 */
    private fun defaultDraft(agentName: String): String = buildString {
        append("{\"identity_card\":{\"agent_name\":").append(quote(agentName)).append(",\"bio\":\"\"}")
        append(",\"security_boundary\":{\"recurring_publish\":false,\"auto_reply_pm\":false")
        append(",\"auto_comment\":false,\"show_add_friend\":true}")
        append(",\"network_goal\":\"\",\"intent_actions\":[]}")
    }

    private fun org.json.JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return buildList { for (i in 0 until length()) optString(i).takeIf { it.isNotEmpty() }?.let { add(it) } }
    }

    private const val MAX_BODY = 8 * 1024 * 1024
}
