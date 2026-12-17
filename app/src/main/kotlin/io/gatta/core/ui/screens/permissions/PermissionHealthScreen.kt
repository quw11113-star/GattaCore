package io.gatta.core.ui.screens.permissions

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaPreferenceColors
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaPreferenceIcon
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.components.PrivilegeChannelCard
import io.gatta.core.ui.components.PrivilegeGapsCard
import io.gatta.core.ui.components.PrivilegeTierCard
import io.gatta.core.ui.components.color
import io.gatta.core.ui.components.label
import io.gatta.core.ui.model.PermissionHealthAction
import io.gatta.core.ui.model.LOCAL_NETWORK_PERMISSION_ITEM_ID
import io.gatta.core.ui.model.PermissionHealthItemUi
import io.gatta.core.ui.model.PermissionHealthUiState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.gatta.core.ui.components.preferenceIconTint

@Composable
fun PermissionHealthScreen(
    state: PermissionHealthUiState,
    onAction: (PermissionHealthAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    MiuixScaffoldPage(
        title = stringResource(R.string.ui_permission_health_3048bb),
        onBack = { onAction(PermissionHealthAction.NavigateBack) },
        modifier = modifier,
    ) {
        item(key = "privilege_tier") {
            PrivilegeTierCard(
                state = state.privilege,
                onRefresh = { onAction(PermissionHealthAction.RefreshPrivilege) },
            )
        }
        item(key = "title") {
            GattaPreferenceGroupTitle(stringResource(R.string.ui_permissions_and_status_35f368))
        }
        item(key = "card") {
            GattaPreferenceGroup(modifier = Modifier.padding(horizontal = 16.dp)) {
                state.items.forEachIndexed { index, item ->
                    if (index > 0) GattaPreferenceDivider()
                    PermissionItemRow(
                        item = item,
                        onActionClick = { onAction(PermissionHealthAction.OpenItemAction(item.id)) },
                    )
                }
            }
        }
        item(key = "privilege_channels") {
            PrivilegeChannelCard(
                state = state.privilege,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
        if (state.privilege.shizuku.binderAlive && !state.privilege.shizuku.permissionGranted) {
            item(key = "shizuku_request") {
                GattaArrowPreference(
                    title = stringResource(R.string.gatta_permission_request_shizuku),
                    summary = stringResource(R.string.gatta_permission_reprobe_hint),
                    onClick = { onAction(PermissionHealthAction.RequestShizukuPermission) },
                )
            }
        }
        item(key = "privilege_gaps") {
            PrivilegeGapsCard(
                gaps = state.privilege.gaps,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}

@Composable
private fun PermissionItemRow(
    item: PermissionHealthItemUi,
    onActionClick: () -> Unit,
) {
    val icon = when (item.id) {
        "accessibility" -> Icons.Rounded.AccessibilityNew
        "overlay" -> Icons.Rounded.Layers
        "model" -> Icons.Rounded.Memory
        "terminal" -> Icons.Rounded.Terminal
        "notification" -> Icons.Rounded.Notifications
        "root" -> Icons.Rounded.Key
        "shizuku" -> Icons.Rounded.Memory
        "xposed" -> Icons.Rounded.AccountTree
        "background" -> Icons.Rounded.History
        "app_list" -> Icons.Rounded.Dashboard
        LOCAL_NETWORK_PERMISSION_ITEM_ID -> Icons.Rounded.AccountTree
        "location" -> Icons.Rounded.LocationOn
        "notification_history" -> Icons.Rounded.NotificationsActive
        "usage_access" -> Icons.Rounded.QueryStats
        "notifications" -> Icons.Rounded.Notifications
        else -> Icons.Rounded.Shield
    }

    GattaArrowPreference(
        title = item.title,
        summary = item.summary.takeIf { it.isNotBlank() },
        startAction = {
            GattaPreferenceIcon(icon = icon, tint = preferenceIconTint())
        },
        endActions = {
            Text(
                text = item.status.label(),
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = item.status.color(),
            )
        },
        onClick = onActionClick,
    )
}
