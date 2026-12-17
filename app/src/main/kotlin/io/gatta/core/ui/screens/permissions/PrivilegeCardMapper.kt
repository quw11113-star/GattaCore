package io.gatta.core.ui.screens.permissions

import io.gatta.core.AppStrings
import io.gatta.core.R
import io.gatta.core.agent.privilege.BootIntegrity
import io.gatta.core.agent.privilege.PrivilegeProfile
import io.gatta.core.agent.privilege.PrivilegeTier
import io.gatta.core.ui.model.PrivilegeCardUiState
import io.gatta.core.ui.model.PrivilegeTierRowUi
import io.gatta.core.ui.model.ShizukuUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * PrivilegeProfile → 界面模型的纯函数映射。
 *
 * 单独放一个文件而不是写在 Composable 里，理由只有一条：
 * 这段逻辑有分支、有格式化、有「未测 vs 不支持」的区分，必须能脱离 Compose 单独推演和测试。
 */
internal object PrivilegeCardMapper {

    fun map(profile: PrivilegeProfile, checking: Boolean, stale: Boolean): PrivilegeCardUiState {
        val tier = profile.tier
        return PrivilegeCardUiState(
            tierLabel = if (profile.probedAtMillis == 0L) AppStrings.get(R.string.pcm_000) else tier.label,
            summary = if (profile.probedAtMillis == 0L) AppStrings.get(R.string.pcm_001) else profile.summary(),
            tiers = PrivilegeTier.entries.map { entry ->
                PrivilegeTierRowUi(
                    level = entry.level,
                    label = entry.label,
                    reached = tier.atLeast(entry),
                    current = entry == tier,
                    detail = tierDetail(entry, profile),
                )
            },
            suPresent = profile.suPresent,
            suGranted = profile.suGranted,
            suDetail = when {
                profile.probedAtMillis == 0L -> AppStrings.get(R.string.pcm_002)
                profile.suGranted -> "${profile.rootManager} · uid ${profile.suUid}"
                profile.suPresent -> AppStrings.get(R.string.pcm_003)
                else -> AppStrings.get(R.string.pcm_004)
            },
            shellSource = profile.shellSource,
            shellUid = profile.shellUid,
            shellDetail = shellDetail(profile),
            shizuku = ShizukuUiState(
                binderAlive = profile.shizukuBinderAlive,
                permissionGranted = profile.shizukuPermissionGranted,
                uid = if (profile.shellSource.startsWith("shizuku")) profile.shellUid else -1,
                version = profile.shizukuVersion,
            ),
            bootDetail = bootDetail(profile),
            kernelDetail = kernelDetail(profile),
            slotDetail = slotDetail(profile),
            gaps = profile.gaps,
            probedAt = formatTime(profile.probedAtMillis),
            stale = stale,
            checking = checking,
        )
    }

    /** 每一档写一句「为什么到 / 没到」，比只画勾有用。 */
    private fun tierDetail(tier: PrivilegeTier, profile: PrivilegeProfile): String = when (tier) {
        PrivilegeTier.NONE -> AppStrings.get(R.string.pcm_005)
        PrivilegeTier.SHELL -> when {
            profile.shellSource == "shizuku" -> "Shizuku，uid ${profile.shellUid}"
            profile.shellSource == "shizuku_root" -> AppStrings.get(R.string.pcm_006)
            profile.shellSource == "adb" -> AppStrings.get(R.string.pcm_007)
            profile.hasFullRoot -> AppStrings.get(R.string.pcm_008)
            else -> AppStrings.get(R.string.pcm_009)
        }
        PrivilegeTier.ROOT_TEMP -> when {
            profile.suGranted && profile.isTemporaryOnly -> AppStrings.get(R.string.pcm_010)
            profile.hasFullRoot -> AppStrings.get(R.string.pcm_011)
            else -> AppStrings.get(R.string.pcm_012)
        }
        PrivilegeTier.ROOT_PERSIST -> when {
            profile.tier == PrivilegeTier.ROOT_PERSIST -> AppStrings.get(R.string.pcm_013, profile.rootManager)
            profile.suGranted -> AppStrings.get(R.string.pcm_014)
            else -> AppStrings.get(R.string.pcm_015)
        }
    }

    private fun shellDetail(profile: PrivilegeProfile): String = when (profile.shellSource) {
        "none" -> if (profile.hasFullRoot) AppStrings.get(R.string.pcm_016) else AppStrings.get(R.string.pcm_017)
        "shizuku" -> AppStrings.get(R.string.pcm_018, profile.shellUid)
        "shizuku_root" -> AppStrings.get(R.string.pcm_019, profile.shellUid)
        "adb" -> AppStrings.get(R.string.pcm_020, profile.shellUid)
        else -> "${profile.shellSource} · uid ${profile.shellUid}"
    }

    private fun bootDetail(profile: PrivilegeProfile): String {
        if (profile.probedAtMillis == 0L) return AppStrings.get(R.string.pcm_021)
        return when (profile.verifiedBootState) {
            BootIntegrity.GREEN -> AppStrings.get(R.string.pcm_022)
            BootIntegrity.YELLOW -> AppStrings.get(R.string.pcm_023)
            BootIntegrity.ORANGE -> AppStrings.get(R.string.pcm_024)
            BootIntegrity.RED -> AppStrings.get(R.string.pcm_025)
            BootIntegrity.UNKNOWN -> AppStrings.get(R.string.pcm_026)
        }
    }

    private fun kernelDetail(profile: PrivilegeProfile): String {
        if (profile.probedAtMillis == 0L || profile.kernelRelease.isBlank()) return AppStrings.get(R.string.pcm_027)
        // kptr_restrict=2 意味着 kallsyms 地址全被抹成 0，直接决定内核路线可行性。
        return "${profile.kernelRelease.take(40)} · kptr=${profile.kptrRestrict}"
    }

    private fun slotDetail(profile: PrivilegeProfile): String {
        if (profile.probedAtMillis == 0L) return AppStrings.get(R.string.pcm_028)
        if (profile.activeSlot.isBlank()) return AppStrings.get(R.string.pcm_029)
        val writable = if (profile.canWriteBootPartition) AppStrings.get(R.string.pcm_030) else AppStrings.get(R.string.pcm_031)
        return AppStrings.get(R.string.pcm_032, profile.activeSlot, profile.inactiveSlotPartitions, writable)
    }

    private fun formatTime(millis: Long): String {
        if (millis <= 0L) return AppStrings.get(R.string.pcm_033)
        return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
    }
}
