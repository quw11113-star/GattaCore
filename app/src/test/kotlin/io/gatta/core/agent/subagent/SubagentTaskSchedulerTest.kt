package io.gatta.core.agent.subagent

import android.content.Context
import androidx.room.Room
import io.gatta.core.data.db.GattaDatabase
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SubagentTaskSchedulerTest {
    @Test
    fun executesQueuedTasksUnderConfiguredConcurrencyAndPersistsCompletion() = runBlocking {
        val context = RuntimeEnvironment.getApplication() as Context
        val database = Room.inMemoryDatabaseBuilder(context, GattaDatabase::class.java).build()
        val repository = SubagentTaskRepository(database.subagentTaskDao())
        val active = AtomicInteger()
        val maximumSeen = AtomicInteger()
        val scheduler = SubagentTaskScheduler(
            repository = repository,
            settings = { 2 },
            worker = SubagentTaskWorker { task, progress ->
                val count = active.incrementAndGet()
                maximumSeen.updateAndGet { previous -> maxOf(previous, count) }
                try {
                    progress("working ${task.id}")
                    delay(60)
                    SubagentTaskOutcome("output-${task.id}")
                } finally {
                    active.decrementAndGet()
                }
            },
        )
        try {
            scheduler.start()
            val submitted = (1..3).map { index ->
                scheduler.submit("conversation", "parent", "call-$index", "explore", "task-$index", "prompt-$index")
            }
            repeat(100) {
                if (repository.all().count { it.status in setOf("completed", "failed", "timed_out") } == 3) return@repeat
                delay(25)
            }
            val rows = repository.all().filter { row -> submitted.any { it.id == row.id } }
            assertEquals(3, rows.size)
            assertTrue(rows.all { it.status == "completed" })
            assertTrue(rows.all { it.output == "output-${it.id}" })
            assertTrue("concurrency should never exceed 2, got $maximumSeen", maximumSeen.get() <= 2)
            assertEquals(3, rows.map { it.completionOrder }.toSet().size)
        } finally {
            scheduler.close()
            database.close()
        }
    }

    @Test
    fun cancellingRunningTaskCancelsItsWorkerAndPersistsCancelledStatus() = runBlocking {
        val context = RuntimeEnvironment.getApplication() as Context
        val database = Room.inMemoryDatabaseBuilder(context, GattaDatabase::class.java).build()
        val repository = SubagentTaskRepository(database.subagentTaskDao())
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val cancellationObserved = java.util.concurrent.atomic.AtomicBoolean(false)
        val worker = object : SubagentTaskWorker {
            override suspend fun execute(task: SubagentTaskRecord, onProgress: (String) -> Unit): SubagentTaskOutcome {
                started.complete(Unit)
                try {
                    delay(30_000)
                    return SubagentTaskOutcome("unexpected")
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    cancellationObserved.set(true)
                    throw cancelled
                }
            }
        }
        val scheduler = SubagentTaskScheduler(repository, { 1 }, worker)
        try {
            scheduler.start()
            val task = scheduler.submit("conversation", "parent", "cancel-call", "explore", "cancel me", "prompt")
            started.await()
            assertTrue(scheduler.cancel(task.id))
            repeat(100) {
                if (repository.task(task.id)?.status == "cancelled") return@repeat
                delay(10)
            }
            assertEquals("cancelled", repository.task(task.id)?.status)
            assertTrue(cancellationObserved.get())
        } finally {
            scheduler.close()
            database.close()
        }
    }


    @Test
    fun cancellingQueuedTaskPersistsCancelledWithoutStartingWorker() = runBlocking {
        val context = RuntimeEnvironment.getApplication() as Context
        val database = Room.inMemoryDatabaseBuilder(context, GattaDatabase::class.java).build()
        val repository = SubagentTaskRepository(database.subagentTaskDao())
        val executions = AtomicInteger()
        val scheduler = SubagentTaskScheduler(
            repository = repository,
            settings = { 1 },
            worker = SubagentTaskWorker { _, _ ->
                executions.incrementAndGet()
                SubagentTaskOutcome("should not run")
            },
        )
        try {
            scheduler.start()
            val task = scheduler.submit("conversation", "parent", "queued-cancel", "explore", "queued", "prompt")
            assertTrue(scheduler.cancel(task.id))
            delay(100)
            assertEquals("cancelled", repository.task(task.id)?.status)
            assertEquals(0, executions.get())
        } finally {
            scheduler.close()
            database.close()
        }
    }

    @Test
    fun failedTaskPreservesPartialOutputAndRecordedFiles() = runBlocking {
        val context = RuntimeEnvironment.getApplication() as Context
        val database = Room.inMemoryDatabaseBuilder(context, GattaDatabase::class.java).build()
        val repository = SubagentTaskRepository(database.subagentTaskDao())
        val partial = SubagentDelivery.compose(
            "已完成前半段",
            listOf(SubagentArtifact("/workspace/part1.txt", "write_file", "linux", "user", 99L)),
        )
        val scheduler = SubagentTaskScheduler(
            repository = repository,
            settings = { 1 },
            worker = SubagentTaskWorker { _, _ ->
                throw SubagentTaskFailure("HTTP 503", historyJson = "[]", partialOutput = partial)
            },
        )
        try {
            scheduler.start()
            val task = scheduler.submit("conversation", "parent", "fail-call", "coder", "fail with files", "prompt")
            repeat(100) {
                if (repository.task(task.id)?.status == "failed") return@repeat
                delay(15)
            }
            val failed = repository.task(task.id)!!
            assertEquals("failed", failed.status)
            assertEquals(partial, failed.output)
            assertEquals(1, SubagentDelivery.split(failed.output).files.size)
        } finally {
            scheduler.close()
            database.close()
        }
    }

    @Test
    fun timedOutTaskPreservesWorkerPartialDelivery() = runBlocking {
        val context = RuntimeEnvironment.getApplication() as Context
        val database = Room.inMemoryDatabaseBuilder(context, GattaDatabase::class.java).build()
        val repository = SubagentTaskRepository(database.subagentTaskDao())
        val partial = SubagentDelivery.compose(
            "超时前已落盘",
            listOf(SubagentArtifact("/workspace/draft.md", "write_file", "linux", "user", 64L)),
        )
        val worker = object : SubagentTaskWorker {
            override suspend fun execute(task: SubagentTaskRecord, onProgress: (String) -> Unit): SubagentTaskOutcome {
                delay(30_000)
                return SubagentTaskOutcome("never")
            }

            override fun partialOutput(taskId: String): String = partial
        }
        val scheduler = SubagentTaskScheduler(repository, { 1 }, worker)
        try {
            scheduler.start()
            val task = scheduler.submit(
                parentConversationKey = "conversation",
                parentRunId = "parent",
                parentToolCallId = "timeout-call",
                subagentType = "coder",
                title = "timeout with files",
                prompt = "prompt",
                timeoutSeconds = 1,
            )
            repeat(150) {
                if (repository.task(task.id)?.status == "timed_out") return@repeat
                delay(20)
            }
            val timedOut = repository.task(task.id)!!
            assertEquals("timed_out", timedOut.status)
            assertEquals(partial, timedOut.output)
        } finally {
            scheduler.close()
            database.close()
        }
    }

}
