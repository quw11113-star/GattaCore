package io.gatta.core.data.db

import android.content.Context
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SubagentTaskDaoTest {
    @Test
    fun claimsAreExclusiveAndTerminalResultsAreOrderedAndRetainedByReadState() = runBlocking {
        val context = RuntimeEnvironment.getApplication() as Context
        val database = Room.inMemoryDatabaseBuilder(context, GattaDatabase::class.java).build()
        try {
            val dao = database.subagentTaskDao()
            dao.insert(task("first", createdAt = 1L))
            dao.insert(task("second", createdAt = 2L))

            assertEquals(1, dao.claimQueued("first", now = 10L))
            assertEquals(0, dao.claimQueued("first", now = 11L))
            assertEquals(1, dao.claimQueued("second", now = 12L))
            assertTrue(dao.finishRunning("second", SubagentTaskEntity.STATUS_COMPLETED, "second result", now = 20L))
            assertTrue(dao.finishRunning("first", SubagentTaskEntity.STATUS_FAILED, "partial", "failure", now = 21L))

            val unread = dao.unreadResultsInCompletionOrder()
            assertEquals(listOf("second", "first"), unread.map { it.id })
            assertEquals(listOf(1L, 2L), unread.map { it.completionOrder })
            assertEquals(1, dao.markResultRead("second", now = 22L))
            assertEquals(0, dao.markResultRead("second", now = 23L))

            // A read terminal result expires after 30 minutes; unread results are retained up to one day.
            assertEquals(1, dao.deleteExpiredTerminalTasks(readCutoff = 22L, unreadCutoff = 20L))
            assertEquals(listOf("first"), dao.all().map { it.id })
            assertFalse(dao.all().single().resultRead)
            assertEquals(1, dao.deleteExpiredTerminalTasks(readCutoff = 21L, unreadCutoff = 21L))
            assertTrue(dao.all().isEmpty())
        } finally {
            database.close()
        }
    }

    @Test
    fun conversationScopedResultReadCannotReadOrMarkAnotherConversationTask() = runBlocking {
        val context = RuntimeEnvironment.getApplication() as Context
        val database = Room.inMemoryDatabaseBuilder(context, GattaDatabase::class.java).build()
        try {
            val dao = database.subagentTaskDao()
            dao.insert(task("owned", createdAt = 1L).copy(parentConversationKey = "conversation-A"))
            dao.insert(task("foreign", createdAt = 2L).copy(parentConversationKey = "conversation-B"))
            dao.claimQueued("owned", now = 3L)
            dao.claimQueued("foreign", now = 4L)
            dao.finishRunning("owned", SubagentTaskEntity.STATUS_COMPLETED, "A result", now = 5L)
            dao.finishRunning("foreign", SubagentTaskEntity.STATUS_COMPLETED, "B result", now = 6L)

            assertEquals("owned", dao.recentForConversation("conversation-A", 10).single().id)
            assertEquals(null, dao.getForConversation("foreign", "conversation-A"))
            assertEquals(0, dao.markConversationResultRead("foreign", "conversation-A", now = 7L))
            assertFalse(dao.get("foreign")!!.resultRead)
            assertEquals(1, dao.markConversationResultRead("owned", "conversation-A", now = 8L))
            assertTrue(dao.get("owned")!!.resultRead)
        } finally {
            database.close()
        }
    }

    @Test
    fun runningTasksCanBeMarkedInterruptedWithoutResumingThem() = runBlocking {
        val context = RuntimeEnvironment.getApplication() as Context
        val database = Room.inMemoryDatabaseBuilder(context, GattaDatabase::class.java).build()
        try {
            val dao = database.subagentTaskDao()
            dao.insert(task("running", createdAt = 1L))
            assertEquals(1, dao.claimQueued("running", now = 2L))
            assertEquals(1, dao.markAllRunningInterrupted("process restarted", now = 3L))
            val recovered = dao.get("running")!!
            assertEquals(SubagentTaskEntity.STATUS_INTERRUPTED, recovered.status)
            assertEquals("process restarted", recovered.error)
            assertEquals(1L, recovered.completionOrder)
            assertEquals(1, dao.markResultRead("running", now = 4L))
        } finally {
            database.close()
        }
    }

    private fun task(id: String, createdAt: Long) = SubagentTaskEntity(
        id = id,
        parentConversationKey = "conversation",
        parentRunId = "parent-run",
        parentToolCallId = "call-$id",
        subagentType = "explore",
        title = id,
        prompt = "prompt for $id",
        createdAt = createdAt,
        updatedAt = createdAt,
    )
}
