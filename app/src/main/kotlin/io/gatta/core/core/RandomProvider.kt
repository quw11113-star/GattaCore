package io.gatta.core.core

import java.io.File
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class RandomSample(val value: Int, val source: String)

class RandomProvider(private val audit: (String) -> Unit = {}) {
    private val secure = SecureRandom()
    private val hardwareDisabledUntil = AtomicLong(0L)

    /** Hardware probing is isolated behind a bounded worker; callers always have a fast CSPRNG fallback. */
    fun nextIntInclusive(min: Int, max: Int): RandomSample {
        require(min <= max)
        val bound = max.toLong() - min.toLong() + 1L
        val now = System.currentTimeMillis()
        if (now >= hardwareDisabledUntil.get()) {
            tryHardwareWithTimeout(bound)?.let {
                return RandomSample((min.toLong() + it).toInt(), "hardware_rng")
            }
        }
        audit("random fallback source=kernel_csprng")
        return RandomSample((min.toLong() + unbiasedSecure(bound)).toInt(), "kernel_csprng")
    }

    private fun tryHardwareWithTimeout(bound: Long): Long? {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "gatta-core-hw-rng").apply { isDaemon = true }
        }
        return try {
            executor.submit(java.util.concurrent.Callable<Long?> { readHardware(bound) })
                .get(HARDWARE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (error: Exception) {
            disableHardware()
            audit("hardware_rng unavailable type=${error.javaClass.simpleName}")
            null
        } finally {
            executor.shutdownNow()
        }
    }

    private fun readHardware(bound: Long): Long? {
        val file = File("/dev/hw_random")
        if (!file.isFile || !file.canRead()) return null
        return try {
            file.inputStream().use { input ->
                val bytes = ByteArray(4)
                val limit = (0x1_0000_0000L / bound) * bound
                repeat(MAX_HARDWARE_ATTEMPTS) {
                    var offset = 0
                    while (offset < bytes.size) {
                        val count = input.read(bytes, offset, bytes.size - offset)
                        if (count <= 0) return null
                        offset += count
                    }
                    val raw = (bytes[0].toInt() and 255) or
                        ((bytes[1].toInt() and 255) shl 8) or
                        ((bytes[2].toInt() and 255) shl 16) or
                        ((bytes[3].toInt() and 255) shl 24)
                    val unsigned = raw.toLong() and 0xffffffffL
                    if (unsigned < limit) return unsigned % bound
                }
                null
            }
        } catch (error: Exception) {
            disableHardware()
            audit("hardware_rng read failed type=${error.javaClass.simpleName}")
            null
        }
    }

    private fun disableHardware() {
        hardwareDisabledUntil.set(System.currentTimeMillis() + HARDWARE_COOLDOWN_MS)
        audit("hardware_rng disabled temporarily")
    }

    private fun unbiasedSecure(bound: Long): Long {
        val limit = (Long.MAX_VALUE / bound) * bound
        while (true) {
            val candidate = secure.nextLong() ushr 1
            if (candidate < limit) return candidate % bound
        }
    }

    private companion object {
        const val MAX_HARDWARE_ATTEMPTS = 32
        const val HARDWARE_TIMEOUT_MS = 100L
        const val HARDWARE_COOLDOWN_MS = 60_000L
    }
}
