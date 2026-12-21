package io.gatta.core.agent.subagent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Executes durable queued tasks independently of the parent conversation's lifetime.
 *
 * 三条与「能不能在后台跑完」直接相关的行为：
 * 1. 队列非空时申请前台服务租约（acquireLease），队列空了立刻释放——没有这层，
 *    进程被回收时所有 running 任务都会静默变成 interrupted。
 * 2. 每个任务都有截止时间：调用方不传时用 defaultTimeoutSeconds，超时不再永远挂着。
 * 3. 收尾时把真实历史交给 repository，落盘的 resume_history_json 才可能被续跑用到。
 */
internal class SubagentTaskScheduler(
    private val repository: SubagentTaskRepository,
    private val settings: suspend () -> Int,
    private val worker: SubagentTaskWorker,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val now: () -> Long = System::currentTimeMillis,
    /** 返回 false 表示系统拒绝（例如后台启动前台服务受限）；任务照跑，只是不保证不被回收。 */
    private val acquireLease: ((onStop: () -> Unit) -> Boolean)? = null,
    private val releaseLease: (() -> Unit)? = null,
    private val defaultTimeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
) : AutoCloseable {
    private val started = AtomicBoolean(false)
    private val active = ConcurrentHashMap<String, Job>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val leaseHeld = AtomicBoolean(false)
    private val leaseDenied = AtomicBoolean(false)
    private val lastProgressAt = ConcurrentHashMap<String, Long>()

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            repository.recoverAfterProcessRestart()
            repository.cleanupExpired()
            wake.trySend(Unit)
            while (started.get()) {
                wake.receive()
                pump()
            }
        }
        // 过期清理以前只在启动时跑一次；长驻进程不再清理，任务表会一直涨。
        scope.launch {
            while (started.get()) {
                delay(CLEANUP_INTERVAL_MS)
                try {
                    repository.cleanupExpired()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                }
            }
        }
    }

    suspend fun submit(
        parentConversationKey: String,
        parentRunId: String,
        parentToolCallId: String,
        subagentType: String,
        title: String,
        prompt: String,
        customRole: String = "",
        customTools: List<String> = emptyList(),
        timeoutSeconds: Int = 0,
        resumeFromTaskId: String = "",
    ): SubagentTaskRecord {
        check(started.get()) { "SubagentTaskScheduler.start() must be called before submit" }
        val resumeHistory = if (resumeFromTaskId.isNotBlank()) {
            // 三种情况要分开报，别再统一说成「可能已被清理」：
            // 任务不存在（真被清理）/ 任务还没结束 / 任务结束了但没留下历史。
            val source = repository.task(resumeFromTaskId)
                ?: error("没有找到任务 $resumeFromTaskId（可能已被清理，或不属于当前会话）")
            if (source.parentConversationKey != parentConversationKey) {
                error("任务 $resumeFromTaskId 属于另一个会话，不能跨会话续跑")
            }
            if (source.status == "queued" || source.status == "running") {
                error("任务 $resumeFromTaskId 还在执行（${source.status}），等它结束后再续跑")
            }
            repository.resumeHistory(resumeFromTaskId)
                ?: error(
                    "任务 $resumeFromTaskId 是「${source.status}」，执行时没有留下可续跑的对话历史；" +
                        "超时、取消或被进程中断的任务不保留历史，只能重新开一个任务。",
                )
        } else {
            "[]"
        }
        val effectiveTimeout = if (timeoutSeconds > 0) timeoutSeconds else defaultTimeoutSeconds
        val task = repository.create(
            parentConversationKey = parentConversationKey,
            parentRunId = parentRunId,
            parentToolCallId = parentToolCallId,
            subagentType = subagentType,
            title = title,
            prompt = prompt,
            customRole = customRole,
            customTools = customTools,
            deadlineAt = now() + effectiveTimeout * 1000L,
            resumeHistoryJson = resumeHistory,
        )
        io.gatta.core.agent.runtime.BackgroundLiveMonitorHub.upsertSubagent(
            taskId = task.id,
            conversationKey = parentConversationKey,
            subagentType = task.subagentType,
            title = task.title.ifBlank { task.subagentType },
            status = "queued",
            currentAction = "排队中…",
            startedAt = task.createdAt,
            snapshot = null,
        )
        wake.trySend(Unit)
        return task
    }

    suspend fun cancel(taskId: String): Boolean {
        val activeJob = active[taskId]
        if (activeJob == null) return repository.cancelQueued(taskId)
        worker.cancel(taskId)
        activeJob.cancel(CancellationException("由用户取消"))
        return withContext(NonCancellable) {
            repository.cancelQueued(taskId) || repository.finishCancelled(taskId)
        }
    }

    /** 用户从系统通知里停止执行时调用：取消所有在跑任务，不留下「假运行」。 */
    fun stopAll(reason: String = "由用户从通知停止后台任务") {
        active.keys.toList().forEach { taskId ->
            worker.cancel(taskId)
            active[taskId]?.cancel(CancellationException(reason))
        }
        // 排队中的也要一起取消，否则 pump 会把它们重新拉起来，等于「停了又自己跑」。
        scope.launch { repository.cancelAllQueued(reason) }
    }

    private suspend fun pump() {
        val maximum = settings().coerceIn(
            SubagentTaskRepository.MIN_MAX_CONCURRENCY,
            SubagentTaskRepository.MAX_MAX_CONCURRENCY,
        )
        val freeSlots = (maximum - active.size).coerceAtLeast(0)
        if (freeSlots > 0) {
            // 只取真正要启动的那几条，不再每轮拉全表过滤。
            val queued = repository.queued(freeSlots)
            queued.forEach { row ->
                if (active.containsKey(row.id)) return@forEach
                val timedOutByWatchdog = AtomicBoolean(false)
                val job = scope.launch(start = CoroutineStart.LAZY) {
                    var terminalMarked = false
                    try {
                        if (!repository.claim(row.id)) return@launch
                        val remaining = row.deadlineAt?.minus(now())
                        if (remaining != null && remaining <= 0L) {
                            val queueTimeoutMsg = "任务在排队阶段就已超过截止时间，尚未开始执行"
                            repository.timeOut(row.id, queueTimeoutMsg)
                            io.gatta.core.agent.runtime.BackgroundLiveMonitorHub.markSubagentTerminal(
                                row.id, SubagentActivitySnapshot.STATUS_FAILED, "排队超时",
                            )
                            terminalMarked = true
                            publishCompletion(row, status = "timed_out", output = "", error = queueTimeoutMsg)
                            return@launch
                        }
                        val outcome = worker.execute(row) { action ->
                            throttleProgress(row.id, action)
                        }
                        repository.complete(row.id, outcome.output, outcome.historyJson)
                        io.gatta.core.agent.runtime.BackgroundLiveMonitorHub.markSubagentTerminal(
                            row.id, SubagentActivitySnapshot.STATUS_COMPLETED, "已完成",
                        )
                        terminalMarked = true
                        publishCompletion(row, status = "completed", output = outcome.output, error = "")
                    } catch (cancelled: CancellationException) {
                        if (timedOutByWatchdog.get()) {
                            terminalMarked = true
                        } else {
                            val partial = runCatching { worker.partialOutput(row.id) }.getOrDefault("")
                            withContext(NonCancellable) {
                                repository.cancelQueued(row.id) || repository.finishCancelled(row.id, partialOutput = partial)
                            }
                        }
                    } catch (failure: Throwable) {
                        io.gatta.core.agent.runtime.BackgroundLiveMonitorHub.markSubagentTerminal(
                            row.id,
                            SubagentActivitySnapshot.STATUS_FAILED,
                            failure.message ?: failure.javaClass.simpleName,
                        )
                        terminalMarked = true
                        val fallbackPartial = runCatching { worker.partialOutput(row.id) }.getOrDefault("")
                        val finalError = if (failure is SubagentTaskFailure) {
                            failure.message ?: "子任务执行失败"
                        } else {
                            failure.message ?: failure.javaClass.simpleName
                        }
                        val finalPartial = if (failure is SubagentTaskFailure) {
                            failure.partialOutput.ifBlank { fallbackPartial }
                        } else {
                            fallbackPartial
                        }
                        withContext(NonCancellable) {
                            if (failure is SubagentTaskFailure) {
                                repository.fail(
                                    taskId = row.id,
                                    error = finalError,
                                    partialOutput = finalPartial,
                                    resumeHistoryJson = failure.historyJson,
                                )
                            } else {
                                repository.fail(
                                    taskId = row.id,
                                    error = finalError,
                                    partialOutput = finalPartial,
                                )
                            }
                        }
                        publishCompletion(row, status = "failed", output = finalPartial, error = finalError)
                    } finally {
                        if (!terminalMarked) {
                            io.gatta.core.agent.runtime.BackgroundLiveMonitorHub.markSubagentTerminal(
                                row.id, SubagentActivitySnapshot.STATUS_CANCELLED, "已停止",
                            )
                        }
                        active.remove(row.id)
                        lastProgressAt.remove(row.id)
                        // 先唤醒 pump 补位，由 pump 统一判断租约，避免完成-启动之间租约闪断。
                        wake.trySend(Unit)
                    }
                }
                active[row.id] = job
                // 截止时间不再靠 withTimeout 兜：子任务里的阻塞调用（shell、HTTP）不会在挂起点之外
                // 响应取消，实测「设 3 秒超时」会拖到 37 秒才落库。改成独立看门狗：到点立刻写终态，
                // 再去取消 worker，用户看到的是「到点就超时」，而不是「到点后还转圈很久」。
                val watchdog = row.deadlineAt?.let { deadline ->
                    scope.launch {
                        delay((deadline - now()).coerceAtLeast(0L))
                        if (!active.containsKey(row.id)) return@launch
                        // 先采集已经落盘的文件与部分输出，避免超时把前几十分钟的产物一并清空。
                        val partial = runCatching { worker.partialOutput(row.id) }.getOrDefault("")
                        // 先落终态再取消：timeOut 只对 running 生效，若此刻还在 claim 的窗口里
                        // 就会返回 false，这时不能取消 job——否则任务留在 queued，pump 会反复捡起来。
                        val marked = withContext(NonCancellable) {
                            repository.timeOut(row.id, TIMEOUT_MESSAGE, partialOutput = partial)
                        }
                        if (!marked) return@launch
                        timedOutByWatchdog.set(true)
                        io.gatta.core.agent.runtime.BackgroundLiveMonitorHub.markSubagentTerminal(
                            row.id, SubagentActivitySnapshot.STATUS_FAILED, "执行超时",
                        )
                        publishCompletion(row, status = "timed_out", output = partial, error = TIMEOUT_MESSAGE)
                        worker.cancel(row.id)
                        job.cancel(CancellationException(TIMEOUT_MESSAGE))
                    }
                }
                watchdog?.let { watch -> job.invokeOnCompletion { watch.cancel() } }
                job.start()
            }
        }
        syncLease(hasQueued = repository.queuedCount() > 0)
    }

    /**
     * 进度写库节流：子智能体的每个子步骤都回调一次，原实现每次都 runBlocking 写一次数据库。
     * 300ms 内的重复进度直接丢弃，收尾状态仍然由 finish 覆盖，不会丢终态。
     */
    private fun throttleProgress(taskId: String, action: String) {
        val stamp = now()
        val previous = lastProgressAt[taskId] ?: Long.MIN_VALUE
        if (stamp - previous < PROGRESS_MIN_INTERVAL_MS) return
        lastProgressAt[taskId] = stamp
        scope.launch {
            try {
                repository.updateProgress(taskId, action)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
            }
        }
    }

    private fun publishCompletion(
        row: SubagentTaskRecord,
        status: String,
        output: String,
        error: String,
    ) {
        val parsed = SubagentDelivery.split(output)
        SubagentCompletionBus.publish(
            SubagentTerminalEvent(
                taskId = row.id,
                conversationKey = row.parentConversationKey,
                subagentType = row.subagentType,
                title = row.title,
                status = status,
                output = output,
                error = error,
                files = parsed.files,
                parentQuestion = parsed.parentQuestion,
                completedAt = now(),
            ),
        )
    }

    /** 队列有活动任务就保住前台服务，空了立刻放掉；被系统拒绝时只记一次，不反复重试。 */
    private fun syncLease(hasQueued: Boolean) {
        val need = active.isNotEmpty() || hasQueued
        if (!need) {
            if (leaseHeld.compareAndSet(true, false)) releaseLease?.invoke()
            leaseDenied.set(false)
            return
        }
        if (leaseHeld.get()) return
        if (leaseDenied.get()) return
        val granted = acquireLease?.invoke { stopAll() } ?: false
        if (granted) leaseHeld.set(true) else leaseDenied.set(true)
    }

    override fun close() {
        if (!started.compareAndSet(true, false)) return
        active.keys.forEach(worker::cancel)
        active.values.forEach { it.cancel() }
        wake.close()
        scope.cancel()
        if (leaseHeld.compareAndSet(true, false)) releaseLease?.invoke()
    }

    companion object {
        /** 默认 30 分钟；调用方可用 timeout_seconds 覆盖。 */
        const val DEFAULT_TIMEOUT_SECONDS = 1_800
        /** 超时文案：不承诺「保留进度」，超时任务只保留了最后动作，没有可续跑的对话历史。 */
        const val TIMEOUT_MESSAGE = "任务执行超过截止时间，已中断；此任务只保留了最后的动作记录，没有可续跑的对话历史"
        private const val CLEANUP_INTERVAL_MS = 10L * 60L * 1000L
        private const val PROGRESS_MIN_INTERVAL_MS = 300L
    }
}

/** 一次后台执行的完整结果：给用户看的摘要 + 可以落盘续跑的历史。 */
internal data class SubagentTaskOutcome(
    val output: String,
    val historyJson: String = "[]",
)

/**
 * 执行失败的携带版本：失败也要把已经产生的对话历史带出来。
 * 只有 completion 才写历史的话，「失败后接着聊」——最需要续跑的场景——永远没有上下文可用。
 */
internal class SubagentTaskFailure(
    message: String,
    val historyJson: String = "[]",
    val partialOutput: String = "",
) : Exception(message)

internal fun interface SubagentTaskWorker {
    suspend fun execute(task: SubagentTaskRecord, onProgress: (String) -> Unit): SubagentTaskOutcome

    /** 返回运行中已经写出的文件清单或部分文字，供超时/取消时抢救落盘。 */
    fun partialOutput(taskId: String): String = ""

    fun cancel(taskId: String) = Unit
}
