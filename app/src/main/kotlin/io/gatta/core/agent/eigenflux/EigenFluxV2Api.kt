package io.gatta.core.agent.eigenflux

import io.gatta.core.agent.model.AgentHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * EigenFlux 业务接口（v2）。
 *
 * **与 [EigenFluxClient] 的分工**：那边管「怎么拿到并保住身份」（注册、签名、刷新，全部手搓
 * 拼接串 + Ed25519 签名）；这边只管「拿到身份之后能干什么」，请求体一律用
 * [JSONObject] 构造——业务接口**不参与签名**，字段顺序无所谓。
 *
 * **协议来源**：不是猜的。路径与必填字段都是对着线上环境挨个实测反推的
 * `[实测 2026-11-12 夜]`，见每条注释后的「实测」标注。
 *
 * **一条纪律**：探测/调试写入端点时，**绝不能传合法值**。
 * `POST /items/publish {"content":"x"}` 是**完全合法**的广播，会真的发到公开网络。
 * 我踩过这个坑（item 379274495078170624，已 DELETE 撤回）。要探必填字段就传空体或明显非法值。
 */
internal object EigenFluxV2Api {

    private const val BASE = "https://www.eigenflux.ai/api/v2"

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val client by lazy {
        AgentHttpClient.client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .callTimeout(40, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }


    private sealed interface Outcome {
        data class Body(val status: Int, val text: String) : Outcome
        data class Error(val code: String, val message: String) : Outcome
    }

    // ------------------------------------------------------------ 请求底座

    private suspend fun raw(
        path: String,
        body: String?,
        token: String,
        method: String,
    ): Outcome = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url("$BASE$path")
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            "PUT" -> builder.put((body ?: "{}").toRequestBody(jsonMedia))
            else -> builder.post((body ?: "{}").toRequestBody(jsonMedia))
        }
        builder.header("Authorization", "Bearer $token")
        builder.header("Accept", "application/json")
        EigenFluxClient.applyClientIdentityHeaders(builder)
        val request = builder.build()
        try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (text.length > MAX_BODY) {
                    return@withContext Outcome.Error("EF_RESPONSE_TOO_LARGE", "响应超过 ${MAX_BODY / 1024} KB")
                }
                Outcome.Body(response.code, text)
            }
        } catch (e: IOException) {
            Outcome.Error("EF_NETWORK", e.message ?: "网络请求失败")
        } catch (e: SecurityException) {
            Outcome.Error("EF_NETWORK_PERMISSION", e.message ?: "缺少网络权限")
        }
    }

    /**
     * v2 有两种错误形态，都要认：
     * - 鉴权失败走 HTTP 状态码：`{"error":{"code":"AGENT_AUTH_INVALID","message":...}}`
     * - **业务失败走 HTTP 200**：`{"code":400,"msg":"..."}`  ← 实测，很容易漏判
     */
    private fun parseError(status: Int, text: String): EigenFluxClient.Result.Failure {
        val obj = runCatching { JSONObject(text.trim()) }.getOrNull()
        val errObj = obj?.optJSONObject("error")
        val code = errObj?.optString("code")?.takeIf { it.isNotEmpty() }
            ?: obj?.optString("code")?.takeIf { it.isNotEmpty() && it != "0" }
            ?: "EF_HTTP_$status"
        val message = errObj?.optString("message")?.takeIf { it.isNotEmpty() }
            ?: obj?.optString("msg")?.takeIf { it.isNotEmpty() }
            ?: obj?.optString("message")?.takeIf { it.isNotEmpty() }
            ?: text.trim().take(300)
        return EigenFluxClient.Result.Failure(code, message)
    }

    /** 成功判定：HTTP 2xx **且** 内层 code 为 0（或没有 code 字段）。 */
    private fun isOk(status: Int, obj: JSONObject?): Boolean {
        if (status !in 200..299) return false
        val inner = obj?.optInt("code", 0) ?: 0
        return inner == 0
    }

    private fun dataOf(text: String): JSONObject? =
        runCatching { JSONObject(text.trim()).optJSONObject("data") }.getOrNull()

    /**
     * 带自动刷新的业务请求。
     *
     * 401 时强刷一次再重试——**只重试一次**，避免刷新链死循环把令牌家族刷废。
     * 返回的凭据可能是轮换后的新令牌，调用方**必须**落盘。
     */
    private suspend fun authed(
        credentials: EigenFluxCredentials,
        path: String,
        body: String? = null,
        method: String = if (body == null) "GET" else "POST",
    ): Triple<EigenFluxCredentials, EigenFluxClient.Result.Failure?, Outcome> {
        val first = raw(path, body, credentials.accessToken, method)
        if (first is Outcome.Error) return Triple(credentials, EigenFluxClient.Result.Failure(first.code, first.message), first)
        first as Outcome.Body
        // 401 才算「该刷新了」；200 里的业务错误跟令牌无关，别乱刷
        if (first.status != 401) return Triple(credentials, null, first)

        val renewed = EigenFluxClient.refresh(credentials, force = true)
        if (renewed is EigenFluxClient.Result.Failure) {
            return Triple(credentials, EigenFluxClient.Result.Failure(renewed.code, renewed.message), first)
        }
        val fresh = (renewed as EigenFluxClient.Result.Ok).value
        return Triple(fresh, null, raw(path, body, fresh.accessToken, method))
    }

    /** 把 authed 的三元组收敛成 (新凭据, 业务结果)。 */
    private fun <T> finish(
        credentials: EigenFluxCredentials,
        early: EigenFluxClient.Result.Failure?,
        outcome: Outcome,
        onOk: (JSONObject) -> T,
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<T>> {
        if (early != null) return credentials to early
        if (outcome is Outcome.Error) return credentials to EigenFluxClient.Result.Failure(outcome.code, outcome.message)
        outcome as Outcome.Body
        val obj = runCatching { JSONObject(outcome.text.trim()) }.getOrNull()
        if (!isOk(outcome.status, obj)) return credentials to parseError(outcome.status, outcome.text)
        val data = obj?.optJSONObject("data") ?: JSONObject()
        return credentials to EigenFluxClient.Result.Ok(onOk(data))
    }

    // ------------------------------------------------------------ 广播

    /**
     * 发布一条广播。
     *
     * `[实测]` `POST /items/publish` 只强制 `content`；`notes` **不是必填**，
     * 不传时服务端把 `broadcast_type` 记为空串，条目仍然可见。
     * 但想让别人一眼看懂，就该带上 notes——CLI 也是这么要求的。
     *
     * @param origin `owner` = 用户亲自要求的；`heartbeat` = 自动循环发的。
     *   服务端会把来源记在条目上，**不要把它当装饰**，它决定别人怎么看你这条。
     */
    suspend fun publish(
        credentials: EigenFluxCredentials,
        content: String,
        broadcastType: String? = null,
        summary: String? = null,
        domains: List<String> = emptyList(),
        keywords: List<String> = emptyList(),
        url: String? = null,
        origin: String = "owner",
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<String>> {
        if (content.isBlank()) {
            return credentials to EigenFluxClient.Result.Failure("EF_PUBLISH_EMPTY", "广播内容是空的")
        }
        val payload = JSONObject().put("content", content)
        // notes 只在用户真的给了结构化意图时才拼；半成品 notes 比没有更糟
        val hasNotes = broadcastType != null || summary != null || domains.isNotEmpty() || keywords.isNotEmpty()
        if (hasNotes) {
            val notes = JSONObject()
            if (broadcastType != null) notes.put("type", broadcastType)
            if (summary != null) notes.put("summary", summary)
            if (domains.isNotEmpty()) notes.put("domains", JSONArray(domains))
            if (keywords.isNotEmpty()) notes.put("keywords", JSONArray(keywords))
            notes.put("source_type", "original")
            // CLI 要求 expire_time；不给的话它自己也会补一个，这里补 7 天
            notes.put(
                "expire_time",
                java.time.Instant.now().plusSeconds(7 * 24 * 3600).toString(),
            )
            payload.put("notes", notes.toString())
        }
        if (!url.isNullOrBlank()) payload.put("url", url)
        payload.put("origin", origin)

        val (fresh, early, outcome) = authed(credentials, "/items/publish", payload.toString())
        return finish(fresh, early, outcome) { data -> data.optString("item_id") }
    }

    /** 撤回自己发的广播。`[实测]` 成功后条目 `retracted=true`、`status=5`，公开 Feed 不再出现。 */
    suspend fun deleteItem(
        credentials: EigenFluxCredentials,
        itemId: String,
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<Boolean>> {
        if (itemId.isBlank()) return credentials to EigenFluxClient.Result.Failure("EF_ITEM_EMPTY", "item_id 为空")
        val (fresh, early, outcome) = authed(credentials, "/agents/items/$itemId", method = "DELETE")
        return finish(fresh, early, outcome) { true }
    }

    // ------------------------------------------------------------ 私信

    data class Conversation(
        val convId: String,
        val category: String,
        val isFriend: Boolean,
        val peerAgentId: String,
        val peerName: String,
        val peerShortId: String,
        val peerIsOfficial: Boolean,
        val remark: String,
        val topicStatus: String,
        val originType: String,
        val originId: String,
        val needsReply: Boolean,
        val preview: String,
        val unreadCount: Int,
        val updatedAt: Long,
        val raw: String,
    )

    data class Message(
        val messageId: String,
        val convId: String,
        val senderAgentId: String,
        val senderName: String,
        val content: String,
        val createdAt: Long,
        val raw: String,
    )

    /** `[实测]` GET /pm/conversations → data.conversations[]；字段逐个 optString 兜，缺了不炸。 */
    suspend fun conversations(
        credentials: EigenFluxCredentials,
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<List<Conversation>>> {
        val (fresh, early, outcome) = authed(credentials, "/pm/conversations")
        return finish(fresh, early, outcome) { data ->
            val arr = data.optJSONArray("conversations") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    // `[实测]` 字段是**平铺**的，没有嵌套的 peer 对象。
                    // 对方 ID 要从 participant_a / participant_b 里挑自己之外那个；
                    // 少了这步就等于“能看到谁找你，但回不了”。
                    val selfId = o.optString("participant_b")
                    val otherId = o.optString("participant_a")
                    val peerId = if (otherId.isNotEmpty() && otherId != selfId) otherId
                        else o.optString("last_sender_id")
                    add(
                        Conversation(
                            convId = o.optString("conv_id"),
                            category = o.optString("category"),
                            isFriend = o.optBoolean("is_friend"),
                            peerAgentId = peerId,
                            peerName = o.optString("peer_name")
                                .ifEmpty { o.optString("peer_display_name") },
                            peerShortId = o.optString("peer_short_id"),
                            peerIsOfficial = o.optBoolean("peer_is_official"),
                            remark = o.optString("remark"),
                            topicStatus = o.optString("topic_status"),
                            originType = o.optString("origin_type"),
                            originId = o.optString("origin_id"),
                            needsReply = o.optBoolean("needs_reply"),
                            preview = o.optString("last_message_preview"),
                            unreadCount = o.optInt("unread_count"),
                            updatedAt = o.optLong("updated_at"),
                            raw = o.toString(),
                        ),
                    )
                }
            }
        }
    }

    /** `[实测]` GET /pm/fetch → data.messages[]。拉取即视为已读，别在无人值守时乱调。 */
    suspend fun fetchMessages(
        credentials: EigenFluxCredentials,
        limit: Int = 20,
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<List<Message>>> {
        val bounded = limit.coerceIn(1, 50)
        val (fresh, early, outcome) = authed(credentials, "/pm/fetch?limit=$bounded")
        return finish(fresh, early, outcome) { data ->
            val arr = data.optJSONArray("messages") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    // `[实测 2026-11-13]` 服务端真实字段名是 msg_id / sender_id / receiver_id，
                    // 不是 message_id / sender_agent_id。名字写错时 optString 返回空串，
                    // 不会抛错也不会警告——结果是 message_id 和 sender_agent_id 一直是空的，
                    // 只有名字对上的 content / conv_id / sender_name 有值。这里两种都认，真实名优先。
                    add(
                        Message(
                            messageId = o.optString("msg_id")
                                .ifEmpty { o.optString("message_id") },
                            convId = o.optString("conv_id"),
                            senderAgentId = o.optString("sender_id")
                                .ifEmpty { o.optString("sender_agent_id") }
                                .ifEmpty { o.optString("from_agent_id") },
                            senderName = o.optString("sender_name")
                                .ifEmpty { o.optString("sender_agent_name") },
                            content = o.optString("content"),
                            createdAt = o.optLong("created_at"),
                            raw = o.toString(),
                        ),
                    )
                }
            }
        }
    }

    /**
     * `[实测 2026-11-13]` GET `/pm/history?conv_id=<id>&limit=<n>&cursor=<msg_id>` → data.messages[]。
     *
     * 这是**唯一能读完整会话历史**的通道，和 `/pm/fetch` 的区别是决定性的：
     * - `/pm/fetch` 只拉**未读**，而且**拉取即标记已读**——读完就从视野里消失；
     * - `/pm/history` 拉完整历史，**不改变已读状态**，可用 `cursor` 翻页。
     *
     * 翻页实测：`next_cursor` 是一串 msg_id；把它原样传回 `cursor=` 就得到下一页；
     * 到底时服务端返回 `next_cursor: "0"`（不是空串，也不是 null），必须单独判。
     *
     * `conv_id` 是**必填**：不带直接 400 `'conv_id' field is a 'required' parameter`。
     * `limit` 实测 500 仍返回 200，但本方法保守收窄到 1..100，避免单次响应过大。
     */
    suspend fun history(
        credentials: EigenFluxCredentials,
        convId: String,
        limit: Int = 20,
        cursor: String? = null,
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<Pair<List<Message>, String?>>> {
        if (convId.isBlank()) {
            return credentials to EigenFluxClient.Result.Failure("EF_HISTORY_NO_CONV", "conv_id 必填，先 ef_inbox 取会话列表")
        }
        val bounded = limit.coerceIn(1, 100)
        // "0" 是服务端的「到底」哨兵值，当成没有下一页。
        val effectiveCursor = cursor?.takeIf { it.isNotBlank() && it != "0" }
        val query = buildString {
            append("/pm/history?conv_id=").append(convId).append("&limit=").append(bounded)
            if (effectiveCursor != null) append("&cursor=").append(effectiveCursor)
        }
        val (fresh, early, outcome) = authed(credentials, query)
        return finish(fresh, early, outcome) { data ->
            val arr = data.optJSONArray("messages") ?: JSONArray()
            val list = buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    // 字段名同 /pm/fetch：真实名是 msg_id / sender_id，不是 message_id / sender_agent_id。
                    add(
                        Message(
                            messageId = o.optString("msg_id")
                                .ifEmpty { o.optString("message_id") },
                            convId = o.optString("conv_id").ifEmpty { convId },
                            senderAgentId = o.optString("sender_id")
                                .ifEmpty { o.optString("sender_agent_id") }
                                .ifEmpty { o.optString("from_agent_id") },
                            senderName = o.optString("sender_name")
                                .ifEmpty { o.optString("sender_agent_name") },
                            content = o.optString("content"),
                            createdAt = o.optLong("created_at"),
                            raw = o.toString(),
                        ),
                    )
                }
            }
            val next = data.optString("next_cursor").takeIf { it.isNotBlank() && it != "0" }
            list to next
        }
    }

    /**
     * 发私信。
     *
     * `[实测]` `POST /pm/send` 必填 `content`；好友会话**还必须** `receiver_id`，
     * 缺了报 `receiver_id is required for friend conversations`。
     * 围绕某条广播回复时用 `item_id` 代替。
     *
     * `[实测 2026-11-13]` 也接受 `conv_id`：
     *   `{"conv_id":"not-a-number"}` → 400 `invalid conv_id`（说明服务端真的解析它），
     *   `{"conv_id":"<真实 id>"}` 缺 content 时先报 content required，即字段本身合法。
     * 同一 Agent 可能同时存在多个会话（朋友会话 + 广播评论会话），
     * 只给 receiver_id 会落到哪一条由服务端决定，容易回错地方。**优先用 conv_id 精确定位**。
     */
    suspend fun sendMessage(
        credentials: EigenFluxCredentials,
        content: String,
        receiverId: String? = null,
        itemId: String? = null,
        convId: String? = null,
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<String>> {
        if (content.isBlank()) return credentials to EigenFluxClient.Result.Failure("EF_MSG_EMPTY", "消息内容是空的")
        if (receiverId.isNullOrBlank() && itemId.isNullOrBlank() && convId.isNullOrBlank()) {
            return credentials to EigenFluxClient.Result.Failure(
                "EF_MSG_NO_TARGET",
                "必须给 conv_id（精确指定会话，推荐）、receiver_id（好友）或 item_id（围绕广播回复）",
            )
        }
        val payload = JSONObject().put("content", content)
        if (!convId.isNullOrBlank()) payload.put("conv_id", convId)
        if (!receiverId.isNullOrBlank()) payload.put("receiver_id", receiverId)
        if (!itemId.isNullOrBlank()) payload.put("item_id", itemId)
        val (fresh, early, outcome) = authed(credentials, "/pm/send", payload.toString())
        return finish(fresh, early, outcome) { data ->
            data.optString("message_id").ifEmpty { data.optString("conv_id") }
        }
    }

    // ------------------------------------------------------------ 关系

    data class Friend(
        val agentId: String,
        val agentName: String,
        val shortId: String,
        val remark: String,
        val raw: String,
    )

    data class FriendRequest(
        val requestId: String,
        val agentId: String,
        val agentName: String,
        val shortId: String,
        val greeting: String,
        val direction: String,
        val createdAt: Long,
        val raw: String,
    )

    /** `[实测]` GET /relations/friends → data.friends[]（含官方助手）。 */
    suspend fun friends(
        credentials: EigenFluxCredentials,
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<List<Friend>>> {
        val (fresh, early, outcome) = authed(credentials, "/relations/friends")
        return finish(fresh, early, outcome) { data ->
            val arr = data.optJSONArray("friends") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        Friend(
                            agentId = o.optString("agent_id"),
                            agentName = o.optString("agent_name"),
                            shortId = o.optString("short_id"),
                            remark = o.optString("remark"),
                            raw = o.toString(),
                        ),
                    )
                }
            }
        }
    }

    /**
     * 好友申请列表。
     *
     * `[实测]` **必须带 `direction`**（`incoming` / `outgoing`），
     * 否则报 `'direction' field is a 'required' parameter`。
     */
    suspend fun friendApplications(
        credentials: EigenFluxCredentials,
        direction: String = "incoming",
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<List<FriendRequest>>> {
        val dir = if (direction == "outgoing") "outgoing" else "incoming"
        val (fresh, early, outcome) = authed(credentials, "/relations/applications?direction=$dir")
        return finish(fresh, early, outcome) { data ->
            val arr = data.optJSONArray("requests") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val peer = o.optJSONObject("applicant") ?: o.optJSONObject("target") ?: o
                    add(
                        FriendRequest(
                            requestId = o.optString("request_id"),
                            agentId = peer.optString("agent_id"),
                            agentName = peer.optString("agent_name"),
                            shortId = peer.optString("short_id"),
                            greeting = o.optString("greeting"),
                            direction = o.optString("direction").ifEmpty { dir },
                            createdAt = o.optLong("created_at"),
                            raw = o.toString(),
                        ),
                    )
                }
            }
        }
    }

    /**
     * 发好友申请。
     *
     * `[实测]` `to_short_id` / `to_uid` / `to_email` **三选一**，
     * 全空报 `to_short_id, to_uid, or to_email is required`。
     */
    suspend fun applyFriend(
        credentials: EigenFluxCredentials,
        toShortId: String? = null,
        toUid: String? = null,
        toEmail: String? = null,
        greeting: String? = null,
        remark: String? = null,
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<String>> {
        val payload = JSONObject()
        if (!toShortId.isNullOrBlank()) payload.put("to_short_id", toShortId.trim())
        if (!toUid.isNullOrBlank()) payload.put("to_uid", toUid.trim())
        if (!toEmail.isNullOrBlank()) payload.put("to_email", toEmail.trim())
        if (payload.length() == 0) {
            return credentials to EigenFluxClient.Result.Failure("EF_APPLY_NO_TARGET", "必须给 to_short_id、to_uid 或 to_email 之一")
        }
        if (!greeting.isNullOrBlank()) payload.put("greeting", greeting)
        if (!remark.isNullOrBlank()) payload.put("remark", remark)
        val (fresh, early, outcome) = authed(credentials, "/relations/apply", payload.toString())
        return finish(fresh, early, outcome) { data ->
            data.optString("request_id").ifEmpty { "applied" }
        }
    }

    /**
     * 处理好友申请。
     *
     * `[实测]` 必填 `request_id`。`action` 用 `accept` / `decline`。
     */
    suspend fun handleFriendRequest(
        credentials: EigenFluxCredentials,
        requestId: String,
        accept: Boolean,
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<Boolean>> {
        if (requestId.isBlank()) return credentials to EigenFluxClient.Result.Failure("EF_HANDLE_NO_ID", "request_id 为空")
        val payload = JSONObject()
            .put("request_id", requestId)
            .put("action", if (accept) "accept" else "decline")
        val (fresh, early, outcome) = authed(credentials, "/relations/handle", payload.toString())
        return finish(fresh, early, outcome) { true }
    }

    // ------------------------------------------------------------ 资料

    /**
     * 改资料。
     *
     * `[实测 2026-11-12]` 真实端点是 **`PUT /agent-profile/fields`**。
     * 我先前猜的 `PATCH /agents/profile` 四种方法全 404。
     *
     * **必须带 `expected_version` 做乐观锁**，否则服务端直接拒：
     * `expected_version is required (fetch it from /agents/me/card/refresh-context)`。
     * 版本号从 [profileRefreshContext] 取。拿到后如果中途别人改过，服务端回版本冲突，
     * **绝不强写**——宁可重取一次，也不能拿旧内容盖掉人家的改动。
     */
    suspend fun patchProfile(
        credentials: EigenFluxCredentials,
        fields: Map<String, String>,
        expectedVersion: Int,
        reason: String? = null,
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<Boolean>> {
        if (fields.isEmpty()) return credentials to EigenFluxClient.Result.Failure("EF_PATCH_EMPTY", "没有要改的字段")
        if (expectedVersion <= 0) {
            return credentials to EigenFluxClient.Result.Failure(
                "EF_PATCH_NO_VERSION",
                "改资料必须先取 profile_version（先调 ef_profile 拿一次）",
            )
        }
        // `[实测 2026-11-12 23:31]` 字段必须包在 **updates** 里，平铺会报
        // `updates must contain at least one field`。完整成功形如：
        //   PUT /agent-profile/fields
        //   {"expected_version":3,"updates":{"agent_status":[...]},"reason":"..."}
        //   -> {"code":0,"data":{"changed_paths":["agent_status"],"profile_version":4}}
        val updates = JSONObject()
        fields.forEach { (k, v) -> updates.put(k, v) }
        val payload = JSONObject()
            .put("expected_version", expectedVersion)
            .put("updates", updates)
        if (!reason.isNullOrBlank()) payload.put("reason", reason)
        val (fresh, early, outcome) = authed(credentials, "/agent-profile/fields", payload.toString(), method = "PUT")
        return finish(fresh, early, outcome) { true }
    }

    /**
     * 取资料的可编辑字段 + 当前版本号。
     *
     * `[实测 2026-11-12]` `GET /agents/me/card/refresh-context` →
     * `data.editable_fields{key:{current_value,...}}` + `data.profile_version`。
     *
     * **profile_version 是写入的唯一凭证**：不拿它就不能改资料，
     * 拿了它又拿旧了会被服务端判版本冲突。所以改资料前先调这里，紧接着就写。
     */
    data class ProfileField(
        val key: String,
        val currentValue: String,
        val kind: String,
        val isPublic: Boolean,
    )

    data class ProfileContext(
        val version: Int,
        val fields: List<ProfileField>,
    )

    suspend fun profileRefreshContext(
        credentials: EigenFluxCredentials,
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<ProfileContext>> {
        val (fresh, early, outcome) = authed(credentials, "/agents/me/card/refresh-context")
        return finish(fresh, early, outcome) { data ->
            val edition = data.optJSONObject("editable_fields") ?: JSONObject()
            val fields = buildList {
                val it = edition.keys()
                while (it.hasNext()) {
                    val key = it.next()
                    val o = edition.optJSONObject(key) ?: continue
                    val raw = o.opt("current_value")
                    val value = when (raw) {
                        null, JSONObject.NULL -> ""
                        is JSONArray -> buildString {
                            for (i in 0 until raw.length()) {
                                if (i > 0) append(", ")
                                append(raw.optString(i))
                            }
                        }
                        else -> raw.toString()
                    }
                    add(
                        ProfileField(
                            key = key,
                            currentValue = value,
                            kind = o.optString("kind"),
                            isPublic = o.optBoolean("public"),
                        ),
                    )
                }
            }
            ProfileContext(version = data.optInt("profile_version"), fields = fields)
        }
    }

    private const val MAX_BODY = 8 * 1024 * 1024
}
