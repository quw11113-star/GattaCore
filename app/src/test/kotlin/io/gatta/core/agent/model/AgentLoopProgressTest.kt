package io.gatta.core.agent.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopProgressTest {
    @Test
    fun warnsOnceAfterThreeIdenticalBatches() {
        val progress = AgentLoopProgress(null)
        assertFalse(progress.recordBatch(1, "same").repeated)
        assertFalse(progress.recordBatch(1, "same").repeated)
        assertTrue(progress.recordBatch(1, "same").repeated)
        assertFalse(progress.recordBatch(1, "same").repeated)
    }

    @Test
    fun differentParametersOrResultsAreNotIdentical() {
        fun fingerprint(args: String, result: String) =
            AgentLoopProgress.fingerprint(listOf(Triple("read_file", args, result)))
        val first = fingerprint("offset=0", "first page")
        assertEquals(first, fingerprint("offset=0", "first page"))
        assertNotEquals(first, fingerprint("offset=10", "first page"))
        assertNotEquals(first, fingerprint("offset=0", "updated content"))
    }

    @Test
    fun unknownFingerprintAndUserSteeringBreakRepeatStreakWithoutResettingBudget() {
        val progress = AgentLoopProgress(5)
        progress.recordBatch(1, "same")
        progress.recordBatch(2, null)
        assertFalse(progress.recordBatch(1, "same").repeated)
        progress.recordBatch(1, "same")
        progress.resetSignal()
        val last = progress.recordBatch(3, "same")
        assertFalse(last.repeated)
        assertTrue(last.limitReached)
        assertEquals(5, last.completedBatches)
        assertEquals(8L, last.recordedResults)
    }

    @Test
    fun batchLimitIsOptionalAndStartsAtConfiguredBoundary() {
        val limited = AgentLoopProgress(2)
        assertFalse(limited.recordBatch(4, null).limitReached)
        assertTrue(limited.recordBatch(1, null).limitReached)
        val unlimited = AgentLoopProgress(null)
        repeat(200) { assertFalse(unlimited.recordBatch(1, null).limitReached) }
    }

    @Test
    fun failureLimitCountsFullBatchesNotIndividualCalls() {
        val progress = AgentLoopProgress(null)
        assertFalse(progress.recordBatch(5, null, entirelyFailed = true).failureLimitReached)
        assertFalse(progress.recordBatch(2, null, entirelyFailed = true).failureLimitReached)
        val last = progress.recordBatch(3, null, entirelyFailed = true)
        assertTrue(last.failureLimitReached)
        assertEquals(3, last.consecutiveFailedBatches)
        assertEquals(10L, last.recordedResults)
    }

    @Test
    fun nonqualifyingBatchAndUserSteeringResetFailureStreak() {
        val progress = AgentLoopProgress(null)
        repeat(2) { progress.recordBatch(1, null, entirelyFailed = true) }
        assertEquals(0, progress.recordBatch(2, null).consecutiveFailedBatches)
        repeat(2) { progress.recordBatch(1, null, entirelyFailed = true) }
        progress.resetSignal()
        val next = progress.recordBatch(1, null, entirelyFailed = true)
        assertEquals(1, next.consecutiveFailedBatches)
        assertFalse(next.failureLimitReached)
        assertEquals(6, next.completedBatches)
    }

    @Test
    fun oversizedResultsDoNotProduceAProgressFingerprint() {
        assertNull(AgentLoopProgress.fingerprint(listOf(Triple("get_logcat", "{}", "x".repeat(65_537)))))
    }
}
