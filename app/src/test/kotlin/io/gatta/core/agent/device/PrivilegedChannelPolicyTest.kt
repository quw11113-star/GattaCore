package io.gatta.core.agent.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通道选择的纯函数护栏。
 *
 * 对应的缺陷：expectedUid 写死 SHELL_UID（2000）时，Shizuku root 模式
 * （uid 0）的每条命令都会在 envelope 那一步 exit 77，上层收到 SHELL_DENIED
 * 「授权被撤销」，而通道本身是通的。
 *
 * 这里把两种身份的断言都钉住，改实现时先红后绿。
 */
class PrivilegedChannelPolicyTest {
    @Test fun rootChannelWantsUidZero() {
        val decision = PrivilegedChannelPolicy.select(
            rootAvailable = true,
            allowRoot = true,
            binderAlive = true,
            permissionGranted = true,
            uid = 0,
        )
        assertTrue(decision is PrivilegedChannelPolicy.Decision.Run)
        decision as PrivilegedChannelPolicy.Decision.Run
        assertEquals(PrivilegedChannel.ROOT, decision.channel)
        assertEquals(0, decision.expectedUid)
    }

    /** Shizuku ADB 模式：借到 2000，期望身份就是 2000。 */
    @Test fun shizukuAdbModeExpectsShellUid() {
        val decision = PrivilegedChannelPolicy.select(
            rootAvailable = false,
            allowRoot = false,
            binderAlive = true,
            permissionGranted = true,
            uid = 2000,
        )
        assertTrue(decision is PrivilegedChannelPolicy.Decision.Run)
        decision as PrivilegedChannelPolicy.Decision.Run
        assertEquals(PrivilegedChannel.SHIZUKU, decision.channel)
        assertEquals(2000, decision.expectedUid)
    }

    /** Shizuku root 模式：借到 0，期望身份必须是 0 而不是 2000。 */
    @Test fun shizukuRootModeExpectsZero() {
        val decision = PrivilegedChannelPolicy.select(
            rootAvailable = false,
            allowRoot = false,
            binderAlive = true,
            permissionGranted = true,
            uid = 0,
        )
        assertTrue(decision is PrivilegedChannelPolicy.Decision.Run)
        decision as PrivilegedChannelPolicy.Decision.Run
        assertEquals(PrivilegedChannel.SHIZUKU, decision.channel)
        assertEquals(0, decision.expectedUid)
    }

    /** allowRoot=false 是降级重试用的锁：即便 root 可用也不能再走 root。 */
    @Test fun allowRootFalseLocksRootChannelOut() {
        val decision = PrivilegedChannelPolicy.select(
            rootAvailable = true,
            allowRoot = false,
            binderAlive = true,
            permissionGranted = true,
            uid = 2000,
        )
        assertTrue(decision is PrivilegedChannelPolicy.Decision.Run)
        decision as PrivilegedChannelPolicy.Decision.Run
        assertEquals(PrivilegedChannel.SHIZUKU, decision.channel)
    }

    /** binder 死或未授权：报缺 root，不伪装成「授权被撤销」。 */
    @Test fun missingBinderFailsWithRootRequired() {
        val noBinder = PrivilegedChannelPolicy.select(
            rootAvailable = false,
            allowRoot = false,
            binderAlive = false,
            permissionGranted = false,
            uid = -1,
        )
        val notGranted = PrivilegedChannelPolicy.select(
            rootAvailable = false,
            allowRoot = false,
            binderAlive = true,
            permissionGranted = false,
            uid = -1,
        )
        assertEquals("ROOT_REQUIRED", (noBinder as PrivilegedChannelPolicy.Decision.Fail).code)
        assertEquals("ROOT_REQUIRED", (notGranted as PrivilegedChannelPolicy.Decision.Fail).code)
    }

    /** 借到的身份既不是 0 也不是 2000：通道在、身份错，报 SHIZUKU_UNAVAILABLE。 */
    @Test fun unexpectedUidFailsWithShizukuUnavailable() {
        val decision = PrivilegedChannelPolicy.select(
            rootAvailable = false,
            allowRoot = false,
            binderAlive = true,
            permissionGranted = true,
            uid = 10123,
        )
        assertEquals("SHIZUKU_UNAVAILABLE", (decision as PrivilegedChannelPolicy.Decision.Fail).code)
    }
}
