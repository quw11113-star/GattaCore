package io.gatta.core.ui.app

import io.gatta.core.AppStrings
import android.content.ComponentName
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.gatta.core.R
import io.gatta.core.agent.accessibility.AgentAccessibilityService
import io.gatta.core.agent.device.DeviceLocationProvider
import io.gatta.core.agent.device.RootAccess
import io.gatta.core.agent.privilege.PrivilegeProfileStore
import io.gatta.core.agent.privilege.ShizukuBridge
import io.gatta.core.ui.model.PermissionHealthItemUi
import io.gatta.core.ui.model.PermissionHealthUiState
import io.gatta.core.ui.model.PermissionStatusUi
import io.gatta.core.ui.model.PrivilegeCardUiState
import io.gatta.core.ui.screens.permissions.PrivilegeCardMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 权限健康检查；Root 授权状态变化时自动刷新。 */
internal class PermissionHealthStore(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext

    var permissionHealthState by mutableStateOf(PermissionHealthUiState(emptyList()))
        private set

    init {
        scope.launch {
            RootAccess.state.collectLatest { refreshPermissionHealth() }
        }
        // 探针缓存与 checking 都是 StateFlow；这里收集它们，把卡片状态推进 UI state。
        // 不这么接的话，点「重新探测」后界面不会变 —— 探针在后台跑完了但没人通知 Compose。
        scope.launch {
            PrivilegeProfileStore.state.collectLatest {
                permissionHealthState = permissionHealthState.copy(privilege = privilegeCardState())
            }
        }
        scope.launch {
            PrivilegeProfileStore.checking.collectLatest {
                permissionHealthState = permissionHealthState.copy(privilege = privilegeCardState())
            }
        }
    }

    private var permissionRefreshJob: Job? = null

    fun refreshPermissionHealth() {
        permissionRefreshJob?.cancel()
        permissionRefreshJob = scope.launch(Dispatchers.IO) {
            val refreshed = buildPermissionHealthState(appContext)
            withContext(Dispatchers.Main) {
                permissionHealthState = refreshed.copy(privilege = privilegeCardState())
            }
        }
    }

    /**
     * 重新跑一次权限探针。
     *
     * 会真的执行 `su -c id -u`，可能弹 Magisk 授权窗，所以只能由用户点击触发，
     * 不能挂在界面 enter 上自动跑。
     */
    fun refreshPrivilege() {
        PrivilegeProfileStore.refresh()
    }

    /** 把探针缓存的实时状态映射成卡片。缓存与 checking 都是 StateFlow，界面会自动重组。 */
    fun privilegeCardState(): PrivilegeCardUiState = PrivilegeCardMapper.map(
        profile = PrivilegeProfileStore.current,
        checking = PrivilegeProfileStore.checking.value,
        stale = !PrivilegeProfileStore.isFresh(),
    )

    /** 拉起 Shizuku 授权；binder 未启动时什么都不会发生。 */
    /** 拉起 Shizuku 授权，授权结果回来后自动重探测并刷新两张卡片。 */
    fun requestShizukuPermission() {
        ShizukuBridge.requestPermissionAndThen {
            refreshPrivilege()
            refreshPermissionHealth()
        }
    }
}

private fun buildPermissionHealthState(context: Context): PermissionHealthUiState {
    val backgroundRunningEnabled = isIgnoringBatteryOptimizations(context)
    val overlayEnabled = Settings.canDrawOverlays(context)
    val appListEnabled = hasAppListAccess(context)
    val accessibilityEnabled = isAgentAccessibilityEnabled(context) || AgentAccessibilityService.isAvailable()
    val rootEnabled = RootAccess.isGranted
    val notificationsEnabled = context.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()
    val locationAccess = DeviceLocationProvider.accessState(context)
    val notificationHistoryEnabled = io.gatta.core.agent.device.AgentNotificationHistoryService.isEnabled(context)
    val usageAccessEnabled = io.gatta.core.agent.tool.AgentPersonalContextTools.hasUsageAccess(context)

    return PermissionHealthUiState(
        items = listOfNotNull(
            PermissionHealthItemUi(
                id = "background",
                title = context.getString(R.string.state_background_running_permission_dde21b),
                // One UI 等 ROM 还有一层「应用耗电管理」，只做电池优化豁免不够。
                // 厂商差异全部来自 OemCompat，这里不写死任何品牌名。
                summary = buildString {
                    if (!backgroundRunningEnabled) {
                        append(AppStrings.get(R.string.phs_000))
                    }
                    io.gatta.core.agent.device.OemCompat.securityPatchNote()?.let {
                        if (isNotEmpty()) append("\n")
                        append(it)
                    }
                },
                status = if (backgroundRunningEnabled) PermissionStatusUi.Available else PermissionStatusUi.Missing,
                primaryActionLabel = if (backgroundRunningEnabled) null else context.getString(R.string.state_ui_to_open_13ec17),
            ),
            PermissionHealthItemUi(
                id = "overlay",
                title = context.getString(R.string.state_floating_window_permissions_076b77),
                summary = "",
                status = if (overlayEnabled) PermissionStatusUi.Available else PermissionStatusUi.Missing,
                primaryActionLabel = if (overlayEnabled) null else context.getString(R.string.state_ui_to_authorize_762ec4),
            ),
            PermissionHealthItemUi(
                id = "app_list",
                title = context.getString(R.string.state_application_list_reading_135f16),
                summary = "",
                status = if (appListEnabled) PermissionStatusUi.Available else PermissionStatusUi.Missing,
                primaryActionLabel = if (appListEnabled) null else context.getString(R.string.state_ui_to_open_13ec17),
            ),
            localNetworkPermissionHealthItem(context),
            PermissionHealthItemUi(
                id = "calendar", title = AppStrings.get(R.string.phs_001), summary = AppStrings.get(R.string.phs_002),
                status = if (io.gatta.core.agent.device.CalendarPermissions.granted(context, true)) PermissionStatusUi.Available else PermissionStatusUi.Missing,
                primaryActionLabel = if (io.gatta.core.agent.device.CalendarPermissions.granted(context, true)) null else AppStrings.get(R.string.phs_003),
            ),
            PermissionHealthItemUi(
                id = "notification_policy", title = AppStrings.get(R.string.phs_004), summary = AppStrings.get(R.string.phs_005),
                status = if (context.getSystemService(android.app.NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true) PermissionStatusUi.Available else PermissionStatusUi.Missing,
                primaryActionLabel = AppStrings.get(R.string.phs_006),
            ),
            PermissionHealthItemUi(
                id = "location",
                title = context.getString(R.string.state_location_permissions_b53f9c),
                summary = when (locationAccess) {
                    DeviceLocationProvider.AccessState.DENIED -> context.getString(R.string.state_ui_used_to_understand_the_location_of_mobile_phones_af52e9)
                    DeviceLocationProvider.AccessState.FOREGROUND_ONLY -> context.getString(R.string.capability_location_foreground)
                    DeviceLocationProvider.AccessState.DISABLED -> context.getString(R.string.state_ui_system_location_service_is_turned_off_3902e7)
                    DeviceLocationProvider.AccessState.AVAILABLE -> context.getString(R.string.state_ui_only_read_when_the_agent_calls_the_tool_8cf77b)
                },
                status = when (locationAccess) {
                    DeviceLocationProvider.AccessState.DENIED -> PermissionStatusUi.Missing
                    DeviceLocationProvider.AccessState.FOREGROUND_ONLY -> PermissionStatusUi.Warning
                    DeviceLocationProvider.AccessState.DISABLED -> PermissionStatusUi.Disabled
                    DeviceLocationProvider.AccessState.AVAILABLE -> PermissionStatusUi.Available
                },
                primaryActionLabel = when (locationAccess) {
                    DeviceLocationProvider.AccessState.DENIED -> context.getString(R.string.state_ui_to_authorize_762ec4)
                    DeviceLocationProvider.AccessState.FOREGROUND_ONLY -> context.getString(R.string.state_ui_go_to_settings_1f2998)
                    DeviceLocationProvider.AccessState.DISABLED -> context.getString(R.string.state_ui_to_open_13ec17)
                    DeviceLocationProvider.AccessState.AVAILABLE -> null
                },
            ),
            PermissionHealthItemUi(
                id = "notification_history",
                title = context.getString(R.string.state_notice_of_use_rights_1ae29a),
                summary = if (notificationHistoryEnabled) {
                    context.getString(R.string.state_ui_natively_bounded_storage_of_last_7_days_of_notif_ca7f01)
                } else {
                    context.getString(R.string.state_ui_start_logging_searchable_notification_history_af_b36af6)
                },
                status = if (notificationHistoryEnabled) PermissionStatusUi.Available else PermissionStatusUi.Missing,
                primaryActionLabel = if (notificationHistoryEnabled) null else context.getString(R.string.state_ui_to_authorize_762ec4),
            ),
            PermissionHealthItemUi(
                id = "usage_access",
                title = context.getString(R.string.state_usage_access_20f1f8),
                summary = context.getString(R.string.state_used_to_read_recently_opened_applications_and_foregr_73e796),
                status = if (usageAccessEnabled) PermissionStatusUi.Available else PermissionStatusUi.Missing,
                primaryActionLabel = if (usageAccessEnabled) null else context.getString(R.string.state_ui_to_authorize_762ec4),
            ),
            PermissionHealthItemUi(
                id = "accessibility",
                title = context.getString(R.string.state_accessibility_permissions_f80103),
                summary = "",
                status = if (accessibilityEnabled) PermissionStatusUi.Available else PermissionStatusUi.Missing,
                primaryActionLabel = if (accessibilityEnabled) null else context.getString(R.string.state_ui_to_open_13ec17),
            ),
            PermissionHealthItemUi(
                id = "notifications",
                title = context.getString(R.string.capability_notifications_title),
                summary = context.getString(R.string.capability_notifications_summary),
                status = if (notificationsEnabled) PermissionStatusUi.Available else PermissionStatusUi.Disabled,
                primaryActionLabel = context.getString(R.string.state_ui_go_to_settings_1f2998),
            ),
            PermissionHealthItemUi(
                id = "root",
                title = context.getString(R.string.capability_enhancements),
                summary = context.getString(R.string.capability_optional_root),
                status = if (rootEnabled) PermissionStatusUi.Available else PermissionStatusUi.Disabled,
                primaryActionLabel = if (rootEnabled) null else context.getString(R.string.state_ui_to_open_13ec17),
            ),
        )
    )
}

private fun isAgentAccessibilityEnabled(context: Context): Boolean {
    val expected = ComponentName(
        context,
        AgentAccessibilityService::class.java,
    ).flattenToString()
    val enabledServices = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    ).orEmpty()
    return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    return powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
}

private fun hasAppListAccess(context: Context): Boolean {
    return try {
        val pm = context.packageManager
        val packages = pm.getInstalledPackages(0)
        packages.size > 10
    } catch (e: Exception) {
        false
    }
}
