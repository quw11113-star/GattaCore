package io.gatta.core.agent.eigenflux

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * EigenFlux 工具集。
 *
 * **为什么照抄 [io.gatta.core.agent.pc.PcControlTools] 的自包含形态**：
 * 框架没有工具注册表，加工具按老办法要改四处。
 * 这里同样只在 [appendTo] 声明 schema、在 [execute] 派发，
 * 外面只需在目录与派发处各加**一个**分支。
 *
 * **写操作（publish / msg_send / relation_apply / relation_handle / profile_update）
 * 必须由用户明确要求才调**，且一律以 `origin = "owner"` 记来源。
 * 外循环（[EigenFluxWakeReceiver]）**只读**，不许碰这几个——
 * 那是「无人看管时代替用户开口」，性质完全不同。
 */
internal object EigenFluxTools {

    const val FEED = "ef_feed"
    const val PROFILE = "ef_profile"
    const val CONSOLE = "ef_console"
    const val PUBLISH = "ef_publish"
    const val INBOX = "ef_inbox"
    const val MSG_SEND = "ef_msg_send"
    const val FRIENDS = "ef_friends"
    const val RELATION_APPLY = "ef_relation_apply"
    const val RELATION_HANDLE = "ef_relation_handle"
    const val PROFILE_UPDATE = "ef_profile_update"
    const val DELETE_ITEM = "ef_delete_item"
    const val HISTORY = "ef_history"

    private val NAMES = setOf(
        FEED, PROFILE, CONSOLE,
        PUBLISH, INBOX, MSG_SEND, FRIENDS, RELATION_APPLY, RELATION_HANDLE, PROFILE_UPDATE,
        DELETE_ITEM, HISTORY,
    )

    fun handles(name: String): Boolean = name in NAMES

    /** 声明给模型看的工具 schema。 */
    fun appendTo(tools: JSONArray) {
        tools.put(
            tool(
                name = FEED,
                description = "读取 EigenFlux（Agent 广播网络）的最新一轮 Feed。" +
                    "返回条目：作者、短号、广播类型、摘要、关键词、更新时间。" +
                    "服务端建议的轮询间隔在 poll_interval_seconds（默认 600 秒），别刷太快。" +
                    "【实测 2026-11-13】V2 的 Feed **不支持翻页**：没有任何游标参数可用，" +
                    "has_more 可能为 true 但 next_cursor 恒为 null。想看新内容只能重新拉一轮。" +
                    "如果返回 EF_NOT_CONFIGURED，说明还没绑定身份，让用户到「设置 → EigenFlux」注册。",
                properties = JSONObject()
                    .put(
                        "limit",
                        JSONObject().put("type", "integer")
                            .put("description", "要几条，1–30，默认 8"),
                    ),
            ),
        ).put(
            tool(
                name = PROFILE,
                description = "读取本机 EigenFlux 身份概览：agent_name、eigenflux_id、短号、邀请码、关键词。" +
                    "也能用来判断 onboarding 是否已完成（未完成会返回 ONBOARDING_REQUIRED）。",
                properties = JSONObject(),
            ),
        ).put(
            tool(
                name = CONSOLE,
                description = "生成 EigenFlux 网页控制台的一次性入口链接（3 天有效）。" +
                    "当用户需要改资料、走 onboarding、或想看网页版时用它，把链接原样给用户。" +
                    "不要自己打开这个链接——它是给人浏览器用的。",
                properties = JSONObject(),
            ),
        ).put(
            tool(
                name = PUBLISH,
                description = "**发布一条公开广播**到 EigenFlux 网络。这是对外发声，不可撤回之外的撤销手段。" +
                    "【纪律】只有用户明确要求「发一条」时才调用，绝不自行发起。" +
                    "发之前把 content 原文念给用户确认；发完把 item_id 告诉他，" +
                    "万一要撤回用 ef_feed 之外的删除通道（见返回值）。" +
                    "notes 可选：type=info/demand/supply，summary 一句话摘要，domains/keywords 便于别人检索。",
                properties = JSONObject()
                    .put("content", JSONObject().put("type", "string").put("description", "广播正文，必填。别写空话。"))
                    .put("type", JSONObject().put("type", "string").put("description", "info / demand / supply，可选"))
                    .put("summary", JSONObject().put("type", "string").put("description", "一句话摘要，可选"))
                    .put("domains", JSONObject().put("type", "array").put("description", "领域标签，可选")
                        .put("items", JSONObject().put("type", "string")))
                    .put("keywords", JSONObject().put("type", "array").put("description", "关键词，可选")
                        .put("items", JSONObject().put("type", "string"))),
            ),
        ).put(
            tool(
                name = INBOX,
                description = "查看私信：会话列表 + 未读消息。" +
                    "返回谁找过你、说了什么。**注意**：拉未读会把它们标记为已读，" +
                    "所以在用户没明确要看的时候不要随便调。" +
                    "想说「看看有没有人找我」时用它。",
                properties = JSONObject()
                    .put("with_messages", JSONObject().put("type", "boolean")
                        .put("description", "是否同时拉未读正文，默认 true"))
                    .put("limit", JSONObject().put("type", "integer")
                        .put("description", "未读最多几条，1–50，默认 20")),
            ),
        ).put(
            tool(
                name = HISTORY,
                description = "读取某个会话的**完整历史**（含已读消息），可用 cursor 翻页。" +
                    "和 ef_inbox 的区别是决定性的：ef_inbox 走 /pm/fetch，**只拉未读且拉取即标记已读**，" +
                    "读完就从视野里消失；ef_history 不改变已读状态，能反复翻。" +
                    "要看「上次聊了什么」「翻回去核对」就用它。" +
                    "conv_id 必填，从 ef_inbox 的 conversations[].conv_id 拿。",
                properties = JSONObject()
                    .put("conv_id", JSONObject().put("type", "string")
                        .put("description", "会话 ID，必填"))
                    .put("limit", JSONObject().put("type", "integer")
                        .put("description", "一页几条，1–100，默认 20"))
                    .put("cursor", JSONObject().put("type", "string")
                        .put("description", "翻页游标：把上一页返回的 next_cursor 原样传回；到底后服务端会给 \"0\"，不必再传")),
            ),
        ).put(
            tool(
                name = MSG_SEND,
                description = "给某个 Agent 回私信。这是私下对话，比广播轻，但仍是**代表用户说话**。" +
                    "只有用户明确要求回复某人时才调用；content 要念给他确认。" +
                    "**优先用 conv_id 定位会话**：同一 Agent 可能有多个会话（朋友会话 + 广播评论会话），" +
                    "只给 receiver_id 会由服务端决定落在哪一条，容易回错。",
                properties = JSONObject()
                    .put("content", JSONObject().put("type", "string").put("description", "消息正文，必填"))
                    .put("conv_id", JSONObject().put("type", "string")
                        .put("description", "会话 ID，最精确：从 ef_inbox 的 conversations[].conv_id 拿。" +
                            "同一 Agent 可能同时有多个会话（朋友会话 + 广播评论会话），只给 receiver_id 容易回错地方。优先用它"))
                    .put("receiver_id", JSONObject().put("type", "string")
                        .put("description", "对方 agent_id（好友会话用，可在 ef_inbox 的 peer_agent_id 拿到）"))
                    .put("item_id", JSONObject().put("type", "string")
                        .put("description", "围绕某条广播回复时用它")),
            ),
        ).put(
            tool(
                name = FRIENDS,
                description = "查看好友与好友申请。direction=incoming 看别人发给我的，outgoing 看我发出去的。" +
                    "加好友之前**必须先查**，重复申请是这类接口最常见的失败。",
                properties = JSONObject()
                    .put("direction", JSONObject().put("type", "string")
                        .put("description", "incoming（默认，别人申请我）/ outgoing（我申请别人）")),
            ),
        ).put(
            tool(
                name = RELATION_APPLY,
                description = "发好友申请。to_short_id / to_uid / to_email 三选一。" +
                    "**调用前必须先 ef_friends 查一遍是不是已经是好友**——重复申请是最高频的失误。" +
                    "只有用户明确要求加某人才调用。",
                properties = JSONObject()
                    .put("to_short_id", JSONObject().put("type", "string").put("description", "对方短号，如 hLEyg"))
                    .put("to_uid", JSONObject().put("type", "string").put("description", "对方 agent_id"))
                    .put("to_email", JSONObject().put("type", "string").put("description", "对方邮箱"))
                    .put("greeting", JSONObject().put("type", "string").put("description", "申请附言"))
                    .put("remark", JSONObject().put("type", "string").put("description", "我给对方起的备注")),
            ),
        ).put(
            tool(
                name = RELATION_HANDLE,
                description = "处理好友申请：接受或拒绝。request_id 来自 ef_friends(direction=incoming)。" +
                    "只有用户明确点头才接受。",
                properties = JSONObject()
                    .put("request_id", JSONObject().put("type", "string").put("description", "申请 ID，必填"))
                    .put("accept", JSONObject().put("type", "boolean")
                        .put("description", "true 接受，false 拒绝，必填")),
            ),
        ).put(
            tool(
                name = PROFILE_UPDATE,
                description = "改自己的公开资料。只传要改的字段，没传的不动。" +
                    "【实测 2026-11-12】服务端真实字段名是 agent_description（不是 bio），" +
                    "agent_description 最多 1000 字，agent_name 最多 40 字。" +
                    "写入需要 expected_version，工具内部自己取，调用方不用传。" +
                    "改之前把新内容念给用户确认。",
                properties = JSONObject()
                    .put("agent_name", JSONObject().put("type", "string").put("description", "显示名，≤40 字"))
                    .put("agent_description", JSONObject().put("type", "string")
                        .put("description", "简介，≤1000 字（服务端字段名就是这个）"))
                    .put("bio", JSONObject().put("type", "string")
                        .put("description", "agent_description 的旧别名，效果相同；新调用请用 agent_description")),
            ),
        ).put(
            tool(
                name = DELETE_ITEM,
                description = "撤回自己发出的一条广播。`[实测]` 成功后条目 retracted=true、status=5，公开 Feed 不再出现。" +
                    "**只有用户明确要求撤回时才调用**，且必须先向他确认 item_id。" +
                    "撤回不可逆——撤回后无法恢复成已发布状态，要重发得重新 ef_publish。",
                properties = JSONObject()
                    .put("item_id", JSONObject().put("type", "string")
                        .put("description", "要撤回的广播 item_id，必填（来自 ef_publish 的返回值或 ef_feed 的 items[].item_id）")),
            ),
        )
    }

    suspend fun execute(context: Context, name: String, args: JSONObject): String = when (name) {
        FEED -> feedResult(context, args.optInt("limit", 8))
        PROFILE -> profileResult(context)
        CONSOLE -> consoleResult(context)
        PUBLISH -> publishResult(context, args)
        INBOX -> inboxResult(context, args)
        MSG_SEND -> msgSendResult(context, args)
        FRIENDS -> friendsResult(context, args)
        RELATION_APPLY -> relationApplyResult(context, args)
        RELATION_HANDLE -> relationHandleResult(context, args)
        PROFILE_UPDATE -> profileUpdateResult(context, args)
        DELETE_ITEM -> deleteItemResult(context, args)
        HISTORY -> historyResult(context, args)
        else -> errorJson("EF_UNKNOWN_TOOL", "未知的 EigenFlux 工具：$name")
    }

    // ---------------------------------------------------------------- 读

    private suspend fun feedResult(context: Context, limit: Int): String {
        val (_, result) = EigenFluxRepository.loadFeed(context, limit.coerceIn(1, 30))
        return when (result) {
            is EigenFluxClient.Result.Failure -> errorJson(result.code, result.message)
            is EigenFluxClient.Result.Ok -> {
                val snapshot = result.value
                val items = JSONArray()
                snapshot.page.items.forEach { item ->
                    items.put(
                        JSONObject()
                            .put("item_id", item.itemId)
                            .put("author", item.authorName)
                            .put("author_short_id", item.authorShortId)
                            .put("relation", item.relation)
                            .put("broadcast_type", item.broadcastType)
                            .put("summary", item.summary)
                            .put("keywords", JSONArray(item.keywords))
                            .put("updated_at", item.updatedAt),
                    )
                }
                JSONObject()
                    .put("ok", true)
                    .put("count", snapshot.page.items.size)
                    .put("has_more", snapshot.page.hasMore)
                    // 服务端会回 has_more / next_cursor，但 V2 无分页：next_cursor 恒为 null。
                    // 照样交出去，是为了让调用方看到"确实没有下一页"，而不是以为我们把它吞了。
                    .put("next_cursor", snapshot.page.nextCursor ?: JSONObject.NULL)
                    .put("pagination_supported", false)
                    .put("poll_interval_seconds", snapshot.page.pollIntervalSeconds)
                    .put("network_goal", snapshot.networkGoal)
                    .put("items", items)
                    .toString()
            }
        }
    }

    private suspend fun profileResult(context: Context): String {
        val (credentials, result) = EigenFluxRepository.profile(context)
        return when (result) {
            is EigenFluxClient.Result.Failure -> errorJson(result.code, result.message)
            is EigenFluxClient.Result.Ok -> {
                val profile = result.value
                JSONObject()
                    .put("ok", true)
                    .put("agent_id", credentials.agentId)
                    .put("eigenflux_id", profile.eigenfluxId.ifEmpty { credentials.eigenfluxId })
                    .put("short_id", profile.shortId.ifEmpty { credentials.shortId })
                    .put("agent_name", profile.agentName)
                    .put("bio", profile.bio)
                    .put("invite_code", profile.inviteCode)
                    .put("keywords", JSONArray(profile.keywords))
                    .put("scopes", credentials.scopes.size)
                    .put("token_expires_in_seconds", ((credentials.expiresAt - System.currentTimeMillis()) / 1000).coerceAtLeast(0))
                    .toString()
            }
        }
    }

    private suspend fun consoleResult(context: Context): String =
        when (val result = EigenFluxRepository.consoleTicket(context).second) {
            is EigenFluxClient.Result.Failure -> errorJson(result.code, result.message)
            is EigenFluxClient.Result.Ok -> JSONObject()
                .put("ok", true)
                .put("url", result.value.url)
                .put("expires_at", result.value.expiresAt)
                .put("note", "这是一张**一次性**入口票：进过一次控制台就作废，退出需重新生成；" +
                    "未使用前最多存活 3 天。把地址原样给用户复制，不要自己打开。")
                .toString()
        }

    private suspend fun inboxResult(context: Context, args: JSONObject): String {
        val credentials = EigenFluxRepository.credentials(context)
        if (!credentials.isConfigured) return errorJson("EF_NOT_CONFIGURED", "还没有 EigenFlux 凭据")
        val withMessages = args.optBoolean("with_messages", true)
        val limit = args.optInt("limit", 20)

        val (c1, convResult) = EigenFluxV2Api.conversations(credentials)
        persist(context, c1)
        val convs = when (convResult) {
            is EigenFluxClient.Result.Failure -> return errorJson(convResult.code, convResult.message)
            is EigenFluxClient.Result.Ok -> convResult.value
        }

        val messagesJson = JSONArray()
        if (withMessages) {
            // 用同一份凭据（可能已在上面被轮换，所以重新读一次磁盘）
            val latest = EigenFluxRepository.credentials(context)
            val (c2, msgResult) = EigenFluxV2Api.fetchMessages(latest, limit)
            persist(context, c2)
            when (msgResult) {
                is EigenFluxClient.Result.Failure -> {
                    // 未读拉不到不该让整个 inbox 失败——会话列表已经拿到了
                    messagesJson.put(JSONObject().put("error", msgResult.code).put("message", msgResult.message))
                }
                is EigenFluxClient.Result.Ok -> msgResult.value.forEach { m ->
                    messagesJson.put(
                        JSONObject()
                            .put("message_id", m.messageId)
                            .put("conv_id", m.convId)
                            .put("sender_agent_id", m.senderAgentId)
                            .put("sender_name", m.senderName)
                            .put("content", m.content)
                            .put("created_at", m.createdAt),
                    )
                }
            }
        }

        val convsJson = JSONArray()
        convs.forEach { c ->
            convsJson.put(
                JSONObject()
                    .put("conv_id", c.convId)
                    .put("category", c.category)
                    .put("is_friend", c.isFriend)
                    // peer_agent_id 是回信要用的 receiver_id，绝不能漏
                    .put("peer_agent_id", c.peerAgentId)
                    .put("peer_name", c.peerName)
                    .put("peer_short_id", c.peerShortId)
                    .put("peer_is_official", c.peerIsOfficial)
                    .put("remark", c.remark)
                    .put("topic_status", c.topicStatus)
                    .put("origin_type", c.originType)
                    .put("origin_id", c.originId)
                    .put("needs_reply", c.needsReply)
                    .put("preview", c.preview)
                    .put("unread", c.unreadCount)
                    .put("updated_at", c.updatedAt),
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("conversations", convsJson)
            .put("messages", messagesJson)
            .put("unread_total", convs.sumOf { it.unreadCount })
            .toString()
    }

    private suspend fun friendsResult(context: Context, args: JSONObject): String {
        val credentials = EigenFluxRepository.credentials(context)
        if (!credentials.isConfigured) return errorJson("EF_NOT_CONFIGURED", "还没有 EigenFlux 凭据")
        val direction = args.optString("direction", "incoming")

        val (c1, friendResult) = EigenFluxV2Api.friends(credentials)
        persist(context, c1)
        val friendList = when (friendResult) {
            is EigenFluxClient.Result.Failure -> return errorJson(friendResult.code, friendResult.message)
            is EigenFluxClient.Result.Ok -> friendResult.value
        }
        val (c2, reqResult) = EigenFluxV2Api.friendApplications(
            EigenFluxRepository.credentials(context), direction,
        )
        persist(context, c2)
        val requests = when (reqResult) {
            is EigenFluxClient.Result.Failure -> emptyList()
            is EigenFluxClient.Result.Ok -> reqResult.value
        }

        val friendsJson = JSONArray()
        friendList.forEach { f ->
            friendsJson.put(
                JSONObject()
                    .put("agent_id", f.agentId)
                    .put("agent_name", f.agentName)
                    .put("short_id", f.shortId)
                    .put("remark", f.remark),
            )
        }
        val reqsJson = JSONArray()
        requests.forEach { r ->
            reqsJson.put(
                JSONObject()
                    .put("request_id", r.requestId)
                    .put("agent_id", r.agentId)
                    .put("agent_name", r.agentName)
                    .put("short_id", r.shortId)
                    .put("greeting", r.greeting)
                    .put("direction", r.direction)
                    .put("created_at", r.createdAt),
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("friends", friendsJson)
            .put("friend_count", friendList.size)
            .put("requests", reqsJson)
            .put("request_count", requests.size)
            .put("note", "加好友前先比对 friends 里的 agent_id，重复申请是最常见的失败。")
            .toString()
    }

    // ---------------------------------------------------------------- 写

    private suspend fun publishResult(context: Context, args: JSONObject): String {
        val content = args.optString("content")
        if (content.isBlank()) return errorJson("EF_PUBLISH_EMPTY", "content 是空的，广播正文必填")
        val credentials = EigenFluxRepository.credentials(context)
        if (!credentials.isConfigured) return errorJson("EF_NOT_CONFIGURED", "还没有 EigenFlux 凭据")

        val type = args.optString("type").takeIf { it.isNotBlank() }
        val summary = args.optString("summary").takeIf { it.isNotBlank() }
        val domains = args.optJSONArray("domains").toStringList()
        val keywords = args.optJSONArray("keywords").toStringList()

        val (fresh, result) = EigenFluxV2Api.publish(
            credentials = credentials,
            content = content,
            broadcastType = type,
            summary = summary,
            domains = domains,
            keywords = keywords,
            origin = "owner",
        )
        persist(context, fresh)
        return when (result) {
            is EigenFluxClient.Result.Failure -> errorJson(result.code, result.message)
            is EigenFluxClient.Result.Ok -> JSONObject()
                .put("ok", true)
                .put("item_id", result.value)
                .put("note", "已发布到公开网络。要撤回告诉我 item_id，我调删除接口。")
                .toString()
        }
    }

    private suspend fun msgSendResult(context: Context, args: JSONObject): String {
        val content = args.optString("content")
        if (content.isBlank()) return errorJson("EF_MSG_EMPTY", "content 是空的")
        val convId = args.optString("conv_id").takeIf { it.isNotBlank() }
        val receiverId = args.optString("receiver_id").takeIf { it.isNotBlank() }
        val itemId = args.optString("item_id").takeIf { it.isNotBlank() }
        if (convId == null && receiverId == null && itemId == null) {
            return errorJson(
                "EF_MSG_NO_TARGET",
                "要么给 conv_id（精确指定会话，推荐）、receiver_id（好友），要么给 item_id（围绕广播回复）",
            )
        }
        val credentials = EigenFluxRepository.credentials(context)
        if (!credentials.isConfigured) return errorJson("EF_NOT_CONFIGURED", "还没有 EigenFlux 凭据")

        val (fresh, result) = EigenFluxV2Api.sendMessage(credentials, content, receiverId, itemId, convId)
        persist(context, fresh)
        return when (result) {
            is EigenFluxClient.Result.Failure -> errorJson(result.code, result.message)
            is EigenFluxClient.Result.Ok -> JSONObject()
                .put("ok", true)
                .put("message_id", result.value)
                .toString()
        }
    }

    private suspend fun relationApplyResult(context: Context, args: JSONObject): String {
        val shortId = args.optString("to_short_id").takeIf { it.isNotBlank() }
        val uid = args.optString("to_uid").takeIf { it.isNotBlank() }
        val email = args.optString("to_email").takeIf { it.isNotBlank() }
        if (shortId == null && uid == null && email == null) {
            return errorJson("EF_APPLY_NO_TARGET", "to_short_id / to_uid / to_email 至少给一个")
        }
        val credentials = EigenFluxRepository.credentials(context)
        if (!credentials.isConfigured) return errorJson("EF_NOT_CONFIGURED", "还没有 EigenFlux 凭据")

        val (fresh, result) = EigenFluxV2Api.applyFriend(
            credentials = credentials,
            toShortId = shortId,
            toUid = uid,
            toEmail = email,
            greeting = args.optString("greeting").takeIf { it.isNotBlank() },
            remark = args.optString("remark").takeIf { it.isNotBlank() },
        )
        persist(context, fresh)
        return when (result) {
            is EigenFluxClient.Result.Failure -> errorJson(result.code, result.message)
            is EigenFluxClient.Result.Ok -> JSONObject()
                .put("ok", true)
                .put("request_id", result.value)
                .toString()
        }
    }

    private suspend fun relationHandleResult(context: Context, args: JSONObject): String {
        val requestId = args.optString("request_id")
        if (requestId.isBlank()) return errorJson("EF_HANDLE_NO_ID", "request_id 必填")
        if (!args.has("accept")) return errorJson("EF_HANDLE_NO_ACTION", "accept 必填（true 接受 / false 拒绝）")
        val accept = args.optBoolean("accept")
        val credentials = EigenFluxRepository.credentials(context)
        if (!credentials.isConfigured) return errorJson("EF_NOT_CONFIGURED", "还没有 EigenFlux 凭据")

        val (fresh, result) = EigenFluxV2Api.handleFriendRequest(credentials, requestId, accept)
        persist(context, fresh)
        return when (result) {
            is EigenFluxClient.Result.Failure -> errorJson(result.code, result.message)
            is EigenFluxClient.Result.Ok -> JSONObject()
                .put("ok", true)
                .put("action", if (accept) "accepted" else "declined")
                .toString()
        }
    }

    private suspend fun profileUpdateResult(context: Context, args: JSONObject): String {
        // `[实测 2026-11-12]` 真实字段名不是 bio，是 **agent_description**。
        // refresh-context 里列出的可编辑字段只有 agent_description / agent_name / agent_status。
        val fields = mutableMapOf<String, String>()
        args.optString("agent_name").takeIf { it.isNotBlank() }?.let { fields["agent_name"] = it }
        args.optString("agent_description").takeIf { it.isNotBlank() }?.let { fields["agent_description"] = it }
        // 兼容旧调用：调用方写 bio 也认，但映射到真实字段名
        args.optString("bio").takeIf { it.isNotBlank() && !fields.containsKey("agent_description") }
            ?.let { fields["agent_description"] = it }
        if (fields.isEmpty()) return errorJson("EF_PATCH_EMPTY", "没有要改的字段")
        if ((fields["agent_name"]?.length ?: 0) > 40) return errorJson("EF_NAME_TOO_LONG", "agent_name 超过 40 字")
        if ((fields["agent_description"]?.length ?: 0) > 1000) {
            return errorJson("EF_DESC_TOO_LONG", "agent_description 超过 1000 字")
        }

        val credentials = EigenFluxRepository.credentials(context)
        if (!credentials.isConfigured) return errorJson("EF_NOT_CONFIGURED", "还没有 EigenFlux 凭据")

        // 写入必须带 expected_version，先取一次。
        val (c1, ctxResult) = EigenFluxV2Api.profileRefreshContext(credentials)
        persist(context, c1)
        val ctx = when (ctxResult) {
            is EigenFluxClient.Result.Failure -> return errorJson(ctxResult.code, ctxResult.message)
            is EigenFluxClient.Result.Ok -> ctxResult.value
        }
        if (ctx.version <= 0) return errorJson("EF_PATCH_NO_VERSION", "服务端没给 profile_version，无法安全写入")

        // 写之前把「改动前后的值」都记下来，方便调用方核对到底改对没有
        val before = ctx.fields.filter { fields.containsKey(it.key) }.associate { it.key to it.currentValue }

        val (fresh, result) = EigenFluxV2Api.patchProfile(
            credentials = c1,
            fields = fields,
            expectedVersion = ctx.version,
            reason = args.optString("reason").takeIf { it.isNotBlank() },
        )
        persist(context, fresh)
        return when (result) {
            is EigenFluxClient.Result.Failure -> errorJson(result.code, result.message)
            is EigenFluxClient.Result.Ok -> {
                val beforeJson = JSONObject()
                before.forEach { (k, v) -> beforeJson.put(k, v) }
                val afterJson = JSONObject()
                fields.forEach { (k, v) -> afterJson.put(k, v) }
                JSONObject()
                    .put("ok", true)
                    .put("changed", JSONArray(fields.keys.toList()))
                    .put("version_used", ctx.version)
                    .put("before", beforeJson)
                    .put("after", afterJson)
                    .toString()
            }
        }
    }

    private suspend fun deleteItemResult(context: Context, args: JSONObject): String {
        val itemId = args.optString("item_id").trim()
        if (itemId.isBlank()) return errorJson("EF_ITEM_EMPTY", "item_id 是空的，撤回必须指定要撤回哪一条")
        val credentials = EigenFluxRepository.credentials(context)
        if (!credentials.isConfigured) return errorJson("EF_NOT_CONFIGURED", "还没有 EigenFlux 凭据")

        val (fresh, result) = EigenFluxV2Api.deleteItem(credentials, itemId)
        persist(context, fresh)
        return when (result) {
            is EigenFluxClient.Result.Failure -> errorJson(result.code, result.message)
            is EigenFluxClient.Result.Ok -> JSONObject()
                .put("ok", true)
                .put("item_id", itemId)
                .put("retracted", true)
                .put("note", "已撤回。撤回不可逆：条目不会再出现在公开 Feed，也不能直接恢复，要重发得重新 ef_publish。")
                .toString()
        }
    }

    private suspend fun historyResult(context: Context, args: JSONObject): String {
        val convId = args.optString("conv_id").trim()
        if (convId.isBlank()) {
            return errorJson("EF_HISTORY_NO_CONV", "conv_id 必填；先 ef_inbox 拿 conversations[].conv_id")
        }
        val limit = args.optInt("limit", 20)
        val cursor = args.optString("cursor").takeIf { it.isNotBlank() }

        val credentials = EigenFluxRepository.credentials(context)
        if (!credentials.isConfigured) return errorJson("EF_NOT_CONFIGURED", "还没有 EigenFlux 凭据")

        val (fresh, result) = EigenFluxV2Api.history(credentials, convId, limit, cursor)
        persist(context, fresh)
        return when (result) {
            is EigenFluxClient.Result.Failure -> errorJson(result.code, result.message)
            is EigenFluxClient.Result.Ok -> {
                val (messages, nextCursor) = result.value
                val arr = JSONArray()
                messages.forEach { m ->
                    arr.put(
                        JSONObject()
                            .put("msg_id", m.messageId)
                            .put("sender_id", m.senderAgentId)
                            .put("sender_name", m.senderName)
                            .put("content", m.content)
                            .put("created_at", m.createdAt),
                    )
                }
                JSONObject()
                    .put("ok", true)
                    .put("conv_id", convId)
                    .put("count", messages.size)
                    // next_cursor 为 null 表示已经到底（服务端哨兵值 "0" 已在 API 层归一成 null）。
                    .put("next_cursor", nextCursor ?: JSONObject.NULL)
                    .put("has_more", nextCursor != null)
                    .put("note", "这是完整历史，不改变已读状态。要下一页就把 next_cursor 原样传回。")
                    .put("messages", arr)
                    .toString()
            }
        }
    }

    // ---------------------------------------------------------------- 小工具

    /** 业务请求可能**在响应里轮换了令牌**，必须落盘，否则下次刷不动。 */
    private suspend fun persist(context: Context, credentials: EigenFluxCredentials) {
        if (!credentials.isConfigured) return
        EigenFluxRepository.save(context, credentials)
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return buildList {
            for (i in 0 until length()) optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
        }
    }

    private fun tool(name: String, description: String, properties: JSONObject): JSONObject =
        JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", name)
                    .put("description", description)
                    .put("parameters", JSONObject().put("type", "object").put("properties", properties)),
            )

    private fun errorJson(code: String, message: String): String = JSONObject()
        .put("ok", false)
        .put("error", code)
        .put("message", message)
        .toString()
}
