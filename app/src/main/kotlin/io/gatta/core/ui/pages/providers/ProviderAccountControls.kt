package io.gatta.core.ui.pages.providers

import io.gatta.core.AppStrings
import io.gatta.core.R
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.gatta.core.data.model.ProviderAuthModes
import io.gatta.core.ui.components.GattaPreference
import io.gatta.core.ui.components.GattaTextButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ProviderAccountControls(
    state: ProviderLoginState,
    authMode: String,
    enabled: Boolean,
    browserError: String?,
    onOpenBrowser: () -> Unit,
    onManageUsage: () -> Unit,
    onLogin: () -> Unit,
    onDisconnect: () -> Unit,
    onCancel: () -> Unit,
) {
    val prompt = state.prompt

    val account = state.account
    val loggedIn = account != null && !account.needsReauthentication
    val needsLogin = !loggedIn || !account.planEnabled
    val brand = if (authMode == ProviderAuthModes.XAI_GROK) "Grok" else "Codex"
    GattaPreference(
        title = account?.email ?: account?.displayName ?: AppStrings.get(R.string.pac_000, brand),
        summary = browserError ?: state.message ?: when (state.phase) {
            ProviderLoginPhase.Loading -> AppStrings.get(R.string.pac_001)
            ProviderLoginPhase.Saving -> AppStrings.get(R.string.pac_002)
            ProviderLoginPhase.Disconnecting -> AppStrings.get(R.string.pac_003)
            ProviderLoginPhase.Authorizing -> if (prompt == null) AppStrings.get(R.string.pac_004) else AppStrings.get(R.string.pac_005)
            ProviderLoginPhase.SyncingModels -> AppStrings.get(R.string.pac_006)
            ProviderLoginPhase.Idle -> when {
                account == null -> if (authMode == ProviderAuthModes.OPENAI_CHATGPT) {
                    AppStrings.get(R.string.pac_007)
                } else {
                    AppStrings.get(R.string.pac_008)
                }
                account.needsReauthentication -> AppStrings.get(R.string.pac_009)
                !account.planEnabled -> AppStrings.get(R.string.pac_010)
                authMode == ProviderAuthModes.OPENAI_CHATGPT -> AppStrings.get(R.string.pac_011)
                else -> AppStrings.get(R.string.pac_012)
            }
        },
    )
    Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
        prompt?.userCode?.let { userCode ->
            SelectionContainer {
                Text(
                    text = userCode,
                    style = MiuixTheme.textStyles.headline1,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.isBusy) {
                if (prompt != null) {
                    GattaTextButton(text = AppStrings.get(R.string.pac_013), onClick = onOpenBrowser, modifier = Modifier.weight(1f))
                }
                if (state.phase in setOf(ProviderLoginPhase.Saving, ProviderLoginPhase.Authorizing, ProviderLoginPhase.SyncingModels)) {
                    GattaTextButton(text = AppStrings.get(R.string.pac_014), onClick = onCancel, modifier = Modifier.weight(1f))
                }
            } else {
                if (needsLogin) {
                    GattaTextButton(
                        text = if (loggedIn) AppStrings.get(R.string.pac_015) else AppStrings.get(R.string.pac_016, brand),
                        enabled = enabled,
                        onClick = onLogin,
                        modifier = Modifier.weight(1f),
                    )
                } else if (authMode == ProviderAuthModes.OPENAI_CHATGPT) {
                    GattaTextButton(text = AppStrings.get(R.string.pac_017), enabled = enabled, onClick = onManageUsage, modifier = Modifier.weight(1f))
                }
                if (loggedIn) {
                    GattaTextButton(text = AppStrings.get(R.string.pac_018), enabled = enabled, onClick = onDisconnect, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

internal fun openProviderAccountLink(context: Context, url: String): String? = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    null
} catch (_: ActivityNotFoundException) {
    AppStrings.get(R.string.pac_019)
} catch (_: SecurityException) {
    AppStrings.get(R.string.pac_020)
}
