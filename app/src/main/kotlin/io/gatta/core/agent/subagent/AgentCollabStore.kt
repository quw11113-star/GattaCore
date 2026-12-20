package io.gatta.core.agent.subagent

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.runBlocking

/**
 * 群聊协作模式。注意：这两个模式**只对「群聊会话」生效**，
 * 普通对话（老框架）永远走单智能体主循环，不会进入这两个分支。
 *
 * - [LEAD]：有主模式，主 AI 接用户消息，用 room_dispatch 拉起实例分工并验收；
 * - [PEER]：无主协作，用户消息广播给全部实例，多实例自主认领、互聊接力。
 */
internal enum class GroupChatMode(val shortLabel: String, val storageValue: String) {
    LEAD("群聊·有主", "lead"),
    PEER("群聊·无主", "peer");

    companion object {
        fun fromStorage(raw: String?): GroupChatMode =
            entries.firstOrNull { it.storageValue == raw } ?: LEAD
    }
}

/**
 * 双框架隔离的唯一状态源：
 *
 * 1. 老框架（侧边栏「新建对话」）：不登记在 [groupIds] 里的会话，永远走单智能体主循环；
 *    唯一允许的附加能力是「后台子任务防遗忘雷达」，由设置面板开关控制。
 * 2. 新框架（侧边栏「新建群聊」）：只有登记进 [groupIds] 的会话才启用 AgentRoomEngine。
 *
 * 群聊会话通过 `pending` 一次性标记落地：点「新建群聊」时设置 pending，
 * 该会话第一次真正跑模型时由 [resolveGroupModeForRun] 落实并清空 pending
 * （pending 有 5 分钟有效期，避免用户中途放弃后误标后续普通会话）。
 */
internal object AgentCollabStore {
    private const val PREFS_NAME = "agent_collab_store"
    private const val KEY_GROUP_IDS = "group_conversation_ids"
    private const val KEY_PENDING = "pending_group_new"
    private const val KEY_PENDING_AT = "pending_group_at"
    private const val KEY_RADAR = "background_radar_enabled"
    private const val KEY_DEFAULT_MODE = "default_group_mode"
    private const val KEY_PEER_COUNT = "default_peer_count"
    private const val PENDING_TTL_MS = 5 * 60 * 1000L

    private var prefs: SharedPreferences? = null

    private val groupIds = mutableStateMapOf<String, Boolean>()
    private val modeOverrides = mutableStateMapOf<String, GroupChatMode>()
    private var pendingGroup by mutableStateOf(false)

    /** UI 用：待落地「新建群聊」标记的可观察镜像（读它会注册 Compose 重组依赖）。 */
    val pendingNextGroupChatState: Boolean get() = pendingGroup

    /** 老框架「后台子任务防遗忘雷达」开关。 */
    var backgroundRadarState by mutableStateOf(true)
        private set

    /** 新建群聊默认模式。 */
    var defaultGroupModeState by mutableStateOf(GroupChatMode.LEAD)
        private set

    /** 无主群聊默认实例数（2 / 3 / 4）。 */
    var defaultPeerCountState by mutableStateOf(3)
        private set

    private fun ensurePrefs(context: Context?): SharedPreferences? {
        val existing = prefs
        if (existing != null) return existing
        val ctx = context?.applicationContext ?: return null
        val created = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = created
        loadFrom(created)
        return created
    }

    private fun loadFrom(p: SharedPreferences) {
        groupIds.clear()
        p.getStringSet(KEY_GROUP_IDS, emptySet()).orEmpty().forEach { groupIds[it] = true }
        backgroundRadarState = p.getBoolean(KEY_RADAR, true)
        defaultGroupModeState = GroupChatMode.fromStorage(p.getString(KEY_DEFAULT_MODE, null))
        defaultPeerCountState = p.getInt(KEY_PEER_COUNT, 3).coerceIn(2, 4)
        pendingGroup = p.getBoolean(KEY_PENDING, false)
    }

    /** 幂等初始化，可在任意 Composable 的 LaunchedEffect 里安全重复调用。 */
    fun init(context: Context) {
        ensurePrefs(context)
    }

    // ------------------------------------------------------------------
    // 群聊会话标记
    // ------------------------------------------------------------------

    /** 侧边栏点「新建群聊」时调用：把下一次创建的会话登记为群聊。 */
    fun markNextConversationAsGroup(context: Context) {
        ensurePrefs(context)
        pendingGroup = true
        prefs?.edit()
            ?.putBoolean(KEY_PENDING, true)
            ?.putLong(KEY_PENDING_AT, System.currentTimeMillis())
            ?.apply()
    }

    /** 侧边栏点「新建对话」时调用：清除可能残留的群聊标记。 */
    fun clearPendingGroup(context: Context) {
        ensurePrefs(context)
        pendingGroup = false
        prefs?.edit()?.putBoolean(KEY_PENDING, false)?.apply()
    }

    fun isGroupConversation(conversationId: String?): Boolean {
        val id = conversationId?.takeIf { it.isNotBlank() } ?: return false
        return groupIds[id] == true
    }

    /** UI 用：已登记群聊，或正等待落地的「新建群聊」。只读，不产生副作用。 */
    fun isGroupOrPending(conversationId: String?): Boolean {
        val id = conversationId?.takeIf { it.isNotBlank() } ?: return false
        if (groupIds[id] == true) return true
        if (!pendingGroup) return false
        val at = prefs?.getLong(KEY_PENDING_AT, 0L) ?: 0L
        return at <= 0L || System.currentTimeMillis() - at <= PENDING_TTL_MS
    }

    /**
     * 运行期用：返回该会话应启用的群聊模式，普通会话返回 null（→ 走老框架单智能体主循环）。
     * 若命中待落地的「新建群聊」，在这里完成登记。
     */
    fun resolveGroupModeForRun(context: Context?, conversationId: String?): GroupChatMode? {
        val id = conversationId?.takeIf { it.isNotBlank() } ?: return null
        val p = ensurePrefs(context)
        if (groupIds[id] == true) return groupModeFor(id)
        if (!pendingGroup && p?.getBoolean(KEY_PENDING, false) != true) return null
        val at = p?.getLong(KEY_PENDING_AT, 0L) ?: 0L
        if (at > 0L && System.currentTimeMillis() - at > PENDING_TTL_MS) {
            pendingGroup = false
            p?.edit()?.putBoolean(KEY_PENDING, false)?.apply()
            return null
        }
        commitGroup(id)
        return groupModeFor(id)
    }

    private fun commitGroup(id: String) {
        groupIds[id] = true
        pendingGroup = false
        val p = prefs ?: return
        val next = p.getStringSet(KEY_GROUP_IDS, emptySet()).orEmpty().toMutableSet()
        next.add(id)
        p.edit()
            .putStringSet(KEY_GROUP_IDS, next)
            .putBoolean(KEY_PENDING, false)
            .apply()
    }

    // ------------------------------------------------------------------
    // 逐会话模式
    // ------------------------------------------------------------------

    fun groupModeFor(conversationId: String?): GroupChatMode {
        val id = conversationId?.takeIf { it.isNotBlank() } ?: return defaultGroupModeState
        return modeOverrides[id] ?: defaultGroupModeState
    }

    fun toggleGroupModeFor(context: Context?, conversationId: String?) {
        val id = conversationId?.takeIf { it.isNotBlank() } ?: return
        ensurePrefs(context)
        val next = if (groupModeFor(id) == GroupChatMode.LEAD) GroupChatMode.PEER else GroupChatMode.LEAD
        modeOverrides[id] = next
    }

    // ------------------------------------------------------------------
    // 设置面板读写
    // ------------------------------------------------------------------

    fun isBackgroundRadarEnabled(context: Context?): Boolean {
        ensurePrefs(context)
        return backgroundRadarState
    }

    fun setBackgroundRadarEnabled(context: Context, enabled: Boolean) {
        ensurePrefs(context)
        backgroundRadarState = enabled
        prefs?.edit()?.putBoolean(KEY_RADAR, enabled)?.apply()
    }

    fun setDefaultGroupMode(context: Context, mode: GroupChatMode) {
        ensurePrefs(context)
        defaultGroupModeState = mode
        prefs?.edit()?.putString(KEY_DEFAULT_MODE, mode.storageValue)?.apply()
    }

    fun setDefaultPeerCount(context: Context, count: Int) {
        ensurePrefs(context)
        val safe = count.coerceIn(2, 4)
        defaultPeerCountState = safe
        prefs?.edit()?.putInt(KEY_PEER_COUNT, safe)?.apply()
    }

    fun defaultPeerCount(context: Context?): Int {
        ensurePrefs(context)
        return defaultPeerCountState
    }
}

/**
 * 经典后台模式防遗忘雷达：**只作用于老框架普通对话**。
 * 在主 AI 每轮推理前检查当前会话的活跃/未读后台子任务，以瞬态雷达简报提醒主 AI 验收，
 * 避免后台跑完的成果被主 AI 遗忘在数据库里。
 */
internal object AgentBackgroundRadar {
    fun buildHint(context: Context, conversationKey: String): String {
        if (conversationKey.isBlank()) return ""
        val tasks = runCatching {
            runBlocking {
                SubagentTaskRuntime.repository(context).recentForConversation(conversationKey, limit = 8)
            }
        }.getOrNull().orEmpty()
        val active = tasks.filter { it.status == "queued" || it.status == "running" }
        val unread = tasks.filter { it.status !in setOf("queued", "running") && !it.resultRead }
        if (active.isEmpty() && unread.isEmpty()) return ""
        return buildString {
            append("[后台任务雷达 · 仅系统状态提醒，勿向用户复述本标签]\n")
            if (unread.isNotEmpty()) {
                append("以下后台子任务已完成且尚未读取，请优先调用 subagent_task_result 验收并向用户汇报：\n")
                unread.forEach { t ->
                    val parsed = SubagentDelivery.split(t.output)
                    val files = parsed.files
                    val pq = parsed.parentQuestion
                    append("- task_id=").append(t.id)
                        .append(" | type=").append(t.subagentType)
                        .append(" | status=").append(t.status)
                        .append(" | title=").append(t.title)
                    if (pq != null) {
                        append(" | [待回复子智能体请示] ").append(pq.question.take(160))
                        if (pq.options.isNotEmpty()) {
                            append(" 选项: ").append(pq.options.joinToString("/"))
                        }
                    }
                    if (files.isNotEmpty()) {
                        val preview = files.take(3).joinToString(", ") { it.path }
                        val more = if (files.size > 3) " 等 ${files.size} 个" else ""
                        append(" | files=").append(files.size).append(" (").append(preview).append(more).append(')')
                    }
                    append('\n')
                }
            }
            if (active.isNotEmpty()) {
                append("以下后台子任务仍在运行中：\n")
                active.forEach { t ->
                    append("- task_id=").append(t.id)
                        .append(" | type=").append(t.subagentType)
                        .append(" | action=").append(t.currentAction).append('\n')
                }
            }
        }.trimEnd()
    }
}

/**
 * 前台群聊发言头标解析器（兼容现有消息存储，零 DB Migration）：
 * 识别 `【实例 1 · 勘察】` 或 `【实例 2 · 代码 → @实例 1】` 并映射为 UI 色标徽章。
 */
internal object AgentRoomSpeakerCodec {
    data class ParsedSpeaker(
        val slotIndex: Int,
        val displayBadge: String,
    )

    private val HEADER_REGEX = Regex("""^【(实例\s*(\d+)[^】]{0,36}|主\s*AI[^】]{0,24})】""")

    fun formatHeader(slotIndex: Int, roleTitle: String, target: String? = null): String {
        val cleanTarget = target?.trim()?.takeIf { it.isNotEmpty() && it != "all" && it != "全体" }
        return if (cleanTarget != null) {
            "【实例 $slotIndex · $roleTitle → @$cleanTarget】"
        } else {
            "【实例 $slotIndex · $roleTitle】"
        }
    }

    fun parseHeader(content: String): ParsedSpeaker? {
        val trimmed = content.trimStart()
        val match = HEADER_REGEX.find(trimmed) ?: return null
        val badge = match.groupValues[1].trim()
        val slot = match.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
        return ParsedSpeaker(slotIndex = slot, displayBadge = badge)
    }

    /** 剥离首行 `【实例 N · ...】` / `【主 AI...】` 头标及其后紧跟的空白与单个换行。 */
    fun stripHeader(content: String): String {
        val leadingWhitespace = content.indexOfFirst { !it.isWhitespace() }.takeIf { it >= 0 } ?: return content
        val trimmed = content.substring(leadingWhitespace)
        val match = HEADER_REGEX.find(trimmed) ?: return content
        var end = match.range.last + 1
        while (end < trimmed.length && (trimmed[end] == ' ' || trimmed[end] == '\t')) {
            end += 1
        }
        if (end < trimmed.length && trimmed[end] == '\r') {
            end += 1
        }
        if (end < trimmed.length && trimmed[end] == '\n') {
            end += 1
        }
        return trimmed.substring(end)
    }
}
