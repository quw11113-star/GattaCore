package io.gatta.core.ui.screens.subagent

import io.gatta.core.R
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Route
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.gatta.core.GattaApp
import io.gatta.core.agent.subagent.SubagentProfile
import io.gatta.core.agent.subagent.SubagentProfileCatalog
import io.gatta.core.config.Prefs
import io.gatta.core.data.model.ReasoningEffort
import io.gatta.core.data.model.SubagentProfileModel
import io.gatta.core.data.model.SubagentSettings
import io.gatta.core.data.model.enabledModel
import io.gatta.core.data.repository.ProviderRepository
import io.gatta.core.data.repository.RuntimeConfigRepository
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaChoiceChip
import io.gatta.core.ui.components.GattaOverlayDropdownPreference
import io.gatta.core.ui.components.GattaPreferenceColors
import io.gatta.core.ui.components.GattaPreferenceDefaults
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaPreferenceIcon
import io.gatta.core.ui.components.GattaSwitchPreference
import io.gatta.core.ui.components.GattaTextButton
import io.gatta.core.ui.components.GattaWindowDialog
import io.gatta.core.ui.components.ListEmptyState
import io.gatta.core.ui.components.MiuixDialogActions
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.components.ModelBrandMark
import io.gatta.core.ui.components.StatusError
import io.gatta.core.ui.model.AgentModelOptionUi
import io.gatta.core.ui.model.AgentModelPickerProjector
import io.gatta.core.ui.model.filterGroups
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.gatta.core.ui.components.preferenceIconTint

private data class CustomSubagentDraft(
    val originalName: String? = null,
    val name: String = "",
    val description: String = "",
    val prompt: String = "",
    /** 创建时就能选的模型。null = 跟随默认。 */
    val modelId: String? = null,
)

@Composable
internal fun SubagentSettingsScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val agentPrefs = remember { Prefs.localAgentPreferences() }
    val defaultEnabled = Prefs.Keys.BOOLEAN_DEFAULTS.getValue(Prefs.Keys.AGENT_SUBAGENT_ENABLED)
    var subagentEnabled by remember(agentPrefs) {
        mutableStateOf(agentPrefs?.getBoolean(Prefs.Keys.AGENT_SUBAGENT_ENABLED, defaultEnabled) ?: defaultEnabled)
    }

    val providers by ProviderRepository.providersFlow().collectAsState(initial = emptyList())
    val primaryProviderId by RuntimeConfigRepository.selectedProviderIdFlow().collectAsState(initial = null)
    val primaryModelId by RuntimeConfigRepository.selectedModelIdFlow().collectAsState(initial = null)
    val subagentSettings by RuntimeConfigRepository.subagentSettingsFlow().collectAsState(initial = SubagentSettings())
    val maxConcurrency by io.gatta.core.data.repository.SubagentTaskSettingsRepository
        .maxConcurrencyFlow()
        .collectAsState(initial = 3)

    var customProfiles by remember { mutableStateOf<List<SubagentProfile>>(emptyList()) }
    fun reloadCustomProfiles() {
        scope.launch {
            customProfiles = withContext(Dispatchers.IO) {
                SubagentProfileCatalog.listCustom()
            }
        }
    }
    LaunchedEffect(Unit) {
        RuntimeConfigRepository.ensureDefaults(GattaApp.serviceInstance)
        reloadCustomProfiles()
    }

    val pickerState = remember(providers, primaryProviderId, primaryModelId) {
        AgentModelPickerProjector.project(providers, primaryProviderId, primaryModelId)
    }
    val resolvedSecondary = remember(providers, subagentSettings.modelId) {
        subagentSettings.modelId?.takeIf { it.isNotBlank() }?.let { id ->
            providers.enabledModel(id)
        }
    }
    val primaryModelName = pickerState.selectedModel?.displayName
    val secondarySummary = when {
        resolvedSecondary != null -> "${resolvedSecondary.provider.name} / ${resolvedSecondary.model.displayName}"
        !primaryModelName.isNullOrBlank() -> stringResource(R.string.sa_follow_main_named, primaryModelName)
        else -> stringResource(R.string.sa_follow_main)
    }

    /** 某个 Profile 当前实际用的模型描述：自己的覆盖 > 全局默认 > 主模型。 */
    fun modelSummaryFor(profileName: String?): String {
        val resolved = subagentSettings.modelIdFor(profileName)
            ?.takeIf { it.isNotBlank() }
            ?.let { providers.enabledModel(it) }
        val base = if (resolved != null) {
            "${resolved.provider.name} / ${resolved.model.displayName}"
        } else {
            secondarySummary
        }
        val own = !subagentSettings.overrideFor(profileName)?.modelId.isNullOrBlank()
        return if (profileName != null && !own) context.getString(R.string.sa_follow_default_base, base) else base
    }

    /** 某个 Profile 是否被单独指定过模型（用于详情页显示stringResource(R.string.sa_overridden)标记）。 */
    fun hasOwnModel(profileName: String?): Boolean =
        !subagentSettings.overrideFor(profileName)?.modelId.isNullOrBlank()

    val effectiveCapabilities = remember(providers, resolvedSecondary, primaryProviderId, primaryModelId) {
        val target = resolvedSecondary ?: providers.enabledModel(primaryModelId)
        target?.let { (provider, model) ->
            RuntimeConfigRepository.reasoningCapabilities(provider, model)
        }
    }
    val effortOptions = remember(effectiveCapabilities) {
        val efforts = effectiveCapabilities?.selectableEfforts.orEmpty()
        listOf<ReasoningEffort?>(null) + efforts
    }
    val effortLabels = remember(effortOptions) {
        effortOptions.map { effort ->
            when (effort) {
                null -> context.getString(R.string.sa_follow_model_default)
                ReasoningEffort.DEFAULT -> "Auto"
                else -> effort.displayName
            }
        }
    }
    val selectedEffortIndex = remember(effortOptions, subagentSettings.reasoningEffort) {
        val current = subagentSettings.resolvedReasoningEffort
        effortOptions.indexOf(current).takeIf { it >= 0 } ?: 0
    }

    var showModelSheet by remember { mutableStateOf(false) }
    /** 当前正在给谁选模型：null = 全局默认；非 null = 该 Profile 的单独覆盖。 */
    var modelPickerProfile by remember { mutableStateOf<String?>(null) }
    /** 模型选择器的目标是不是「正在新建/编辑的草稿」。 */
    var pickerForDraft by remember { mutableStateOf(false) }
    var inspectedProfile by remember { mutableStateOf<SubagentProfile?>(null) }
    var editorDraft by remember { mutableStateOf<CustomSubagentDraft?>(null) }
    var editorError by remember { mutableStateOf<String?>(null) }

    MiuixScaffoldPage(
        title = "Subagent",
        onBack = onBack,
        actions = {
            IconButton(
                onClick = {
                    editorError = null
                    editorDraft = CustomSubagentDraft()
                },
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.sa_new),
                )
            }
        },
        overlay = {
            OverlayBottomSheet(
                show = showModelSheet,
                title = when {
                    pickerForDraft -> stringResource(R.string.sa_model_question)
                    modelPickerProfile != null -> stringResource(R.string.sa_profile_model, modelPickerProfile as String)
                    else -> stringResource(R.string.sa_default_model)
                },
                onDismissRequest = { showModelSheet = false },
                insideMargin = DpSize(0.dp, 0.dp),
            ) {
                val targetProfile = modelPickerProfile
                val forDraft = pickerForDraft
                SubagentModelPickerContent(
                    pickerState = pickerState,
                    selectedSecondaryModelId = when {
                        forDraft -> editorDraft?.modelId
                        else -> subagentSettings.modelIdFor(targetProfile)
                    }?.takeIf { it.isNotBlank() }?.let { id -> providers.enabledModel(id)?.model?.id },
                    primaryModelName = primaryModelName,
                    onSelectModel = { modelId ->
                        showModelSheet = false
                        if (forDraft) {
                            editorDraft = editorDraft?.copy(modelId = modelId)
                        } else {
                            scope.launch {
                                if (targetProfile == null) {
                                    // 全局默认
                                    RuntimeConfigRepository.setSubagentSettings(
                                        subagentSettings.copy(modelId = modelId),
                                    )
                                } else {
                                    // 只覆盖这一个 Profile，保留它已有的思考强度
                                    val existing = subagentSettings.overrideFor(targetProfile)
                                    RuntimeConfigRepository.setSubagentSettings(
                                        subagentSettings.withProfileOverride(
                                            profileName = targetProfile,
                                            override = SubagentProfileModel(
                                                modelId = modelId,
                                                reasoningEffort = existing?.reasoningEffort,
                                            ),
                                        ),
                                    )
                                }
                            }
                        }
                    },
                )
            }

            val currentProfile = inspectedProfile
            OverlayBottomSheet(
                show = currentProfile != null,
                title = currentProfile?.name.orEmpty(),
                onDismissRequest = { inspectedProfile = null },
            ) {
                if (currentProfile != null) {
                    SubagentProfileDetailContent(
                        profile = currentProfile,
                        modelSummary = modelSummaryFor(currentProfile.name),
                        modelOverridden = hasOwnModel(currentProfile.name),
                        onPickModel = {
                            pickerForDraft = false
                            modelPickerProfile = currentProfile.name
                            showModelSheet = true
                        },
                        onEdit = if (!currentProfile.builtin) {
                            {
                                inspectedProfile = null
                                editorError = null
                                editorDraft = CustomSubagentDraft(
                                    originalName = currentProfile.name,
                                    name = currentProfile.name,
                                    description = currentProfile.summary,
                                    prompt = currentProfile.roleInstruction,
                                    modelId = subagentSettings.overrideFor(currentProfile.name)?.modelId,
                                )
                            }
                        } else {
                            null
                        },
                        onDelete = if (!currentProfile.builtin) {
                            {
                                val targetName = currentProfile.name
                                inspectedProfile = null
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        SubagentProfileCatalog.deleteCustomProfile(targetName)
                                    }
                                    // 连带清掉它的模型覆盖，否则同名重建会继承旧模型
                                    if (subagentSettings.overrideFor(targetName) != null) {
                                        RuntimeConfigRepository.setSubagentSettings(
                                            subagentSettings.withProfileOverride(
                                                profileName = targetName,
                                                override = SubagentProfileModel(),
                                            ),
                                        )
                                    }
                                    reloadCustomProfiles()
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
            }

            val activeDraft = editorDraft
            GattaWindowDialog(
                // 模型弹层打开时先收起编辑窗口，否则它会盖住模型列表导致无法选择。
                // 草稿保存在 editorDraft 中，选完模型后窗口会带着内容回来。
                show = activeDraft != null && !showModelSheet,
                title = if (activeDraft?.originalName != null) stringResource(R.string.sa_edit) else stringResource(R.string.sa_new),
                onDismissRequest = { editorDraft = null },
            ) {
                if (activeDraft != null) {
                    Column(modifier = Modifier.fillMaxWidth().heightIn(max = 540.dp)) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            TextField(
                                value = activeDraft.name,
                                onValueChange = { editorDraft = activeDraft.copy(name = it) },
                                label = stringResource(R.string.sa_name_label),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            TextField(
                                value = activeDraft.description,
                                onValueChange = { editorDraft = activeDraft.copy(description = it) },
                                label = stringResource(R.string.sa_description),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            TextField(
                                value = activeDraft.prompt,
                                onValueChange = { editorDraft = activeDraft.copy(prompt = it) },
                                label = stringResource(R.string.sa_system_prompt),
                                minLines = 4,
                                maxLines = 8,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            // 创建时就指定模型：不用先存一遍再进详情页找。
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = stringResource(R.string.conversation_dock_models),
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                val draftModelLabel = activeDraft.modelId
                                    ?.takeIf { it.isNotBlank() }
                                    ?.let { id -> providers.enabledModel(id) }
                                    ?.let { "${it.provider.name} / ${it.model.displayName}" }
                                    ?: stringResource(R.string.sa_follow_default_summary, secondarySummary)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            MiuixTheme.colorScheme.surfaceContainer,
                                            RoundedCornerShape(10.dp),
                                        )
                                        .clickable {
                                            pickerForDraft = true
                                            showModelSheet = true
                                        }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = draftModelLabel,
                                        style = MiuixTheme.textStyles.body2,
                                        color = MiuixTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = stringResource(R.string.sa_choose),
                                        style = MiuixTheme.textStyles.body2,
                                        color = GattaPreferenceColors.Blue,
                                    )
                                }
                            }
                            editorError?.let { err ->
                                Text(
                                    text = err,
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = StatusError,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        MiuixDialogActions(
                            confirmText = stringResource(R.string.action_save),
                            onCancel = { editorDraft = null },
                            onConfirm = {
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val saved = SubagentProfileCatalog.saveCustomProfile(
                                                name = activeDraft.name,
                                                description = activeDraft.description,
                                                prompt = activeDraft.prompt,
                                            )
                                            val oldName = activeDraft.originalName
                                            if (oldName != null && oldName != saved.name) {
                                                SubagentProfileCatalog.deleteCustomProfile(oldName)
                                            }
                                            // 把草稿里选的模型落到 perProfile；
                                            // 改名时把旧键一起迁走，别留孤儿记录。
                                            val carriedEffort = subagentSettings.overrideFor(oldName)?.reasoningEffort
                                            var nextSettings = subagentSettings
                                            if (oldName != null && oldName != saved.name) {
                                                nextSettings = nextSettings.withProfileOverride(
                                                    profileName = oldName,
                                                    override = SubagentProfileModel(),
                                                )
                                            }
                                            nextSettings = nextSettings.withProfileOverride(
                                                profileName = saved.name,
                                                override = SubagentProfileModel(
                                                    modelId = activeDraft.modelId,
                                                    reasoningEffort = carriedEffort,
                                                ),
                                            )
                                            if (nextSettings != subagentSettings) {
                                                RuntimeConfigRepository.setSubagentSettings(nextSettings)
                                            }
                                            saved
                                        }
                                    }
                                    result.fold(
                                        onSuccess = {
                                            editorDraft = null
                                            editorError = null
                                            reloadCustomProfiles()
                                        },
                                        onFailure = { error ->
                                            editorError = error.message ?: context.getString(R.string.page_save_failed_40525a)
                                        },
                                    )
                                }
                            },
                        )
                    }
                }
            }
        },
    ) {
        item(key = "config_title") {
            GattaPreferenceGroupTitle(stringResource(R.string.sa_group_general))
        }
        item(key = "config_group") {
            GattaPreferenceGroup {
                GattaSwitchPreference(
                    title = stringResource(R.string.sa_enabled),
                    checked = subagentEnabled,
                    enabled = agentPrefs != null,
                    startAction = {
                        GattaPreferenceIcon(
                            icon = Icons.Rounded.Hub,
                            tint = preferenceIconTint(),
                        )
                    },
                    onCheckedChange = { checked ->
                        val targetPrefs = agentPrefs ?: return@GattaSwitchPreference
                        if (targetPrefs.edit().putBoolean(Prefs.Keys.AGENT_SUBAGENT_ENABLED, checked).commit()) {
                            subagentEnabled = checked
                            Prefs.reconcileAgentPreferences(GattaApp.serviceInstance)
                            scope.launch {
                                RuntimeConfigRepository.syncToRemotePreferences(GattaApp.serviceInstance)
                            }
                        }
                    },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.page_current_model_a0af8f),
                    summary = secondarySummary,
                    enabled = subagentEnabled,
                    startAction = {
                        GattaPreferenceIcon(
                            icon = Icons.Rounded.Cloud,
                            tint = preferenceIconTint(),
                        )
                    },
                    onClick = {
                        modelPickerProfile = null
                        pickerForDraft = false
                        showModelSheet = true
                    },
                )
                if (effortOptions.size > 1) {
                    GattaPreferenceDivider()
                    GattaOverlayDropdownPreference(
                        title = stringResource(R.string.sa_reasoning),
                        items = effortLabels,
                        selectedIndex = selectedEffortIndex,
                        enabled = subagentEnabled,
                        startAction = {
                            GattaPreferenceIcon(
                                icon = Icons.Rounded.Psychology,
                                tint = preferenceIconTint(),
                            )
                        },
                        onSelectedIndexChange = { index ->
                            val chosen = effortOptions.getOrNull(index)
                            scope.launch {
                                RuntimeConfigRepository.setSubagentSettings(
                                    subagentSettings.copy(reasoningEffort = chosen?.wireValue),
                                )
                            }
                        },
                    )
                }
            }
        }

        item(key = "concurrency") {
            GattaPreferenceGroup {
                GattaOverlayDropdownPreference(
                    title = stringResource(R.string.sa_concurrency),
                    summary = stringResource(R.string.sa_concurrency_hint, maxConcurrency),
                    items = (1..8).map { stringResource(R.string.sa_count, it) },
                    selectedIndex = (maxConcurrency - 1).coerceIn(0, 7),
                    enabled = subagentEnabled,
                    startAction = {
                        GattaPreferenceIcon(
                            icon = Icons.Rounded.Route,
                            tint = preferenceIconTint(),
                        )
                    },
                    onSelectedIndexChange = { index ->
                        scope.launch {
                            io.gatta.core.data.repository.SubagentTaskSettingsRepository
                                .setMaxConcurrency(index + 1)
                        }
                    },
                )
            }
        }

        item(key = "builtin_title") {
            GattaPreferenceGroupTitle("Built-in Subagents")
        }
        item(key = "builtin_group") {
            GattaPreferenceGroup {
                SubagentProfile.BUILTIN_PROFILES.forEachIndexed { index, profile ->
                    if (index > 0) GattaPreferenceDivider()
                    GattaArrowPreference(
                        title = profile.name,
                        summary = profile.summary,
                        startAction = {
                            GattaPreferenceIcon(
                                icon = iconForProfile(profile.name),
                                tint = tintForProfile(profile.name),
                            )
                        },
                        onClick = { inspectedProfile = profile },
                    )
                }
            }
        }

        item(key = "custom_title") {
            GattaPreferenceGroupTitle("Custom Subagents")
        }
        item(key = "custom_group") {
            GattaPreferenceGroup {
                if (customProfiles.isEmpty()) {
                    ListEmptyState(
                        title = stringResource(R.string.sa_empty),
                        summary = stringResource(R.string.sa_intro),
                        icon = Icons.Rounded.Extension,
                        action = {
                            GattaTextButton(
                                text = stringResource(R.string.sa_new),
                                onClick = {
                                    editorError = null
                                    editorDraft = CustomSubagentDraft()
                                },
                            )
                        },
                    )
                } else {
                    customProfiles.forEachIndexed { index, profile ->
                        if (index > 0) GattaPreferenceDivider()
                        GattaArrowPreference(
                            title = profile.name,
                            summary = profile.summary,
                            startAction = {
                                GattaPreferenceIcon(
                                    icon = Icons.Rounded.Extension,
                                    tint = preferenceIconTint(),
                                )
                            },
                            onClick = { inspectedProfile = profile },
                        )
                    }
                }
            }
        }
    }
}

private fun iconForProfile(name: String): ImageVector = when (name) {
    SubagentProfile.TYPE_EXPLORE -> Icons.Rounded.Explore
    SubagentProfile.TYPE_CODER -> Icons.Rounded.Code
    SubagentProfile.TYPE_PLAN -> Icons.Rounded.Route
    else -> Icons.Rounded.Hub
}

private fun tintForProfile(name: String) = when (name) {
    SubagentProfile.TYPE_EXPLORE -> GattaPreferenceColors.Blue
    SubagentProfile.TYPE_CODER -> GattaPreferenceColors.Green
    SubagentProfile.TYPE_PLAN -> GattaPreferenceColors.Orange
    else -> GattaPreferenceColors.Blue
}

@Composable
private fun SubagentModelPickerContent(
    pickerState: io.gatta.core.ui.model.AgentModelPickerUiState,
    selectedSecondaryModelId: String?,
    primaryModelName: String?,
    onSelectModel: (String?) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var providerFilter by remember { mutableStateOf<String?>(null) }
    val filteredGroups = remember(pickerState.providerGroups, query, providerFilter) {
        pickerState.filterGroups(query)
            .filter { providerFilter == null || it.providerId == providerFilter }
    }
    val density = LocalDensity.current
    val sheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.68f

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(sheetHeight)
            .navigationBarsPadding(),
    ) {
        InputField(
            query = query,
            onQueryChange = { query = it },
            onSearch = {},
            expanded = false,
            onExpandedChange = {},
            label = stringResource(R.string.model_picker_search),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (pickerState.providerGroups.size > 1) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "filter:all") {
                    GattaChoiceChip(
                        text = stringResource(R.string.model_picker_filter_all),
                        selected = providerFilter == null,
                        onClick = { providerFilter = null },
                    )
                }
                items(
                    items = pickerState.providerGroups,
                    key = { "filter:${it.providerId}" },
                ) { group ->
                    GattaChoiceChip(
                        text = group.providerName,
                        selected = providerFilter == group.providerId,
                        onClick = {
                            providerFilter = if (providerFilter == group.providerId) null else group.providerId
                        },
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            if (query.isBlank() && providerFilter == null) {
                item(key = "inherit_primary") {
                    SubagentModelRow(
                        title = stringResource(R.string.sa_follow_main),
                        subtitle = primaryModelName?.let { stringResource(R.string.sa_current, it) } ?: stringResource(R.string.sa_default_model_hint),
                        modelId = pickerState.selectedModel?.modelId,
                        sourceType = pickerState.selectedModel?.providerSourceType,
                        selected = selectedSecondaryModelId == null,
                        onClick = { onSelectModel(null) },
                    )
                }
            }
            filteredGroups.forEach { group ->
                if (providerFilter == null) {
                    item(key = "header:${group.providerId}") {
                        Text(
                            text = group.providerName,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
                        )
                    }
                }
                items(
                    items = group.models,
                    key = { model -> "model:${model.providerId}:${model.id}" },
                ) { model ->
                    SubagentModelOptionRow(
                        model = model,
                        selected = model.id == selectedSecondaryModelId,
                        onClick = { onSelectModel(model.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SubagentModelOptionRow(
    model: AgentModelOptionUi,
    selected: Boolean,
    onClick: () -> Unit,
) {
    SubagentModelRow(
        title = model.displayName,
        subtitle = model.modelId.takeIf { !it.equals(model.displayName, ignoreCase = true) },
        modelId = model.modelId,
        sourceType = model.providerSourceType,
        selected = selected,
        onClick = onClick,
    )
}

@Composable
private fun SubagentModelRow(
    title: String,
    subtitle: String?,
    modelId: String?,
    sourceType: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .squircleSurface(
                color = if (selected) {
                    MiuixTheme.colorScheme.primary.copy(alpha = 0.10f)
                } else {
                    MiuixTheme.colorScheme.surface.copy(alpha = 0f)
                },
                cornerRadius = 14.dp,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModelBrandMark(
            modelId = modelId,
            sourceType = sourceType,
            size = 20.dp,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.body1,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubagentProfileDetailContent(
    profile: SubagentProfile,
    modelSummary: String,
    modelOverridden: Boolean,
    onPickModel: () -> Unit,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = profile.summary,
            style = MiuixTheme.textStyles.body1,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Text(
            text = if (profile.builtin) profile.whenToUse else profile.roleInstruction,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Model",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                if (modelOverridden) {
                    Box(
                        modifier = Modifier
                            .squircleSurface(
                                color = GattaPreferenceColors.Blue.copy(alpha = 0.16f),
                                cornerRadius = 6.dp,
                            )
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.sa_specified),
                            style = MiuixTheme.textStyles.footnote2,
                            color = GattaPreferenceColors.Blue,
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .squircleSurface(
                        color = MiuixTheme.colorScheme.surfaceContainer,
                        cornerRadius = 10.dp,
                    )
                    .clickable(onClick = onPickModel)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = modelSummary,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(R.string.sa_change),
                        style = MiuixTheme.textStyles.body2,
                        color = GattaPreferenceColors.Blue,
                    )
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Tools",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                profile.toolHighlights.forEach { toolName ->
                    Box(
                        modifier = Modifier
                            .squircleSurface(
                                color = MiuixTheme.colorScheme.surfaceContainer,
                                cornerRadius = 8.dp,
                            )
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = toolName,
                            style = MiuixTheme.textStyles.footnote2.copy(fontFamily = FontFamily.Monospace),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
        if (onEdit != null || onDelete != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (onDelete != null) {
                    TextButton(
                        text = stringResource(R.string.action_delete),
                        onClick = onDelete,
                        colors = ButtonDefaults.textButtonColors(
                            textColor = StatusError,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
                if (onEdit != null) {
                    TextButton(
                        text = stringResource(R.string.action_edit),
                        onClick = onEdit,
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
