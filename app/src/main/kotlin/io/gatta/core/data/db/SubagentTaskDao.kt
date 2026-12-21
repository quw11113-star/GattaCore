package io.gatta.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** Persistence boundary for task state transitions. Only the scheduler/repository should call mutating operations. */
@Dao
internal abstract class SubagentTaskDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insert(task: SubagentTaskEntity)

    @Query("SELECT * FROM subagent_tasks ORDER BY created_at DESC, id DESC")
    abstract fun observeAll(): Flow<List<SubagentTaskEntity>>

    @Query("SELECT * FROM subagent_tasks ORDER BY created_at DESC, id DESC")
    abstract suspend fun all(): List<SubagentTaskEntity>

    @Query("SELECT * FROM subagent_tasks WHERE id = :taskId LIMIT 1")
    abstract suspend fun get(taskId: String): SubagentTaskEntity?

    @Query("SELECT * FROM subagent_tasks WHERE parent_conversation_key = :conversationKey ORDER BY created_at DESC, id DESC")
    abstract suspend fun forConversation(conversationKey: String): List<SubagentTaskEntity>

    @Query("SELECT * FROM subagent_tasks WHERE id = :taskId AND parent_conversation_key = :conversationKey LIMIT 1")
    abstract suspend fun getForConversation(taskId: String, conversationKey: String): SubagentTaskEntity?

    @Query("SELECT * FROM subagent_tasks WHERE parent_conversation_key = :conversationKey ORDER BY created_at DESC, id DESC LIMIT :limit")
    abstract suspend fun recentForConversation(conversationKey: String, limit: Int): List<SubagentTaskEntity>

    /** 会话自动接力：把仍可交付（未终态或终态未读）的子任务改挂到新会话。 */
    @Query(
        "UPDATE subagent_tasks SET parent_conversation_key = :toConversationKey, updated_at = :now " +
            "WHERE parent_conversation_key = :fromConversationKey AND (" +
            "status IN ('queued', 'running') OR (" +
            "status IN ('completed', 'failed', 'timed_out', 'interrupted', 'cancelled') AND result_read = 0))",
    )
    abstract suspend fun rebindActionableConversation(
        fromConversationKey: String,
        toConversationKey: String,
        now: Long,
    ): Int

    /** Atomic claim: competing workers cannot both move the same queued task to running. */
    @Query("UPDATE subagent_tasks SET status = 'running', current_action = :action, started_at = :now, updated_at = :now WHERE id = :taskId AND status = 'queued'")
    abstract suspend fun claimQueued(taskId: String, now: Long, action: String = "正在启动…"): Int

    @Query("UPDATE subagent_tasks SET current_action = :action, updated_at = :now WHERE id = :taskId AND status = 'running'")
    abstract suspend fun updateProgress(taskId: String, action: String, now: Long): Int

    @Query("SELECT COALESCE(MAX(completion_order), 0) + 1 FROM subagent_tasks")
    protected abstract suspend fun nextCompletionOrder(): Long

    @Query("UPDATE subagent_tasks SET status = :status, output = :output, error = :error, resume_history_json = :history, current_action = :action, completed_at = :now, updated_at = :now, completion_order = :order WHERE id = :taskId AND status = 'running'")
    protected abstract suspend fun finishRunningRow(
        taskId: String,
        status: String,
        output: String,
        error: String,
        history: String,
        action: String,
        now: Long,
        order: Long,
    ): Int

    @Transaction
    open suspend fun finishRunning(
        taskId: String,
        status: String,
        output: String,
        error: String = "",
        history: String = "[]",
        now: Long,
    ): Boolean {
        require(status in SubagentTaskEntity.TERMINAL_STATUSES && status != SubagentTaskEntity.STATUS_INTERRUPTED) {
            "Invalid scheduler terminal status: $status"
        }
        val order = nextCompletionOrder()
        val action = when (status) {
            SubagentTaskEntity.STATUS_COMPLETED -> "已完成"
            SubagentTaskEntity.STATUS_FAILED -> "执行失败"
            SubagentTaskEntity.STATUS_TIMED_OUT -> "已超时"
            SubagentTaskEntity.STATUS_CANCELLED -> "已取消"
            else -> status
        }
        return finishRunningRow(taskId, status, output, error, history, action, now, order) == 1
    }

    @Query("UPDATE subagent_tasks SET status = 'cancelled', error = :reason, current_action = '已取消', completed_at = :now, updated_at = :now, completion_order = :order WHERE id = :taskId AND status = 'queued'")
    protected abstract suspend fun cancelQueuedRow(taskId: String, reason: String, now: Long, order: Long): Int

    @Transaction
    open suspend fun cancelQueued(taskId: String, reason: String, now: Long): Boolean =
        cancelQueuedRow(taskId, reason, now, nextCompletionOrder()) == 1

    @Query("SELECT id FROM subagent_tasks WHERE status = 'queued' ORDER BY created_at ASC, id ASC")
    protected abstract suspend fun queuedTaskIds(): List<String>

    /** 批量取消排队任务：逐条分配 completion_order，否则它们会排到未读结果队列最前面。 */
    @Transaction
    open suspend fun cancelAllQueued(reason: String, now: Long): Int {
        var changed = 0
        queuedTaskIds().forEach { taskId ->
            changed += cancelQueuedRow(taskId, reason, now, nextCompletionOrder())
        }
        return changed
    }

    @Query("SELECT id FROM subagent_tasks WHERE status = 'running' ORDER BY created_at ASC, id ASC")
    protected abstract suspend fun runningTaskIds(): List<String>

    @Query("UPDATE subagent_tasks SET status = 'interrupted', error = :reason, current_action = '已中断', completed_at = :now, updated_at = :now, completion_order = :order WHERE id = :taskId AND status = 'running'")
    protected abstract suspend fun interruptRunningRow(taskId: String, reason: String, now: Long, order: Long): Int

    @Transaction
    open suspend fun markAllRunningInterrupted(reason: String, now: Long): Int {
        var changed = 0
        runningTaskIds().forEach { taskId ->
            changed += interruptRunningRow(taskId, reason, now, nextCompletionOrder())
        }
        return changed
    }

    @Query("UPDATE subagent_tasks SET result_read = 1, read_at = :now, updated_at = :now WHERE id = :taskId AND status IN ('completed', 'failed', 'timed_out', 'interrupted', 'cancelled') AND result_read = 0")
    abstract suspend fun markResultRead(taskId: String, now: Long): Int

    @Query("UPDATE subagent_tasks SET result_read = 1, read_at = :now, updated_at = :now WHERE id = :taskId AND parent_conversation_key = :conversationKey AND status IN ('completed', 'failed', 'timed_out', 'interrupted', 'cancelled') AND result_read = 0")
    abstract suspend fun markConversationResultRead(taskId: String, conversationKey: String, now: Long): Int

    @Query("DELETE FROM subagent_tasks WHERE status IN ('completed', 'failed', 'timed_out', 'interrupted', 'cancelled') AND ((result_read = 1 AND read_at <= :readCutoff) OR (result_read = 0 AND completed_at <= :unreadCutoff))")
    abstract suspend fun deleteExpiredTerminalTasks(readCutoff: Long, unreadCutoff: Long): Int

    /** 只取真正需要的排队任务，避免每轮 pump 扫全表。 */
    @Query("SELECT * FROM subagent_tasks WHERE status = 'queued' ORDER BY created_at ASC, id ASC LIMIT :limit")
    abstract suspend fun queuedTasks(limit: Int): List<SubagentTaskEntity>

    @Query("SELECT COUNT(*) FROM subagent_tasks WHERE status = 'queued'")
    abstract suspend fun queuedCount(): Int

    @Query("SELECT * FROM subagent_tasks WHERE status IN ('completed', 'failed', 'timed_out', 'interrupted', 'cancelled') AND result_read = 0 ORDER BY completion_order ASC, completed_at ASC, id ASC")
    abstract suspend fun unreadResultsInCompletionOrder(): List<SubagentTaskEntity>
}
