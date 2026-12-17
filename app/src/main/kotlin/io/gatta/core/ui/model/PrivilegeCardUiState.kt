package io.gatta.core.ui.model

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.runtime.Immutable

/**
 * 权限档位卡片的展示状态。
 *
 * 为什么单独建一个 UI 模型而不是直接把 PrivilegeProfile 丢给界面：
 * 1. PrivilegeProfile 是探测结果，字段按AppStrings.get(R.string.pcu_000)分组；界面要按AppStrings.get(R.string.pcu_001)排。
 * 2. 界面不该拿到 `bootPartitionOpenable` 这种内部判据——它只该看到结论。
 * 3. 格式化成字符串（时间、UID、gaps）属于展示逻辑，不该污染探测层。
 */
@Immutable
data class PrivilegeCardUiState(
    /** 当前档位的中文名，如「永久 Root」。 */
    val tierLabel: String = AppStrings.get(R.string.pcu_002),
    /** 档位一句话摘要，如「永久 Root（magisk） · 已解锁，AVB 宽松」。 */
    val summary: String = AppStrings.get(R.string.pcu_003),
    /** 四档纵向对照，从低到高。 */
    val tiers: List<PrivilegeTierRowUi> = emptyList(),
    val suPresent: Boolean = false,
    val suGranted: Boolean = false,
    val suDetail: String = AppStrings.get(R.string.pcu_004),
    val shellSource: String = "none",
    val shellUid: Int = -1,
    val shellDetail: String = AppStrings.get(R.string.pcu_005),
    val shizuku: ShizukuUiState = ShizukuUiState(),
    val bootDetail: String = AppStrings.get(R.string.pcu_006),
    val kernelDetail: String = AppStrings.get(R.string.pcu_007),
    val slotDetail: String = AppStrings.get(R.string.pcu_008),
    /** 探测时记录到的缺口，用于区分「不支持」与「没测」。 */
    val gaps: List<String> = emptyList(),
    val probedAt: String = AppStrings.get(R.string.pcu_009),
    val stale: Boolean = false,
    val checking: Boolean = false,
) {
    /** 有没有任何一档可用（NONE 档永远可用，这里指比它更高）。 */
    val hasElevated: Boolean get() = suGranted || shizuku.usable
}

@Immutable
data class PrivilegeTierRowUi(
    val level: Int,
    val label: String,
    /** 当前实际达到的档位 level，用于画「已越过」的进度。 */
    val reached: Boolean,
    val current: Boolean,
    val detail: String,
)

@Immutable
data class ShizukuUiState(
    val binderAlive: Boolean = false,
    val permissionGranted: Boolean = false,
    val uid: Int = -1,
    val version: Int = 0,
) {
    /** 与 ShizukuBridge.Status.usable 同口径：binder 活 + 已授权 + uid 是 0 或 2000。 */
    val usable: Boolean get() = binderAlive && permissionGranted && (uid == 0 || uid == 2000)

    /** 「装了但没连上」「连上了没授权」「授权了但身份不对」「可用」，四态。 */
    val stateLabel: String
        get() = when {
            !binderAlive -> AppStrings.get(R.string.pcu_010)
            !permissionGranted -> AppStrings.get(R.string.pcu_011)
            uid == 0 -> AppStrings.get(R.string.pcu_012)
            uid == 2000 -> AppStrings.get(R.string.pcu_013)
            else -> AppStrings.get(R.string.pcu_014, uid)
        }
}
