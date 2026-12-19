package io.gatta.core.ui.pages.providers

import io.gatta.core.AppStrings
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.GattaApp
import io.gatta.core.R
import io.gatta.core.data.model.Model
import io.gatta.core.data.model.ProviderSetting
import io.gatta.core.data.model.typeLabel
import io.gatta.core.data.repository.ProviderRepository
import io.gatta.core.data.repository.RemoteModelFetcher
import io.gatta.core.data.repository.RuntimeConfigRepository
import io.gatta.core.ui.components.GattaOverlayDialog
import io.gatta.core.ui.components.InstrumentCard
import io.gatta.core.ui.components.InstrumentElevation
import io.gatta.core.ui.components.InstrumentGroupedList
import io.gatta.core.ui.components.InstrumentHairlineDivider
import io.gatta.core.ui.components.InstrumentMotion
import io.gatta.core.ui.components.InstrumentSecondaryButton
import io.gatta.core.ui.components.InstrumentSectionHeader
import io.gatta.core.ui.components.InstrumentSettingRow
import io.gatta.core.ui.components.InstrumentStatusBadge
import io.gatta.core.ui.components.InstrumentSubpageTopBar
import io.gatta.core.ui.components.InstrumentTextFieldBox
import io.gatta.core.ui.components.InstrumentType
import io.gatta.core.ui.components.LocalInstrumentPalette
import io.gatta.core.ui.components.MiuixDialogActions
import io.gatta.core.ui.components.canvasBrush
import io.gatta.core.ui.components.instrumentSurface
import io.gatta.core.ui.components.navigationSearchMatches
import io.gatta.core.ui.components.verticalEdgeFade
import io.gatta.core.ui.model.formatCompactTokenCount
import io.gatta.core.ui.navigation.AppRoute
import io.gatta.core.ui.navigation.NewProviderType
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

/**
 * 极简仪器风「模型服务与 API 配置」总览页：
 * - 顶部展示当前激活推理引擎仪表卡；
 * - 每个服务商支持原地展开模型列表直接点选切换默认模型、实时测速 RTT、点击进入详细连接配置；
 * - 完整保留社区目录导入、OpenAI 兼容 / Anthropic / Gemini 新增与长按删除。
 */
@Composable
internal fun ModelProviderListScreen(
    onNavigate: (AppRoute) -> Unit,
    onBack: () -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    val scope = rememberCoroutineScope()
    val providers by ProviderRepository.providersFlow().collectAsState(initial = emptyList())
    val selectedProviderId by RuntimeConfigRepository.selectedProviderIdFlow().collectAsState(initial = null)
    val selectedModelId by RuntimeConfigRepository.selectedModelIdFlow().collectAsState(initial = null)

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showAddOptions by rememberSaveable { mutableStateOf(false) }
    var providerToDelete by remember { mutableStateOf<ProviderSetting?>(null) }
    val expandedProviderIds = remember { mutableStateMapOf<String, Boolean>() }
    val pingResultByProvider = remember { mutableStateMapOf<String, String>() }
    val pingingProviders = remember { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(Unit) {
        RuntimeConfigRepository.ensureDefaults(GattaApp.serviceInstance)
    }

    val activeProvider = remember(providers, selectedProviderId) {
        providers.firstOrNull { it.id == selectedProviderId }
    }
    val activeModel = remember(activeProvider, selectedModelId) {
        activeProvider?.models?.firstOrNull { it.id == selectedModelId }
    }

    val searching = searchQuery.isNotBlank()
    val filteredProviders = remember(providers, searchQuery) {
        providers.filter { provider ->
            navigationSearchMatches(
                searchQuery,
                provider.name,
                provider.baseUrl,
                provider.typeLabel,
                *provider.models.flatMap { listOf(it.displayName, it.modelId) }.toTypedArray(),
            )
        }
    }

    val (currentList, otherList) = remember(filteredProviders, selectedProviderId, searching) {
        if (searching) emptyList<ProviderSetting>() to filteredProviders
        else filteredProviders.partition { it.id == selectedProviderId }
    }

    fun selectModelDirect(modelId: String) {
        scope.launch {
            RuntimeConfigRepository.setSelectedModelId(modelId)
            RuntimeConfigRepository.syncToRemotePreferences(GattaApp.serviceInstance)
        }
    }

    fun selectProviderDirect(providerId: String) {
        scope.launch {
            RuntimeConfigRepository.setSelectedProviderId(providerId)
            RuntimeConfigRepository.syncToRemotePreferences(GattaApp.serviceInstance)
        }
    }

    fun pingProvider(provider: ProviderSetting) {
        if (pingingProviders[provider.id] == true) return
        pingingProviders[provider.id] = true
        pingResultByProvider[provider.id] = "TESTING..."
        scope.launch {
            val start = SystemClock.elapsedRealtime()
            val res = RemoteModelFetcher.fetch(provider)
            val ms = SystemClock.elapsedRealtime() - start
            pingResultByProvider[provider.id] = res.fold(
                onSuccess = { list -> "${ms}ms · ${list.size} models" },
                onFailure = { err -> "ERR · ${(err.message ?: "failed").take(26)}" },
            )
            pingingProviders[provider.id] = false
        }
    }

    val bgModifier = palette.canvasBrush()?.let { Modifier.background(it) } ?: Modifier.background(palette.canvas)
    val listState = rememberLazyListState()
    val topBarElevated by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val hasMoreBelow by remember(listState) { derivedStateOf { listState.canScrollForward } }
    val topFade by animateFloatAsState(if (topBarElevated) 1f else 0f, tween(160), label = "providersTopEdge")
    val bottomFade by animateFloatAsState(if (hasMoreBelow) 1f else 0f, tween(160), label = "providersBottomEdge")
    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(bgModifier),
    ) {
        InstrumentSubpageTopBar(
            title = "MODEL PROVIDERS",
            subtitle = "${providers.count { it.isEnabled }} ENABLED · ${providers.size} TOTAL",
            elevated = topBarElevated,
            onBack = onBack,
            rightAction = {
                Text(
                    text = if (showAddOptions) AppStrings.get(R.string.mpls_000) else AppStrings.get(R.string.mpls_001),
                    style = InstrumentType.label.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.accentSoft)
                        .clickable { showAddOptions = !showAddOptions }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            },
        )

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalEdgeFade(top = { topFade }, bottom = { bottomFade }, edgeHeight = 28.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "active_summary") {
                InstrumentCard(highlighted = true) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "ACTIVE DEFAULT ENGINE",
                                style = InstrumentType.sectionHeader,
                                color = palette.accent,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = activeModel?.displayName
                                    ?: activeModel?.modelId
                                    ?: stringResource(R.string.settings_model_not_selected),
                                style = InstrumentType.cardTitle,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = activeProvider?.let { "${it.name} · ${it.typeLabel}" }
                                    ?: stringResource(R.string.settings_not_configured),
                                style = InstrumentType.monoCaption,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (activeProvider != null) {
                            Spacer(Modifier.width(8.dp))
                            InstrumentSecondaryButton(
                                text = AppStrings.get(R.string.mpls_002),
                                accentText = true,
                                onClick = { onNavigate(AppRoute.ModelProviderDetail(activeProvider.id)) },
                            )
                        }
                    }
                }
            }

            item(key = "add_panel") {
                AnimatedVisibility(
                    visible = showAddOptions,
                    enter = expandVertically(tween(220, easing = InstrumentMotion.Emphasized)) + fadeIn(tween(180)),
                    exit = shrinkVertically(tween(180, easing = InstrumentMotion.EmphasizedAccelerate)) + fadeOut(tween(120)),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        InstrumentSectionHeader(title = AppStrings.get(R.string.mpls_003))
                        InstrumentGroupedList {
                            InstrumentSettingRow(
                                title = stringResource(R.string.provider_nav_catalog),
                                subtitle = AppStrings.get(R.string.mpls_004),
                                onClick = { onNavigate(AppRoute.CommunityCatalog) },
                            )
                            InstrumentHairlineDivider()
                            InstrumentSettingRow(
                                title = stringResource(R.string.provider_nav_compatible),
                                subtitle = stringResource(R.string.ui_support_chatgpt_deepseek_kimi_glm_qwen_etc_b31d02),
                                onClick = { onNavigate(AppRoute.ModelProviderNew(NewProviderType.OpenAiCompatible)) },
                            )
                            InstrumentHairlineDivider()
                            InstrumentSettingRow(
                                title = "Anthropic / Gatta",
                                subtitle = AppStrings.get(R.string.mpls_005),
                                onClick = { onNavigate(AppRoute.ModelProviderNew(NewProviderType.Anthropic)) },
                            )
                            InstrumentHairlineDivider()
                            InstrumentSettingRow(
                                title = "Google Gemini",
                                subtitle = "Generative Language API",
                                onClick = { onNavigate(AppRoute.ModelProviderNew(NewProviderType.Gemini)) },
                            )
                        }
                    }
                }
            }

            item(key = "search") {
                InstrumentTextFieldBox(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = stringResource(R.string.provider_nav_search),
                    leadingIcon = Icons.Rounded.Search,
                )
            }

            if (currentList.isNotEmpty()) {
                item(key = "sec_current") {
                    InstrumentSectionHeader(title = "01 · ACTIVE CONNECTION")
                }
                items(currentList, key = { "cur-${it.id}" }) { provider ->
                    val expanded = expandedProviderIds[provider.id] ?: true
                    InstrumentProviderCard(
                        provider = provider,
                        isSelectedProvider = true,
                        selectedModelId = selectedModelId,
                        modelsExpanded = expanded,
                        pingStatus = pingResultByProvider[provider.id],
                        pinging = pingingProviders[provider.id] == true,
                        onToggleModels = { expandedProviderIds[provider.id] = !expanded },
                        onOpenDetail = { onNavigate(AppRoute.ModelProviderDetail(provider.id)) },
                        onSelectProvider = { selectProviderDirect(provider.id) },
                        onSelectModel = ::selectModelDirect,
                        onPing = { pingProvider(provider) },
                        onLongDelete = if (provider.isBuiltIn) null else ({ providerToDelete = provider }),
                    )
                }
            }

            if (otherList.isNotEmpty()) {
                item(key = "sec_others") {
                    InstrumentSectionHeader(
                        title = if (searching) "SEARCH RESULTS" else "02 · CONFIGURED PROVIDERS",
                        trailingText = "${otherList.size}",
                    )
                }
                items(otherList, key = { "other-${it.id}" }) { provider ->
                    val expanded = expandedProviderIds[provider.id] ?: false
                    InstrumentProviderCard(
                        provider = provider,
                        isSelectedProvider = provider.id == selectedProviderId,
                        selectedModelId = selectedModelId,
                        modelsExpanded = expanded,
                        pingStatus = pingResultByProvider[provider.id],
                        pinging = pingingProviders[provider.id] == true,
                        onToggleModels = { expandedProviderIds[provider.id] = !expanded },
                        onOpenDetail = { onNavigate(AppRoute.ModelProviderDetail(provider.id)) },
                        onSelectProvider = { selectProviderDirect(provider.id) },
                        onSelectModel = ::selectModelDirect,
                        onPing = { pingProvider(provider) },
                        onLongDelete = if (provider.isBuiltIn) null else ({ providerToDelete = provider }),
                    )
                }
            }

            if (filteredProviders.isEmpty()) {
                item(key = "empty") {
                    InstrumentCard {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 22.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(if (searching) R.string.provider_no_matches else R.string.provider_empty),
                                style = InstrumentType.label,
                                color = palette.textMuted,
                            )
                        }
                    }
                }
            }
        }
    }

    if (providerToDelete != null) {
        GattaOverlayDialog(
            show = true,
            title = stringResource(R.string.ui_remove_provider_9f848f),
            summary = stringResource(R.string.provider_delete_summary, providerToDelete?.name.orEmpty()),
            onDismissRequest = { providerToDelete = null },
        ) {
            MiuixDialogActions(
                confirmText = stringResource(R.string.ui_delete_3755f5),
                destructive = true,
                onCancel = { providerToDelete = null },
                onConfirm = {
                    scope.launch {
                        providerToDelete?.let { provider ->
                            ProviderRepository.deleteProvider(provider.id)
                            RuntimeConfigRepository.syncToRemotePreferences(GattaApp.serviceInstance)
                        }
                        providerToDelete = null
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun InstrumentProviderCard(
    provider: ProviderSetting,
    isSelectedProvider: Boolean,
    selectedModelId: String?,
    modelsExpanded: Boolean,
    pingStatus: String?,
    pinging: Boolean,
    onToggleModels: () -> Unit,
    onOpenDetail: () -> Unit,
    onSelectProvider: () -> Unit,
    onSelectModel: (String) -> Unit,
    onPing: () -> Unit,
    onLongDelete: (() -> Unit)?,
) {
    val palette = LocalInstrumentPalette.current
    val enabledModels = remember(provider.models) {
        provider.models.filter { it.isEnabled }.sortedBy { it.sortOrder }
    }
    val shape = RoundedCornerShape(18.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = if (provider.isEnabled) 1f else 0.62f }
            .instrumentSurface(
                shape = shape,
                elevation = InstrumentElevation.Raised,
                borderColor = if (isSelectedProvider) palette.accent.copy(alpha = 0.6f) else null,
            )
            .combinedClickable(onClick = onOpenDetail, onLongClick = onLongDelete)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ProviderIcon(provider)
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (provider.isEnabled) palette.ok else palette.textMuted),
                    )
                    Text(
                        text = provider.name,
                        style = InstrumentType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = buildString {
                        append(provider.typeLabel)
                        if (provider.baseUrl.isNotBlank()) {
                            append(" · ")
                            append(provider.baseUrl.removePrefix("https://").removePrefix("http://"))
                        }
                    },
                    style = InstrumentType.monoCaption,
                    color = palette.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (isSelectedProvider) {
                InstrumentStatusBadge(text = "ACTIVE", accent = true)
            } else if (!provider.isEnabled) {
                InstrumentStatusBadge(text = "OFF")
            } else {
                Text(
                    text = stringResource(R.string.provider_nav_use),
                    style = InstrumentType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.accentSoft)
                        .clickable(onClick = onSelectProvider)
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(palette.code)
                .border(0.5.dp, palette.lineSubtle, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = pluralStringResource(
                    R.plurals.provider_models_count,
                    enabledModels.size,
                    enabledModels.size,
                ) + if (enabledModels.isNotEmpty()) (if (modelsExpanded) " ▴" else " ▾") else "",
                style = InstrumentType.caption,
                color = palette.textSecondary,
                modifier = Modifier
                    .clickable(enabled = enabledModels.isNotEmpty(), onClick = onToggleModels)
                    .padding(vertical = 2.dp),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = pingStatus ?: AppStrings.get(R.string.mpls_006),
                    style = InstrumentType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = when {
                        pinging -> palette.accent
                        pingStatus?.startsWith("ERR") == true -> palette.accent
                        pingStatus != null -> palette.ok
                        else -> palette.textSecondary
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(enabled = !pinging, onClick = onPing),
                )
                Text(
                    text = AppStrings.get(R.string.mpls_007),
                    style = InstrumentType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.textPrimary,
                    modifier = Modifier.clickable(onClick = onOpenDetail),
                )
            }
        }

        AnimatedVisibility(
            visible = modelsExpanded && enabledModels.isNotEmpty(),
            enter = expandVertically(tween(220, easing = InstrumentMotion.Emphasized)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180, easing = InstrumentMotion.EmphasizedAccelerate)) + fadeOut(tween(120)),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                enabledModels.take(12).forEach { model ->
                    ProviderModelQuickRow(
                        model = model,
                        selected = isSelectedProvider && model.id == selectedModelId,
                        enabled = provider.isEnabled,
                        onClick = { onSelectModel(model.id) },
                    )
                }
                if (enabledModels.size > 12) {
                    Text(
                        text = AppStrings.get(R.string.mpls_008, enabledModels.size),
                        style = InstrumentType.caption,
                        color = palette.accent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenDetail)
                            .padding(vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ProviderModelQuickRow(
    model: Model,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    val shape = RoundedCornerShape(11.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) palette.accentSoft else palette.code)
            .border(
                width = if (selected) 0.9.dp else 0.5.dp,
                color = if (selected) palette.accent else palette.lineSubtle,
                shape = shape,
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = model.displayName.ifBlank { model.modelId },
                style = InstrumentType.monoBody.copy(
                    fontSize = 11.5.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                ),
                color = if (selected) palette.accent else palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = buildString {
                if (model.displayName.isNotBlank() && model.displayName != model.modelId) {
                    append(model.modelId)
                }
                model.effectiveContextWindow?.let { ctx ->
                    if (isNotEmpty()) append(" · ")
                    append("CTX ${formatCompactTokenCount(ctx)}")
                }
            }
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    style = InstrumentType.monoCaption,
                    color = palette.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(palette.accent),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(12.dp), tint = Color.White)
            }
        }
    }
}
