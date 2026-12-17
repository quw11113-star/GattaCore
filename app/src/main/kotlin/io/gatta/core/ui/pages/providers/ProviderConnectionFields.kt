@file:android.annotation.SuppressLint("LocalContextGetResourceValueCall")

package io.gatta.core.ui.pages.providers

import io.gatta.core.AppStrings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.data.model.GeminiProviderSetting
import io.gatta.core.data.model.AnthropicProviderSetting
import io.gatta.core.data.model.OpenAiEndpointMode
import io.gatta.core.data.model.ProviderAuthModes
import io.gatta.core.data.model.ProviderSetting
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaSwitchPreference
import io.gatta.core.ui.components.GattaWindowSpinnerPreference
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.TextField

@Composable
internal fun ProviderConnectionFields(
    provider: ProviderSetting,
    draft: ProviderConfigDraft,
    onDraftChange: (ProviderConfigDraft) -> Unit,
    loginState: ProviderLoginState,
    enabled: Boolean,
    browserError: String?,
    onOpenBrowser: () -> Unit,
    onManageUsage: () -> Unit,
    onLogin: () -> Unit,
    onDisconnect: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    var apiKeyVisible by remember { mutableStateOf(false) }
    val oauth = ProviderAuthModes.isOAuth(draft.authMode)
    val accountMode = providerAccountAuthMode(provider)

    Column(modifier = Modifier.padding(16.dp)) {
        TextField(
            value = draft.name,
            onValueChange = { onDraftChange(draft.copy(name = it)) },
            label = stringResource(R.string.ui_name_1be7ae),
            singleLine = true,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (accountMode != null) {
        GattaPreferenceDivider(hasLeading = false)
        GattaWindowSpinnerPreference(
            title = stringResource(R.string.provider_nav_auth),
            items = listOf(
                DropdownItem(text = stringResource(R.string.provider_nav_key)),
                DropdownItem(text = stringResource(R.string.provider_nav_account)),
            ),
            selectedIndex = if (oauth) 1 else 0,
            enabled = enabled,
            onSelectedIndexChange = { index ->
                onDraftChange(draft.withAuthMode(if (index == 0) ProviderAuthModes.API_KEY else accountMode, provider))
            },
        )
    }
    if (oauth) {
        GattaPreferenceDivider(hasLeading = false)
        ProviderAccountControls(
            state = loginState,
            authMode = draft.authMode,
            enabled = enabled,
            browserError = browserError,
            onOpenBrowser = onOpenBrowser,
            onManageUsage = onManageUsage,
            onLogin = onLogin,
            onDisconnect = onDisconnect,
            onCancel = onCancel,
        )
    } else {
        Column(modifier = Modifier.padding(16.dp)) {
            TextField(
                value = draft.baseUrl,
                onValueChange = { onDraftChange(draft.copy(baseUrl = it)) },
                label = stringResource(R.string.provider_nav_address),
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(12.dp))
            TextField(
                value = draft.apiKey,
                onValueChange = { onDraftChange(draft.copy(apiKey = it)) },
                label = stringResource(R.string.provider_nav_key),
                singleLine = true,
                enabled = enabled,
                visualTransformation = if (apiKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { apiKeyVisible = !apiKeyVisible }) {
                        Icon(
                            imageVector = if (apiKeyVisible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                            contentDescription = context.getString(if (apiKeyVisible) R.string.page_hide_bb0e7e else R.string.page_show_71b677),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun ProviderConnectionOptions(
    provider: ProviderSetting,
    draft: ProviderConfigDraft,
    onDraftChange: (ProviderConfigDraft) -> Unit,
    enabled: Boolean,
) {
    val oauth = ProviderAuthModes.isOAuth(draft.authMode)
    val context = LocalContext.current
    if (!oauth) {
        if (provider is AnthropicProviderSetting) {
            Column(modifier = Modifier.padding(16.dp)) {
                TextField(
                    value = draft.anthropicVersion,
                    onValueChange = { onDraftChange(draft.copy(anthropicVersion = it)) },
                    label = stringResource(R.string.provider_nav_api_version),
                    singleLine = true,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (provider !is AnthropicProviderSetting && provider !is GeminiProviderSetting) {
            GattaWindowSpinnerPreference(
                title = stringResource(R.string.ui_endpoint_mode_3c8546),
                items = listOf(DropdownItem(text = "Chat Completions API"), DropdownItem(text = "Responses API")),
                selectedIndex = if (draft.endpointMode == OpenAiEndpointMode.RESPONSES) 1 else 0,
                enabled = enabled,
                summary = context.getString(
                    if (draft.endpointMode == OpenAiEndpointMode.RESPONSES) R.string.page_using_typed_items_with_semantic_streaming_events_f9c906
                    else R.string.page_use_standard_chat_completions_ee4b1a,
                ),
                onSelectedIndexChange = { index ->
                    onDraftChange(draft.copy(endpointMode = if (index == 1) OpenAiEndpointMode.RESPONSES else OpenAiEndpointMode.CHAT_COMPLETIONS))
                },
            )
        }
    }
    if (provider is GeminiProviderSetting || (draft.endpointMode == OpenAiEndpointMode.RESPONSES && provider !is AnthropicProviderSetting)) {
        if (!oauth && provider !is GeminiProviderSetting) GattaPreferenceDivider(hasLeading = false)
        GattaSwitchPreference(
            title = if (provider is GeminiProviderSetting) "Google Search" else stringResource(R.string.ui_server_side_web_search_ddb8e0),
            summary = if (provider is GeminiProviderSetting) null
                else stringResource(R.string.ui_allows_the_model_to_call_web_searches_provided_by_th_2f752f),
            checked = draft.hostedWebSearchEnabled,
            enabled = enabled,
            onCheckedChange = { onDraftChange(draft.copy(hostedWebSearchEnabled = it)) },
        )
    }
    // 小模型模式：参数量小的模型看几十个工具会乱调，这里只留终端。
    GattaPreferenceDivider(hasLeading = true)
    GattaSwitchPreference(
        title = AppStrings.get(R.string.pcf_000),
        summary = AppStrings.get(R.string.pcf_001),
        checked = draft.limitedTools,
        enabled = enabled,
        onCheckedChange = { onDraftChange(draft.copy(limitedTools = it)) },
    )
}
