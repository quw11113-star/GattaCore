package io.gatta.core.agent.runtime

import io.gatta.core.agent.subagent.SubagentActivitySnapshot
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 进程内后台实况总线：
 * 将异步智能体（SubagentActivitySnapshot 全量步骤）与异步终端命令（terminal_job 日志尾流）
 * 实时投影到主对话界面的飞行仪表条，无后台任务时保持空集合（零 UI 占用）。
 */
internal object BackgroundLiveMonitorHub {

    data class LiveSubagentItem(
        val taskId: String,
        val conversationKey: String,
        val subagentType: String,
        val title: String,
        val status: String,
        val currentAction: String,
        val startedAt: Long,
        val updatedAt: Long,
        val snapshot: SubagentActivitySnapshot?,
    ) {
        val isRunning: Boolean
            get() = status == "queued" || status == SubagentActivitySnapshot.STATUS_RUNNING
    }

    data class LiveCommandItem(
        val jobId: String,
        val description: String,
        val command: String,
        val environment: String,
        val identity: String,
        val status: String,
        val running: Boolean,
        val startedAt: Long,
        val completedAt: Long?,
        val exitCode: Int?,
        val logTail: String,
        val conversationKey: String = "",
    )

    /** 当前正在显示的会话：后台任务本身是进程级的，靠这个焦点把别的对话的记录挡在界面外。 */
    @Volatile
    private var focusedConversation: String? = null

    fun focusConversation(key: String?) {
        focusedConversation = key?.takeIf { it.isNotBlank() }
    }

    fun focusedConversation(): String = focusedConversation.orEmpty()

    private val subagentMap = ConcurrentHashMap<String, LiveSubagentItem>()
    private val mutableSubagents = MutableStateFlow<List<LiveSubagentItem>>(emptyList())
    val subagents: StateFlow<List<LiveSubagentItem>> = mutableSubagents.asStateFlow()

    private val mutableJobs = MutableStateFlow<List<LiveCommandItem>>(emptyList())
    val jobs: StateFlow<List<LiveCommandItem>> = mutableJobs.asStateFlow()

    private const val TERMINAL_RETENTION_MS = 18_000L

    fun upsertSubagent(
        taskId: String,
        conversationKey: String,
        subagentType: String,
        title: String,
        status: String,
        currentAction: String,
        startedAt: Long,
        snapshot: SubagentActivitySnapshot?,
    ) {
        val now = System.currentTimeMillis()
        val existing = subagentMap[taskId]
        val mergedSnapshot = snapshot ?: existing?.snapshot?.copy(
            status = status,
            currentAction = currentAction.ifBlank { existing.snapshot.currentAction },
        )
        subagentMap[taskId] = LiveSubagentItem(
            taskId = taskId,
            conversationKey = conversationKey.ifBlank { existing?.conversationKey.orEmpty() },
            subagentType = subagentType.ifBlank { existing?.subagentType ?: "subagent" },
            title = title.ifBlank { existing?.title ?: "后台子任务" },
            status = status,
            currentAction = currentAction,
            startedAt = if (startedAt > 0L) startedAt else (existing?.startedAt ?: now),
            updatedAt = now,
            snapshot = mergedSnapshot,
        )
        publishSubagents(now)
    }

    fun markSubagentTerminal(taskId: String, status: String, detail: String) {
        val existing = subagentMap[taskId] ?: return
        if (!existing.isRunning && existing.status == status) return
        val now = System.currentTimeMillis()
        val updatedSnap = existing.snapshot?.copy(
            status = status,
            currentAction = detail.lineSequence().firstOrNull()?.take(80) ?: status,
            error = if (status == SubagentActivitySnapshot.STATUS_FAILED ||
                status == SubagentActivitySnapshot.STATUS_CANCELLED
            ) detail else existing.snapshot.error,
        )
        subagentMap[taskId] = existing.copy(
            status = status,
            currentAction = detail.lineSequence().firstOrNull()?.take(80) ?: status,
            updatedAt = now,
            snapshot = updatedSnap,
        )
        publishSubagents(now)
    }

    fun dismissSubagent(taskId: String) {
        if (subagentMap.remove(taskId) != null) {
            publishSubagents(System.currentTimeMillis())
        }
    }

    private fun publishSubagents(now: Long) {
        subagentMap.entries.removeIf { (_, item) ->
            !item.isRunning && (now - item.updatedAt) > TERMINAL_RETENTION_MS
        }
        mutableSubagents.value = subagentMap.values
            .sortedWith(compareByDescending<LiveSubagentItem> { it.isRunning }.thenByDescending { it.startedAt })
    }

    fun dismissJob(jobId: String) {
        mutableJobs.value = mutableJobs.value.filterNot { it.jobId == jobId }
    }

    fun clearJobs() {
        mutableJobs.value = emptyList()
    }

    fun updateJobs(items: List<LiveCommandItem>) {
        val now = System.currentTimeMillis()
        mutableJobs.value = items
            .filter { item ->
                item.running || (item.completedAt != null && (now - item.completedAt) <= TERMINAL_RETENTION_MS)
            }
            .sortedWith(compareByDescending<LiveCommandItem> { it.running }.thenByDescending { it.startedAt })
    }
}
