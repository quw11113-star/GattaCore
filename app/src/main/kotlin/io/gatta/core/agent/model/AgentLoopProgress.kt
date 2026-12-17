package io.gatta.core.agent.model

import java.security.MessageDigest

/** 每个 run 独立，只保留上一个批次的指纹。同名调用不等于重复。 */
internal class AgentLoopProgress(private val maxCompletedBatches: Int?) {
    data class Observation(
        val completedBatches: Int,
        val recordedResults: Long,
        val repeated: Boolean,
        val limitReached: Boolean,
        val consecutiveFailedBatches: Int,
        val failureLimitReached: Boolean,
        val alternating: Boolean = false,
        val escalated: Boolean = false,
    )

    private var batches = 0
    private var results = 0L
    private var previous: String? = null
    private var streak = 0
    private var consecutiveFailedBatches = 0
    private val recentFingerprints = ArrayDeque<String>(OSCILLATION_WINDOW)
    private var oscillationNotified = false

    fun recordBatch(resultCount: Int, fingerprint: String?, entirelyFailed: Boolean = false): Observation {
        batches++
        results += resultCount
        streak = when {
            fingerprint == null -> 0
            fingerprint == previous -> (streak + 1).coerceAtMost(6)
            else -> 1
        }
        previous = fingerprint
        var alternatingNow = false
        if (fingerprint == null) {
            recentFingerprints.clear()
            oscillationNotified = false
        } else {
            if (recentFingerprints.size == OSCILLATION_WINDOW) recentFingerprints.removeFirst()
            recentFingerprints.addLast(fingerprint)
            val isTwoCycle = recentFingerprints.size == OSCILLATION_WINDOW &&
                recentFingerprints[0] == recentFingerprints[2] &&
                recentFingerprints[2] == recentFingerprints[4] &&
                recentFingerprints[1] == recentFingerprints[3] &&
                recentFingerprints[3] == recentFingerprints[5] &&
                recentFingerprints[0] != recentFingerprints[1]
            if (isTwoCycle && !oscillationNotified) {
                alternatingNow = true
                oscillationNotified = true
            } else if (!isTwoCycle) {
                oscillationNotified = false
            }
        }
        consecutiveFailedBatches = if (resultCount > 0 && entirelyFailed) {
            (consecutiveFailedBatches + 1).coerceAtMost(FAILED_BATCH_LIMIT)
        } else 0
        return Observation(
            completedBatches = batches,
            recordedResults = results,
            repeated = streak == 3,
            limitReached = maxCompletedBatches?.let { batches >= it } ?: false,
            consecutiveFailedBatches = consecutiveFailedBatches,
            failureLimitReached = consecutiveFailedBatches >= FAILED_BATCH_LIMIT,
            alternating = alternatingNow,
            escalated = streak == 5 || alternatingNow,
        )
    }

    fun resetSignal() {
        previous = null
        streak = 0
        consecutiveFailedBatches = 0
        recentFingerprints.clear()
        oscillationNotified = false
    }

    companion object {
        private const val FAILED_BATCH_LIMIT = 3
        private const val OSCILLATION_WINDOW = 6

        /** 保守的逐字比较：参数、回执、顺序任一变化，都不算同一个批次。 */
        fun fingerprint(entries: List<Triple<String, String, String>>): String? {
            if (entries.isEmpty()) return null
            var size = 0L
            for ((name, args, result) in entries) {
                size += name.length.toLong() + args.length + result.length
                if (size > 65_536L) return null
            }
            val digest = MessageDigest.getInstance("SHA-256")
            fun add(value: String) {
                val bytes = value.toByteArray(Charsets.UTF_8)
                digest.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
                digest.update(0.toByte())
                digest.update(bytes)
            }
            entries.forEach { (name, args, result) -> add(name); add(args); add(result) }
            return digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        }
    }
}
