package io.gatta.core.agent.tool

import io.gatta.core.agent.privilege.PrivilegeTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `withRootState` 的护栏。
 *
 * 为什么需要它：`AgentToolCapabilities.tier` 的默认值只在**构造时**按
 * `rootAvailable` 求值，Kotlin data class 的 `copy` 不会重算默认参数。
 * 于是 `tools.copy(rootAvailable = true)` 会造出「rootAvailable=true 但 tier=NONE」
 * 的对象，而 `unavailableCode` 判的是 tier —— 权限卡片就会对一个已经拿到 root
 * 的设备报「需要 Root」，用户点进去也找不到怎么修。
 *
 * [实测 2026-11-23] 这个陷阱在 `DeviceCapabilitiesUi.rememberDeviceCapabilities()`
 * 里真实存在（`tools.copy(rootAvailable = root.isGranted)`），
 * 也是 `AgentToolRequirementsTest` 里那条断言一直红的根因。
 */
class RootStateTransitionTest {
    private val persist = PrivilegeTier.ROOT_PERSIST
    private val rootTemp = PrivilegeTier.ROOT_TEMP
    private val shell = PrivilegeTier.SHELL
    private val none = PrivilegeTier.NONE

    private fun caps(tier: PrivilegeTier) = AgentToolCapabilities(
        rootAvailable = tier.atLeast(rootTemp),
        tier = tier,
    )

    /** copy 会留下矛盾状态 —— 这就是不用它当护栏的理由。 */
    @Test
    fun plainCopyLeavesTierStale() {
        val before = caps(none)
        val copied = before.copy(rootAvailable = true)
        assertTrue("copy 只改 rootAvailable", copied.rootAvailable)
        assertEquals("copy 不会重算 tier", none, copied.tier)
        // 矛盾态的直接后果：一个需要临时 Root 的工具被判成不可用。
        assertEquals("ROOT_REQUIRED", copied.unavailableCode("top_memory_apps"))
    }

    /** withRootState 把两者一起修正。 */
    @Test
    fun grantedRootRaisesTierAndKeepsThemConsistent() {
        val after = caps(none).withRootState(true)
        assertEquals(rootTemp, after.tier)
        assertTrue(after.rootAvailable)
        // top_memory_apps 注册在 REQUIRED → ROOT_TEMP，此时不该再被拒。
        assertEquals(null, after.unavailableCode("top_memory_apps"))
    }

    /** 撤销 root：由 root 推出的 ROOT_TEMP 必须降回 NONE，否则卡片显示可用、一点就失败。 */
    @Test
    fun revokedRootLowersTierBackToNone() {
        val after = caps(rootTemp).withRootState(false)
        assertEquals(none, after.tier)
        assertFalse(after.rootAvailable)
        assertEquals("ROOT_REQUIRED", after.unavailableCode("top_memory_apps"))
    }

    /**
     * Shizuku 借来的 SHELL 档与 root 无关，撤销 root 不该把它一起抹掉。
     * 这是最容易写错的一条：一刀切降级会让没 root 但有 Shizuku 的设备丢掉整批工具。
     */
    @Test
    fun revokedRootKeepsShizukuShellTier() {
        val after = caps(shell).withRootState(false)
        assertEquals("SHELL 不该被 root 撤销波及", shell, after.tier)
        assertFalse(after.rootAvailable)
        // 只需要 shell 的工具仍然可用。
        assertEquals(null, after.unavailableCode("get_logcat"))
    }

    /** 探针给出的 ROOT_PERSIST 比 root 授权更强，两个方向都不该被改。 */
    @Test
    fun persistTierSurvivesBothDirections() {
        assertEquals(persist, caps(persist).withRootState(true).tier)
        assertEquals(persist, caps(persist).withRootState(false).tier)
    }

    /** 授权后 tier 已经不低于 ROOT_TEMP 的，不重复抬高也不降级。 */
    @Test
    fun grantedRootDoesNotDowngradeAnAlreadyHigherTier() {
        assertEquals(persist, caps(persist).withRootState(true).tier)
        assertEquals(rootTemp, caps(rootTemp).withRootState(true).tier)
    }

    /** 无变化时应当幂等。 */
    @Test
    fun repeatedCallsAreIdempotent() {
        val once = caps(none).withRootState(true)
        val twice = once.withRootState(true)
        assertEquals(once.tier, twice.tier)
        assertEquals(once.rootAvailable, twice.rootAvailable)

        val down = caps(rootTemp).withRootState(false)
        val downTwice = down.withRootState(false)
        assertEquals(down.tier, downTwice.tier)
    }

    /** rootAvailable 必须始终与 tier 自洽，不能出现「说没 root 但 tier 是 root 档」。 */
    @Test
    fun rootAvailableAlwaysMatchesTier() {
        listOf(none, shell, rootTemp, persist).forEach { start ->
            listOf(true, false).forEach { granted ->
                val c = caps(start).withRootState(granted)
                assertEquals(
                    "tier=$start granted=$granted 后 rootAvailable 与 tier 不自洽",
                    c.tier.atLeast(rootTemp),
                    c.rootAvailable,
                )
            }
        }
    }
}
