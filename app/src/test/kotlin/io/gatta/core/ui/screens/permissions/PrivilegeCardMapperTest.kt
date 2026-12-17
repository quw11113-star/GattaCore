package io.gatta.core.ui.screens.permissions

import io.gatta.core.agent.privilege.BootIntegrity
import io.gatta.core.agent.privilege.PrivilegeProfile
import io.gatta.core.agent.privilege.PrivilegeTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivilegeCardMapperTest {

    private fun profile(
        tier: PrivilegeTier = PrivilegeTier.ROOT_PERSIST,
        suGranted: Boolean = true,
        rootManager: String = "magisk",
        shellSource: String = "shizuku",
        shellUid: Int = 2000,
        probedAtMillis: Long = 1_700_000_000_000L,
    ) = PrivilegeProfile(
        tier = tier,
        suPresent = suGranted,
        suGranted = suGranted,
        suUid = if (suGranted) 0 else -1,
        rootManager = if (suGranted) rootManager else "none",
        shellSource = shellSource,
        shellUid = shellUid,
        shizukuBinderAlive = shellSource.startsWith("shizuku"),
        shizukuPermissionGranted = shellSource.startsWith("shizuku"),
        shizukuVersion = 13,
        verifiedBootState = BootIntegrity.ORANGE,
        activeSlot = "_a",
        inactiveSlotPartitions = 42,
        kernelRelease = "6.6.30-android15",
        kptrRestrict = 2,
        probedAtMillis = probedAtMillis,
    )

    @Test fun neverProbedShowsExplicitPlaceholder() {
        val state = PrivilegeCardMapper.map(PrivilegeProfile.UNKNOWN, checking = false, stale = true)
        assertEquals("未探测", state.tierLabel)
        // 从未探测时不能显示「应用权限」——那会被误读成「探测过了，只有 App 权限」。
        assertEquals("尚无探测记录，点下方刷新", state.summary)
        assertEquals("未探测", state.suDetail)
        assertEquals("从未", state.probedAt)
        assertFalse(state.hasElevated)
    }

    @Test fun fourTiersMarkReachedAndCurrent() {
        val state = PrivilegeCardMapper.map(profile(), checking = false, stale = false)
        assertEquals(4, state.tiers.size)
        // 永久 root 下四档全部 reached，只有最高档 current。
        assertTrue(state.tiers.all { it.reached })
        assertEquals(listOf(false, false, false, true), state.tiers.map { it.current })
        assertEquals(listOf(0, 1, 2, 3), state.tiers.map { it.level })
    }

    @Test fun shellOnlyTierStopsAtShell() {
        val state = PrivilegeCardMapper.map(
            profile(tier = PrivilegeTier.SHELL, suGranted = false),
            checking = false,
            stale = false,
        )
        assertEquals(listOf(true, true, false, false), state.tiers.map { it.reached })
        assertEquals(listOf(false, true, false, false), state.tiers.map { it.current })
        // 只有 shell 时，Shizuku 段必须写明走了哪种模式。
        assertTrue(state.shizuku.usable)
        assertEquals("Shizuku ADB 模式 · uid 2000", state.shellDetail)
    }

    @Test fun rootCoveredShellIsStatedNotBlank() {
        val state = PrivilegeCardMapper.map(
            profile(shellSource = "none", shellUid = -1),
            checking = false,
            stale = false,
        )
        // 有 root 但没接 Shizuku 时不能显示「无独立 shell 通道」了事——要说明被 root 覆盖。
        assertEquals("无独立通道（root 已覆盖）", state.shellDetail)
        assertFalse(state.shizuku.usable)
    }

    @Test fun checkingFlagPropagates() {
        val state = PrivilegeCardMapper.map(profile(), checking = true, stale = false)
        assertTrue(state.checking)
    }
}
