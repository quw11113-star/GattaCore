package io.gatta.core.ui.model

import androidx.compose.runtime.Immutable

internal const val LOCAL_NETWORK_PERMISSION_ITEM_ID = "local_network"

@Immutable
data class PermissionHealthUiState(
    val items: List<PermissionHealthItemUi>,
    /** 权限档位卡片；默认未探测状态，探测完成后由 store 填充。 */
    val privilege: PrivilegeCardUiState = PrivilegeCardUiState(),
)

@Immutable
data class PermissionHealthItemUi(
    val id: String,
    val title: String,
    val summary: String,
    val status: PermissionStatusUi,
    val primaryActionLabel: String?,
)

@Immutable
enum class PermissionStatusUi {
    Available,
    Missing,
    Warning,
    Disabled,
}
