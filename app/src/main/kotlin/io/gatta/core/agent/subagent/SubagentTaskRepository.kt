package io.gatta.core.agent.subagent

import android.content.Context
import io.gatta.core.data.db.GattaDatabase
import io.gatta.core.data.db.SubagentTaskDao
import io.gatta.core.data.db.SubagentTaskEntity
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Durable task lifecycle boundary. It stores task state; scheduling and model execution are intentionally separate. */
internal class SubagentTaskRepository(
    private val dao: SubagentTaskDao,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
) {
    fun observeAll(): Flow<List<SubagentTaskRecord>> = dao.observeAll().map { rows -> rows.map { it.toRecord() } }

    suspend fun all(): List<SubagentTaskRecord> = withContext(Dispatchers.IO) { dao.all().map { it.toRecord() } }

    /** 只取待跑队列里最靠前的 limit 条；调度器每轮不再拉全表。 */
    suspend fun queued(limit: Int): List<SubagentTaskRecord> = withContext(Dispatchers.IO) {
        dao.queuedTasks(limit.coerceIn(1, MAX_PUMP_BATCH)).map { it.toRecord() }
    }

    suspend fun queuedCount(): Int = withContext(Dispatchers.IO) { dao.queuedCount() }

    /** 已落盘的可续跑上下文；没有真实历史时返回 null，绝不返回 "[]" 冒充。 */
    suspend fun resumeHistory(taskId: String): String? = withContext(Dispatchers.IO) {
        dao.get(taskId)?.resumeHistoryJson?.takeIf { it.isNotBlank() && it != "[]" }
    }

    suspend fun task(taskId: String): SubagentTaskRecord? = withContext(Dispatchers.IO) {
        dao.get(taskId)?.toRecord()
    }

    suspend fun recentForConversation(conversationKey: String, limit: Int = 20): List<SubagentTaskRecord> =
        withContext(Dispatchers.IO) {
            require(conversationKey.isNotBlank()) { "conversationKey must not be blank" }
            dao.recentForConversation(conversationKey, limit.coerceIn(1, 50)).map { it.toRecord() }
        }

    /** 会话自动接力：把仍在跑或尚未读取结果的子任务改挂到接力后的新会话，结果回报不再落回旧会话。 */
    suspend fun rebindActionableConversation(fromConversationKey: String, toConversationKey: String): Int =
        withContext(Dispatchers.IO) {
            val from = fromConversationKey.trim()
            val to = toConversationKey.trim()
            if (from.isBlank() || to.isBlank() || from == to) return@withContext 0
            dao.rebindActionableConversation(from, to, clock())
        }

    /** Scope result reads to the calling conversation; never return another chat's task by ID. */
    suspend fun readResultForConversation(conversationKey: String, taskId: String): SubagentTaskRecord? =
        withContext(Dispatchers.IO) {
            require(conversationKey.isNotBlank()) { "conversationKey must not be blank" }
            val row = dao.getForConversation(taskId, conversationKey) ?: return@withContext null
            if (row.status in SubagentTaskEntity.TERMINAL_STATUSES && !row.resultRead) {
                dao.markConversationResultRead(taskId, conversationKey, clock())
            }
            dao.getForConversation(taskId, conversationKey)?.toRecord()
        }

    suspend fun create(
        parentConversationKey: String,
        parentRunId: String = "",
        parentToolCallId: String = "",
        subagentType: String,
        title: String,
        prompt: String,
        customRole: String = "",
        customTools: List<String> = emptyList(),
        deadlineAt: Long? = null,
        resumeHistoryJson: String = "[]",
    ): SubagentTaskRecord = withContext(Dispatchers.IO) {
        require(parentConversationKey.isNotBlank()) { "parentConversationKey must not be blank" }
        require(subagentType.isNotBlank()) { "subagentType must not be blank" }
        require(prompt.isNotBlank()) { "prompt must not be blank" }
        require(prompt.length <= MAX_PROMPT_CHARS) { "prompt exceeds $MAX_PROMPT_CHARS characters" }
        require(title.length <= MAX_TITLE_CHARS) { "title exceeds $MAX_TITLE_CHARS characters" }
        val now = clock()
        val row = SubagentTaskEntity(
            id = idFactory(),
            parentConversationKey = parentConversationKey,
            parentRunId = parentRunId,
            parentToolCallId = parentToolCallId,
            subagentType = subagentType.trim().take(MAX_TYPE_CHARS),
            title = title.trim(),
            prompt = prompt.trim(),
            customRole = customRole.take(MAX_CUSTOM_ROLE_CHARS),
            customToolsJson = org.json.JSONArray(customTools.take(MAX_CUSTOM_TOOLS).map { it.take(MAX_TYPE_CHARS) }).toString(),
            currentAction = ACTION_QUEUED,
            createdAt = now,
            updatedAt = now,
            deadlineAt = deadlineAt,
            resumeHistoryJson = resumeHistoryJson.take(MAX_HISTORY_CHARS),
        )
        dao.insert(row)
        row.toRecord()
    }

    suspend fun claim(taskId: String, action: String = ACTION_STARTING): Boolean = withContext(Dispatchers.IO) {
        dao.claimQueued(taskId, now = clock(), action = action.take(MAX_ACTION_CHARS)) == 1
    }

    suspend fun updateProgress(taskId: String, action: String): Boolean = withContext(Dispatchers.IO) {
        dao.updateProgress(taskId, action.take(MAX_ACTION_CHARS), clock()) == 1
    }

    suspend fun complete(taskId: String, output: String, resumeHistoryJson: String = "[]"): Boolean =
        finish(taskId, SubagentTaskEntity.STATUS_COMPLETED, output, history = resumeHistoryJson)

    suspend fun fail(
        taskId: String,
        error: String,
        partialOutput: String = "",
        resumeHistoryJson: String = "[]",
    ): Boolean = finish(
        taskId,
        SubagentTaskEntity.STATUS_FAILED,
        output = partialOutput,
        error = error,
        history = resumeHistoryJson,
    )

    suspend fun timeOut(taskId: String, error: String = "任务执行超时", partialOutput: String = ""): Boolean =
        finish(taskId, SubagentTaskEntity.STATUS_TIMED_OUT, output = partialOutput, error = error)

    suspend fun finishCancelled(taskId: String, reason: String = "由用户取消", partialOutput: String = ""): Boolean =
        finish(taskId, SubagentTaskEntity.STATUS_CANCELLED, output = partialOutput, error = reason)

    /** Queued tasks can be cancelled without ever entering the worker pool. */
    suspend fun cancelQueued(taskId: String, reason: String = "由用户取消"): Boolean = withContext(Dispatchers.IO) {
        dao.cancelQueued(taskId, reason.take(MAX_ERROR_CHARS), clock())
    }

    /** 用户主动停止后台执行时用：排队中的任务一并取消，不让它们在下一次 pump 里自己爬起来。 */
    suspend fun cancelAllQueued(reason: String = "由用户取消"): Int = withContext(Dispatchers.IO) {
        dao.cancelAllQueued(reason.take(MAX_ERROR_CHARS), clock())
    }

    suspend fun markResultRead(taskId: String): Boolean = withContext(Dispatchers.IO) {
        dao.markResultRead(taskId, clock()) == 1
    }

    /**
     * 按完成顺序列出未读终态结果。
     *
     * **当前没有生产调用者**：用户明确要求「不要往对话里自动注入完成摘要」，
     * 读结果是主 Agent 主动调 `subagent_task_result`。这个方法留着给以后的通知/汇总用，
     * 别当成已经在生效的机制。
     */
    suspend fun unreadResultsInCompletionOrder(): List<SubagentTaskRecord> = withContext(Dispatchers.IO) {
        dao.unreadResultsInCompletionOrder().map { it.toRecord() }
    }

    /** Call once when a scheduler process starts. Queued tasks remain queued; orphaned running work is never replayed implicitly. */
    suspend fun recoverAfterProcessRestart(reason: String = "应用进程重启，任务未自动续跑"): Int = withContext(Dispatchers.IO) {
        dao.markAllRunningInterrupted(reason.take(MAX_ERROR_CHARS), clock())
    }

    /** Read results expire 30 minutes after being read; unread terminal results expire 24 hours after completion. */
    suspend fun cleanupExpired(): Int = withContext(Dispatchers.IO) {
        val now = clock()
        dao.deleteExpiredTerminalTasks(
            readCutoff = now - READ_RESULT_RETENTION_MS,
            unreadCutoff = now - UNREAD_RESULT_RETENTION_MS,
        )
    }

    private suspend fun finish(
        taskId: String,
        status: String,
        output: String,
        error: String = "",
        history: String = "[]",
    ): Boolean = withContext(Dispatchers.IO) {
        dao.finishRunning(
            taskId = taskId,
            status = status,
            output = output.take(MAX_OUTPUT_CHARS),
            error = error.take(MAX_ERROR_CHARS),
            history = history.take(MAX_HISTORY_CHARS),
            now = clock(),
        )
    }

    private fun SubagentTaskEntity.toRecord() = SubagentTaskRecord(
        id = id,
        parentConversationKey = parentConversationKey,
        parentRunId = parentRunId,
        parentToolCallId = parentToolCallId,
        subagentType = subagentType,
        title = title,
        status = status,
        prompt = prompt,
        customRole = customRole,
        customTools = runCatching {
            val array = org.json.JSONArray(customToolsJson)
            (0 until array.length()).map { array.getString(it) }
        }.getOrDefault(emptyList()),
        currentAction = currentAction,
        output = output,
        error = error,
        resumeHistoryJson = resumeHistoryJson,
        resultRead = resultRead,
        createdAt = createdAt,
        updatedAt = updatedAt,
        startedAt = startedAt,
        completedAt = completedAt,
        completionOrder = completionOrder,
        deadlineAt = deadlineAt,
        readAt = readAt,
    )

    companion object {
        const val DEFAULT_MAX_CONCURRENCY = 3
        const val MIN_MAX_CONCURRENCY = 1
        const val MAX_MAX_CONCURRENCY = 8
        const val READ_RESULT_RETENTION_MS = 30L * 60L * 1000L
        const val UNREAD_RESULT_RETENTION_MS = 24L * 60L * 60L * 1000L
        private const val MAX_PROMPT_CHARS = 16_000
        private const val MAX_TITLE_CHARS = 240
        private const val MAX_TYPE_CHARS = 48
        private const val MAX_ACTION_CHARS = 500
        private const val MAX_CUSTOM_ROLE_CHARS = 8_000
        private const val MAX_CUSTOM_TOOLS = 64
        private const val MAX_OUTPUT_CHARS = 100_000
        private const val MAX_ERROR_CHARS = 4_000
        private const val MAX_HISTORY_CHARS = 1_000_000
        private const val ACTION_QUEUED = "排队中"
        private const val MAX_PUMP_BATCH = 8
        private const val ACTION_STARTING = "正在启动…"
    }
}

internal data class SubagentTaskRecord(
    val id: String,
    val parentConversationKey: String,
    val parentRunId: String,
    val parentToolCallId: String,
    val subagentType: String,
    val title: String,
    val status: String,
    val prompt: String,
    val customRole: String,
    val customTools: List<String>,
    val currentAction: String,
    val output: String,
    val error: String,
    val resumeHistoryJson: String,
    val resultRead: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val startedAt: Long?,
    val completedAt: Long?,
    val completionOrder: Long,
    val deadlineAt: Long?,
    val readAt: Long?,
)

internal fun SubagentTaskRepository.Companion.from(context: Context): SubagentTaskRepository =
    SubagentTaskRepository(GattaDatabase.get(context.applicationContext).subagentTaskDao())
