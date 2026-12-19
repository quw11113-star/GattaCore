@file:android.annotation.SuppressLint("LocalContextGetResourceValueCall")

package io.gatta.core.ui.pages.providers

import io.gatta.core.AppStrings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.gatta.core.GattaApp
import io.gatta.core.R
import io.gatta.core.config.Prefs
import io.gatta.core.agent.preset.PromptPresetFiles
import io.gatta.core.agent.preset.PromptPresetImporter
import io.gatta.core.data.model.GeminiProviderSetting
import io.gatta.core.data.model.AnthropicProviderSetting
import io.gatta.core.data.model.CustomProviderSetting
import io.gatta.core.data.model.OpenAiEndpointMode
import io.gatta.core.data.model.ProviderAuthModes
import io.gatta.core.data.model.ProviderSetting
import io.gatta.core.data.model.withId
import io.gatta.core.data.repository.ProviderRepository
import io.gatta.core.data.repository.RemoteModelFetcher
import io.gatta.core.data.repository.RuntimeConfigRepository
import io.gatta.core.ui.components.GattaOverlayDialog
import io.gatta.core.ui.components.GattaPreference
import io.gatta.core.ui.components.GattaPreferenceDefaults
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaSegmentedTabRow
import io.gatta.core.ui.components.GattaSwitchPreference
import io.gatta.core.ui.components.GattaTextButton
import io.gatta.core.ui.components.MiuixDialogActions
import io.gatta.core.ui.components.MiuixScaffold
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.components.StatusError
import io.gatta.core.ui.components.StatusSuccess
import io.gatta.core.ui.layout.horizontalCutoutPadding
import io.gatta.core.ui.navigation.NewProviderType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
internal fun ModelProviderDetailScreen(
    providerId: String? = null,
    newType: NewProviderType? = null,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val providers by ProviderRepository.providersFlow().collectAsState(initial = emptyList())
    var createdId by remember { mutableStateOf<String?>(null) }
    val effectiveId = providerId ?: createdId
    val provider = remember(providers, effectiveId) {
        effectiveId?.let { id -> providers.firstOrNull { it.id == id } }
    }
    val draft = remember(newType) {
        when (newType) {
            NewProviderType.OpenAiCompatible -> CustomProviderSetting(
                id = "",
                name = "",
                baseUrl = "",
                endpointMode = OpenAiEndpointMode.CHAT_COMPLETIONS,
            )
            NewProviderType.Anthropic -> AnthropicProviderSetting(
                id = "",
                name = "",
                baseUrl = "https://api.anthropic.com",
            )
            NewProviderType.Gemini -> GeminiProviderSetting(
                id = "",
                name = "",
            )
            null -> null
        }
    }

    LaunchedEffect(Unit) {
        RuntimeConfigRepository.ensureDefaults(GattaApp.serviceInstance)
    }

    if (provider == null && draft == null) {
        MiuixScaffoldPage(
            title = stringResource(R.string.route_provider_details),
            onBack = onBack,
        ) {
            item(key = "missing_provider") {
                Column(
                    modifier = Modifier.fillParentMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(stringResource(R.string.ui_provider_does_not_exist_83cee6))
                    Spacer(modifier = Modifier.height(12.dp))
                    GattaTextButton(text = stringResource(R.string.ui_return_11d024), onClick = onBack)
                }
            }
        }
        return
    }

    val initial = provider ?: draft!!
    val isNew = provider == null
    var currentTab by rememberSaveable(initial.id) { mutableIntStateOf(0) }
    var configDraft by rememberSaveable(
        initial.id,
        stateSaver = ProviderConfigDraftSaver,
    ) {
        mutableStateOf(ProviderConfigDraft.from(initial))
    }
    val title = if (isNew) context.getString(R.string.page_create_new_provider_36cab9) else initial.name

    MiuixScaffold(title = title, onBack = onBack) { paddingValues, scrollBehavior, sidePadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .horizontalCutoutPadding()
                .padding(top = paddingValues.calculateTopPadding()),
        ) {
            if (!isNew) {
                GattaSegmentedTabRow(
                    tabs = listOf(stringResource(R.string.provider_nav_connection), stringResource(R.string.provider_nav_models_tab)),
                    selectedIndex = currentTab,
                    onSelect = { currentTab = it },
                    modifier = Modifier.padding(
                        horizontal = sidePadding + GattaPreferenceDefaults.SidePadding,
                        vertical = 8.dp,
                    ),
                )
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (currentTab) {
                    0 -> ProviderConfigTab(
                        provider = initial,
                        draft = configDraft,
                        onDraftChange = { configDraft = it },
                        scope = scope,
                        isNew = isNew,
                        scrollBehavior = scrollBehavior,
                        contentSidePadding = sidePadding,
                        onCreated = { id -> createdId = id },
                        onDeleted = onBack,
                    )
                    1 -> if (!isNew) {
                        ProviderModelsTab(
                            provider = initial,
                            scope = scope,
                            scrollBehavior = scrollBehavior,
                            contentSidePadding = sidePadding,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderConfigTab(
    provider: ProviderSetting,
    draft: ProviderConfigDraft,
    onDraftChange: (ProviderConfigDraft) -> Unit,
    scope: CoroutineScope,
    isNew: Boolean,
    scrollBehavior: ScrollBehavior,
    contentSidePadding: Dp,
    onCreated: (String) -> Unit,
    onDeleted: () -> Unit,
) {
    val context = LocalContext.current
    var advancedExpanded by rememberSaveable(provider.id) { mutableStateOf(false) }
    var headersExpanded by rememberSaveable(provider.id) { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var testStatus by remember { mutableStateOf<String?>(null) }
    var presetStatus by remember { mutableStateOf<String?>(null) }
    var presetAppendMode by remember { mutableStateOf(true) }
    val presetImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching { PromptPresetFiles.readText(context, uri) }
                    .onSuccess { raw ->
                        val prompt = PromptPresetImporter.toPromptText(raw)
                        if (prompt.isBlank()) {
                            presetStatus = AppStrings.get(R.string.mpds_000)
                        } else {
                            val append = presetAppendMode
                            val existing = draft.systemPrompt.trim()
                            onDraftChange(
                                draft.copy(
                                    systemPrompt = if (append && existing.isNotEmpty()) "$existing\n\n$prompt" else prompt,
                                ),
                            )
                            presetStatus = if (append) {
                                AppStrings.get(R.string.mpds_001, prompt.length)
                            } else {
                                AppStrings.get(R.string.mpds_002, prompt.length)
                            }
                        }
                    }
                    .onFailure { presetStatus = AppStrings.get(R.string.mpds_003, it.message ?: "") }
            }
        }
    }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showResetDialog by remember { mutableStateOf(false) }
    var isWorking by remember { mutableStateOf(false) }
    var creationCommitted by remember { mutableStateOf(false) }
    // 只恢复中断提示；回调监听、验证码和授权 URL 随登录会话销毁。
    var loginInProgress by rememberSaveable(provider.id) { mutableStateOf(false) }
    var pendingInterruption by remember(provider.id) { mutableStateOf(loginInProgress) }
    val loginStore = remember(provider.id, scope) { ProviderLoginStore(provider.id, scope) }
    val loginState by loginStore.state.collectAsState()
    var browserError by remember(loginState.prompt) { mutableStateOf<String?>(null) }
    val openBrowser: () -> Unit = {
        loginState.prompt?.let { browserError = openProviderAccountLink(context, it.authorizationUrl) }
    }
    DisposableEffect(loginStore) {
        onDispose { loginStore.close() }
    }
    LaunchedEffect(loginStore, draft.authMode, provider.authMode) {
        loginStore.load(draft.authMode, interrupted = pendingInterruption)
        pendingInterruption = false
    }
    LaunchedEffect(loginState.phase) {
        loginInProgress = loginState.phase == ProviderLoginPhase.Saving || loginState.phase == ProviderLoginPhase.Authorizing
    }
    LaunchedEffect(loginState.prompt) {
        val prompt = loginState.prompt
        if (prompt != null && prompt.userCode == null) openBrowser()
    }

    Column(Modifier.fillMaxSize().imePadding().navigationBarsPadding()) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .scrollEndHaptic()
                .overScrollVertical(),
            contentPadding = PaddingValues(
                start = contentSidePadding,
                end = contentSidePadding,
            ),
            overscrollEffect = null,
        ) {
            item(key = "connection") {
                ProviderSection(title = stringResource(R.string.provider_nav_connection)) {
                    ProviderConnectionFields(
                        provider = provider,
                        draft = draft,
                        onDraftChange = onDraftChange,
                        loginState = loginState,
                        enabled = !isWorking && !loginState.isBusy,
                        browserError = browserError,
                        onOpenBrowser = openBrowser,
                        onManageUsage = { browserError = openProviderAccountLink(context, "https://chatgpt.com/codex/settings/usage") },
                        onLogin = {
                            val validationError = validateProviderDraft(context, draft)
                            if (validationError != null) {
                                status = context.getString(R.string.provider_error, validationError)
                            } else {
                                loginStore.login(draft.toProvider(provider))
                            }
                        },
                        onDisconnect = loginStore::disconnect,
                        onCancel = loginStore::cancel,
                    )
                    GattaPreferenceDivider(hasLeading = false)
                    GattaPreference(
                        title = stringResource(R.string.provider_nav_test),
                        summary = testStatus,
                        enabled = !isWorking && !loginState.isBusy,
                        onClick = {
                            val validationError = validateProviderDraft(context, draft)
                            if (validationError != null) {
                                testStatus = context.getString(R.string.provider_error, validationError)
                                return@GattaPreference
                            }
                            scope.launch {
                                isWorking = true
                                testStatus = context.getString(R.string.page_testing_f43705)
                                try {
                                    testStatus = testConnection(
                                        context,
                                        draft.toProvider(provider)
                                    )
                                } finally {
                                    isWorking = false
                                }
                            }
                        },
                    )
                }
            }

            item(key = "availability") {
                ProviderSection(title = null) {
                    GattaSwitchPreference(
                        title = stringResource(R.string.ui_enable_this_provider_683a76),
                        checked = draft.isEnabled,
                        onCheckedChange = { onDraftChange(draft.copy(isEnabled = it)) }
                    )
                }
            }

            item(key = "advanced") {
                ProviderSection(title = null) {
                    ProviderDisclosure(
                        title = stringResource(R.string.provider_nav_advanced),
                        summary = stringResource(R.string.provider_nav_advanced_hint),
                        expanded = advancedExpanded,
                        onClick = { advancedExpanded = !advancedExpanded },
                    )
                }
            }
            if (advancedExpanded) {
                if (!ProviderAuthModes.isOAuth(draft.authMode) ||
                    provider is GeminiProviderSetting ||
                    (draft.endpointMode == OpenAiEndpointMode.RESPONSES && provider !is AnthropicProviderSetting)
                ) {
                    item(key = "connection_extras") {
                        ProviderSection(title = stringResource(R.string.provider_nav_protocol)) {
                            ProviderConnectionOptions(
                                provider = provider,
                                draft = draft,
                                onDraftChange = onDraftChange,
                                enabled = !isWorking && !loginState.isBusy,
                            )
                        }
                    }
                }
                providerHeadersEditor(
                    headers = draft.headers,
                    expanded = headersExpanded,
                    onExpandedChange = { headersExpanded = it },
                    onHeadersChange = { onDraftChange(draft.copy(headers = it)) },
                )

                item(key = "provider_behavior") {
                    ProviderSection(title = stringResource(R.string.provider_nav_behavior)) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            TextField(
                                value = draft.systemPrompt,
                                onValueChange = { onDraftChange(draft.copy(systemPrompt = it)) },
                                label = stringResource(R.string.ui_system_prompt_word_193981),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(120.dp),
                                singleLine = false,
                            )
                            GattaTextButton(
                                text = stringResource(R.string.provider_nav_import_append),
                                onClick = {
                                    presetAppendMode = true
                                    presetImporter.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                                },
                                enabled = !isWorking && !loginState.isBusy,
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            )
                            GattaTextButton(
                                text = stringResource(R.string.provider_nav_import_replace),
                                onClick = {
                                    presetAppendMode = false
                                    presetImporter.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                                },
                                enabled = !isWorking && !loginState.isBusy,
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            )
                            presetStatus?.let { message ->
                                Text(
                                    text = message,
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            Text(
                                text = stringResource(R.string.ui_leave_blank_to_use_the_default_mobile_agent_prompt_w_21e7c8),
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }

            }

            if (!isNew && advancedExpanded) {
                item(key = "danger_zone") {
                    ProviderSection(title = null) {
                        GattaPreference(
                            title = stringResource(if (provider.isBuiltIn) R.string.page_reset_built_in_configuration_35b6ec else R.string.page_remove_provider_9f848f),
                            enabled = !isWorking && !loginState.isBusy,
                            onClick = { if (provider.isBuiltIn) showResetDialog = true else showDeleteDialog = true },
                        )
                    }
                }
            }
            item(key = "bottom_spacer") { Spacer(Modifier.height(8.dp)) }
        }
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = contentSidePadding + GattaPreferenceDefaults.SidePadding).padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            GattaTextButton(
                text = when {
                    isWorking -> context.getString(R.string.page_saving_d70d42)
                    creationCommitted -> context.getString(R.string.page_created_62cfc5)
                    isNew -> context.getString(R.string.page_create_fcbd09)
                    else -> context.getString(R.string.provider_nav_save)
                },
                enabled = !isWorking && !loginState.isBusy && !creationCommitted,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.textButtonColorsPrimary(),
                onClick = {
                    val validationError = validateProviderDraft(context, draft)
                    if (validationError != null) {
                        status = context.getString(R.string.provider_error, validationError)
                        return@GattaTextButton
                    }
                    scope.launch {
                        isWorking = true
                        val built = draft.toProvider(provider)
                        try {
                            if (isNew) {
                                val added = ProviderRepository.addProvider(
                                    built.withId(ProviderRepository.newId())
                                )
                                if (added.isEnabled) {
                                    RuntimeConfigRepository.setSelectedProviderId(added.id)
                                }
                                RuntimeConfigRepository.syncToRemotePreferences(
                                    GattaApp.serviceInstance
                                )
                                status = context.getString(R.string.capability_provider_created)
                                creationCommitted = true
                                onCreated(added.id)
                            } else {
                                ProviderRepository.updateProvider(built)
                                if (built.isEnabled) {
                                    RuntimeConfigRepository.setSelectedProviderId(built.id)
                                }
                                RuntimeConfigRepository.syncToRemotePreferences(
                                    GattaApp.serviceInstance
                                )
                                status = when {
                                    !built.isEnabled -> context.getString(R.string.page_saved_provider_not_enabled_7afa54)
                                    else -> context.getString(R.string.capability_provider_saved)
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (throwable: Throwable) {
                            status = context.getString(
                                R.string.provider_error,
                                throwable.message ?: context.getString(R.string.provider_save_failed),
                            )
                        } finally {
                            isWorking = false
                        }
                    }
                },
            )
            status?.let { message ->
                Text(
                    text = message,
                    style = MiuixTheme.textStyles.footnote2,
                    color = if (message.startsWith(context.getString(R.string.page_fail_3e3c80))) StatusError else StatusSuccess,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }

    if (showDeleteDialog) {
        GattaOverlayDialog(
            show = true,
            title = stringResource(R.string.ui_remove_provider_9f848f),
            summary = stringResource(R.string.provider_delete_summary, provider.name),
            onDismissRequest = { if (!isWorking) showDeleteDialog = false },
        ) {
            MiuixDialogActions(
                confirmText = if (isWorking) context.getString(R.string.page_deleting_6f941d) else context.getString(R.string.page_delete_3755f5),
                cancelEnabled = !isWorking,
                confirmEnabled = !isWorking,
                destructive = true,
                onCancel = { showDeleteDialog = false },
                onConfirm = {
                    scope.launch {
                        isWorking = true
                        try {
                            ProviderRepository.deleteProvider(provider.id)
                            RuntimeConfigRepository.syncToRemotePreferences(GattaApp.serviceInstance)
                            showDeleteDialog = false
                            onDeleted()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (throwable: Throwable) {
                            status = context.getString(
                                R.string.provider_error,
                                throwable.message ?: context.getString(R.string.provider_delete_failed),
                            )
                            showDeleteDialog = false
                        } finally {
                            isWorking = false
                        }
                    }
                },
            )
        }
    }

    if (showResetDialog) {
        GattaOverlayDialog(
            show = true,
            title = stringResource(R.string.ui_reset_built_in_configuration_35b6ec),
            summary = stringResource(R.string.provider_reset_summary, provider.name),
            onDismissRequest = { if (!isWorking) showResetDialog = false },
        ) {
            MiuixDialogActions(
                confirmText = if (isWorking) context.getString(R.string.page_resetting_616090) else context.getString(R.string.page_reset_3d8134),
                cancelEnabled = !isWorking,
                confirmEnabled = !isWorking,
                // 重置会覆盖用户改过的连接与模型配置，与删除同属破坏性确认。
                destructive = true,
                onCancel = { showResetDialog = false },
                onConfirm = {
                    scope.launch {
                        isWorking = true
                        try {
                            ProviderRepository.resetBuiltIn(provider.id)
                            RuntimeConfigRepository.syncToRemotePreferences(GattaApp.serviceInstance)
                            status = context.getString(R.string.page_reset_a0cc65)
                            showResetDialog = false
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (throwable: Throwable) {
                            status = context.getString(
                                R.string.provider_error,
                                throwable.message ?: context.getString(R.string.provider_reset_failed),
                            )
                            showResetDialog = false
                        } finally {
                            isWorking = false
                        }
                    }
                },
            )
        }
    }
}

private suspend fun testConnection(
    context: android.content.Context,
    provider: ProviderSetting,
): String =
    RemoteModelFetcher.fetch(provider)
        .map { context.resources.getQuantityString(R.plurals.provider_models_fetched, it.size, it.size) }
        .getOrElse { throwable ->
            context.getString(
                R.string.provider_error,
                throwable.message ?: throwable.javaClass.simpleName,
            )
        }
