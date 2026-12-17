package io.gatta.core.ui.screens.enhance

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ManageSearch
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.ui.app.description
import io.gatta.core.ui.app.rememberDeviceCapabilities
import io.gatta.core.ui.components.GattaCard
import io.gatta.core.ui.components.GattaPreference
import io.gatta.core.ui.components.GattaPreferenceColors
import io.gatta.core.ui.components.GattaPreferenceDefaults
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaPreferenceIcon
import io.gatta.core.ui.components.GattaTextButton
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.model.AgentSystemEnhanceAction
import io.gatta.core.ui.components.preferenceIconTint

@Composable
fun SystemEnhanceScreen(
    onAction: (AgentSystemEnhanceAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val capabilities = rememberDeviceCapabilities()
    val canRequestRoot = capabilities.root.suPresent && !capabilities.root.isGranted
    MiuixScaffoldPage(
        title = stringResource(R.string.capability_enhancements),
        onBack = { onAction(AgentSystemEnhanceAction.NavigateBack) },
        modifier = modifier,
    ) {
        item(key = "access") {
            GattaPreferenceGroup(modifier = Modifier.padding(horizontal = GattaPreferenceDefaults.SidePadding).padding(top = 8.dp, bottom = GattaPreferenceDefaults.GroupSpacing)) {
                GattaPreference(
                    title = "Root",
                    summary = capabilities.root.description(context),
                    startAction = { GattaPreferenceIcon(Icons.Rounded.Key, tint = preferenceIconTint()) },
                    endActions = {
                        GattaTextButton(
                            text = stringResource(
                                if (canRequestRoot) R.string.capability_root_request
                                else R.string.capability_root_refresh,
                            ),
                            enabled = !capabilities.root.isChecking,
                            onClick = {
                                onAction(
                                    if (canRequestRoot) AgentSystemEnhanceAction.RequestRoot
                                    else AgentSystemEnhanceAction.RefreshRoot,
                                )
                            },
                        )
                    },
                )
                GattaPreferenceDivider(hasLeading = true)
                GattaPreference(
                    title = stringResource(R.string.capability_xposed_service),
                    summary = stringResource(
                        if (capabilities.xposedConnected) R.string.capability_xposed_connected
                        else R.string.capability_xposed_disconnected,
                    ),
                    startAction = { GattaPreferenceIcon(Icons.Rounded.AccountTree, tint = preferenceIconTint()) },
                )
            }
        }
        item(key = "framework-help") {
            GattaPreferenceGroup {
                GattaPreference(
                    title = stringResource(R.string.capability_xposed_help),
                    summary = stringResource(R.string.capability_xposed_help_summary),
                    startAction = { GattaPreferenceIcon(Icons.Rounded.Info, tint = preferenceIconTint()) },
                )
            }
        }
        item(key = "root-title") { GattaPreferenceGroupTitle(stringResource(R.string.capability_root_features)) }
        item(key = "root-features") {
            GattaPreferenceGroup {
                GattaPreference(
                    title = stringResource(R.string.capability_root_device),
                    summary = stringResource(R.string.capability_root_device_summary),
                    startAction = { GattaPreferenceIcon(Icons.Rounded.AdminPanelSettings, tint = preferenceIconTint()) },
                )
                GattaPreferenceDivider(hasLeading = true)
                GattaPreference(
                    title = stringResource(R.string.capability_root_data),
                    summary = stringResource(R.string.capability_root_data_summary),
                    startAction = { GattaPreferenceIcon(Icons.Rounded.Lock, tint = preferenceIconTint()) },
                )
                GattaPreferenceDivider(hasLeading = true)
                GattaPreference(
                    title = stringResource(R.string.capability_root_linux),
                    summary = stringResource(R.string.capability_root_linux_summary),
                    startAction = { GattaPreferenceIcon(Icons.Rounded.Terminal, tint = preferenceIconTint()) },
                )
            }
        }
        item(key = "hook-title") { GattaPreferenceGroupTitle(stringResource(R.string.capability_system_features)) }
        item(key = "hook-features") {
            GattaPreferenceGroup {
                GattaPreference(
                    title = stringResource(R.string.capability_hook_assistants),
                    summary = stringResource(R.string.capability_hook_assistants_summary),
                    startAction = { GattaPreferenceIcon(Icons.Rounded.AutoAwesome, tint = preferenceIconTint()) },
                )
                GattaPreferenceDivider(hasLeading = true)
                GattaPreference(
                    title = stringResource(R.string.capability_hook_google),
                    summary = stringResource(R.string.capability_hook_google_summary),
                    startAction = { GattaPreferenceIcon(Icons.AutoMirrored.Rounded.ManageSearch, tint = preferenceIconTint()) },
                )
                GattaPreferenceDivider(hasLeading = true)
                GattaPreference(
                    title = stringResource(R.string.capability_hook_accessibility),
                    summary = stringResource(R.string.capability_hook_accessibility_summary),
                    startAction = { GattaPreferenceIcon(Icons.Rounded.VerifiedUser, tint = preferenceIconTint()) },
                )
            }
        }
    }
}
