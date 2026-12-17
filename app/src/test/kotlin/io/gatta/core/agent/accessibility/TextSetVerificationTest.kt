package io.gatta.core.agent.accessibility

import io.gatta.core.agent.accessibility.TextSetVerification.Decision
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class TextSetVerificationTest {
    private val originalSleep = TextSetVerification.sleep
    private val originalAttempts = TextSetVerification.attempts

    @After
    fun restore() {
        TextSetVerification.sleep = originalSleep
        TextSetVerification.attempts = originalAttempts
    }

    private fun verifyAgainst(
        expected: String,
        isPassword: Boolean = false,
        reads: List<String?>,
    ): Decision {
        var index = 0
        TextSetVerification.sleep = { } // 不真的睡，测试要快
        TextSetVerification.attempts = reads.size
        return TextSetVerification.verify(expected, isPassword) {
            reads[minOf(index++, reads.lastIndex)]
        }
    }

    @Test
    fun `matching readback is verified on the first attempt`() {
        assertEquals(Decision.VERIFIED, verifyAgainst("你好", reads = listOf("你好")))
    }

    /**
     * 这次修复的核心用例，直接复刻真机现场：
     * 第一次读回是空（重组还没跑完），下一次才读到内容。
     */
    @Test
    fun `empty readback is retried instead of being reported as failure`() {
        assertEquals(
            Decision.VERIFIED,
            verifyAgainst("回读修复验证", reads = listOf("", null, "", "回读修复验证")),
        )
    }

    @Test
    fun `readback differing from request is a real mismatch and stops immediately`() {
        var reads = 0
        TextSetVerification.sleep = { }
        TextSetVerification.attempts = 4
        val decision = TextSetVerification.verify("你好", isPassword = false) {
            reads++
            "你好啊"
        }
        assertEquals(Decision.MISMATCH, decision)
        assertEquals("真冲突不该反复读", 1, reads)
    }

    @Test
    fun `readback that stays empty is unverifiable rather than unknown`() {
        assertEquals(
            Decision.UNVERIFIABLE,
            verifyAgainst("你好", reads = listOf("", "", null, "")),
        )
    }

    @Test
    fun `clearing text verifies when readback is empty`() {
        assertEquals(Decision.VERIFIED, verifyAgainst("", reads = listOf("")))
        assertEquals(Decision.MISMATCH, verifyAgainst("", reads = listOf("残留")))
    }

    @Test
    fun `password fields are never read back`() {
        assertEquals(
            Decision.PASSWORD,
            verifyAgainst("secret", isPassword = true, reads = listOf("masked")),
        )
    }
}
