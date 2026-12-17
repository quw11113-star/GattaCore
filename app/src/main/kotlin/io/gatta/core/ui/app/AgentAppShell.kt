package io.gatta.core.ui.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ShortText
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.data.model.TtsProvider
import io.gatta.core.data.repository.SpeechSettingsRepository
import io.gatta.core.ui.components.AdaptiveTopAppBar
import io.gatta.core.ui.components.ApiQuotaChip
import io.gatta.core.ui.components.CharacterAvatar
import io.gatta.core.ui.components.ConversationSidePaneScaffold
import io.gatta.core.ui.components.MiuixBackButton
import io.gatta.core.ui.components.RoleplayChatUi
import io.gatta.core.ui.components.InstrumentChatTopBar
import io.gatta.core.ui.components.InstrumentSurfaceMode
import io.gatta.core.ui.components.InstrumentThemeHost
import io.gatta.core.ui.components.TopBarBackdrop
import io.gatta.core.ui.components.captureForTopBar
import io.gatta.core.ui.components.rememberTopBarBackdrop
import io.gatta.core.ui.components.topBarContainerColor
import io.gatta.core.ui.model.ConversationPaneUiState
import io.gatta.core.ui.model.ConversationSummaryUi
import io.gatta.core.ui.navigation.AppRoute
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowListPopup

/**
 * Agent App 统一壳层。
 *
 * - 负责全局 Scaffold、状态栏/横向安全边距、顶层工具栏。
 * - 首页工具栏只保留历史入口与溢出菜单，保持聊天舞台干净。
 * - 非首页子路由统一提供返回按钮与标题，避免每个页面各自像独立设置页。
 * - Settings 由标准二级页骨架自己提供 TopAppBar，壳层在此路由不重复绘制。
 */
@Composable
internal fun AgentAppShell(
    currentRoute: AppRoute?,
    isCurrentRoute: Boolean,
    conversationPaneState: ConversationPaneUiState?,
    isConversationPaneOpen: Boolean,
    onConversationPaneVisibilityChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    onOpenConversationPane: () -> Unit,
    onDismissConversationPane: () -> Unit,
    onSearchConversations: (String) -> Unit,
    onNewConversation: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenTaskCenter: () -> Unit,
    onLaunchKimiWeb: () -> Unit,
    kimiWebLabel: String,
    canStopKimiWeb: Boolean,
    onStopKimiWeb: () -> Unit,
    onRefreshKimiWeb: () -> Unit,
    onOpenBrowser: () -> Unit,
    onSelectConversation: (String) -> Unit,
    onConversationRename: (ConversationSummaryUi) -> Unit,
    onConversationExport: (ConversationSummaryUi) -> Unit,
    onConversationDelete: (ConversationSummaryUi) -> Unit,
    onOpenTools: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenCharacters: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenModelProviders: () -> Unit,
    modifier: Modifier = Modifier,
    homeCharacter: RoleplayChatUi? = null,
    onOpenCharacter: () -> Unit = {},
    agentCommunity: (@Composable (onBack: () -> Unit) -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val backdrop = rememberTopBarBackdrop()
    val topBarColor = topBarContainerColor(backdrop)
    val scaffoldChrome: @Composable (Boolean) -> Unit = { showBar ->
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.safeDrawing.only(
                WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
            ),
            topBar = {
                if (showBar && currentRoute !is AppRoute.Settings) {
                    TopBarBackdrop(backdrop) {
                        AgentTopBar(
                            route = currentRoute,
                            scrollBehavior = scrollBehavior,
                            color = topBarColor,
                            onBack = onBack,
                            onOpenConversationPane = onOpenConversationPane,
                            onNewConversation = onNewConversation,
                            onOpenTerminal = onOpenTerminal,
                            onOpenTaskCenter = onOpenTaskCenter,
                            onLaunchKimiWeb = onLaunchKimiWeb,
                            kimiWebLabel = kimiWebLabel,
                            canStopKimiWeb = canStopKimiWeb,
                            onStopKimiWeb = onStopKimiWeb,
                            onRefreshKimiWeb = onRefreshKimiWeb,
                            onOpenBrowser = onOpenBrowser,
                            homeCharacter = homeCharacter,
                            onOpenCharacter = onOpenCharacter,
                        )
                    }
                }
            },
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .captureForTopBar(backdrop)
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
            ) {
                // ── 聊天背景图层：仅在首页聊天时渲染；仪器表皮宿主叠在其上 ──
                if (currentRoute is AppRoute.Home) {
                    ChatBackgroundLayer()
                    InstrumentThemeHost(mode = InstrumentSurfaceMode.VEIL) {
                        Box(Modifier.fillMaxSize())
                    }
                }
                content(if (showBar) padding else PaddingValues(0.dp))
            }
        }
    }
    val contentFrame: @Composable () -> Unit = { scaffoldChrome(true) }
    // 社区页与对话侧栏自带返回与标题；打开时不画壳层顶栏，避免出现两条标题栏。
    val chromeForDeck: @Composable (Boolean) -> Unit = { showBar -> scaffoldChrome(showBar) }
    AgentSwipeDeck(
        isHome = currentRoute is AppRoute.Home,
        isCurrentRoute = isCurrentRoute,
        conversationVisible = isConversationPaneOpen,
        onConversationPaneVisibilityChange = onConversationPaneVisibilityChange,
        conversation = conversationPaneState?.let { state ->
            {
                // 重要：这里必须是面板内容本身，不能再嵌一层 ConversationSidePaneScaffold。
                // 外层 AgentSwipeDeck 已负责所有横向导航；嵌套 scaffold 会抢状态/拖动，
                // 导致顶栏按钮更新了旧侧栏状态，却看不到任何页面切换。
                androidx.compose.foundation.layout.BoxWithConstraints(
                    modifier = Modifier.fillMaxSize(),
                ) {
                    io.gatta.core.ui.components.ConversationPanePanel(
                        state = state,
                        width = maxWidth,
                        listState = androidx.compose.foundation.lazy.rememberLazyListState(),
                        onSearchChange = onSearchConversations,
                        onConversationSelected = onSelectConversation,
                        onConversationRename = onConversationRename,
                        onConversationExport = onConversationExport,
                        onConversationDelete = onConversationDelete,
                        onOpenSettings = onOpenSettings,
                        onOpenModelProviders = onOpenModelProviders,
                        onOpenTools = onOpenTools,
                        onOpenSkills = onOpenSkills,
                        onOpenCharacters = onOpenCharacters,
                        onOpenPermissions = onOpenPermissions,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        },
        agentCommunity = agentCommunity,
        chrome = chromeForDeck,
    )
}

@Composable
private fun AgentTopBar(
    route: AppRoute?,
    scrollBehavior: ScrollBehavior,
    color: Color,
    onBack: () -> Unit,
    onOpenConversationPane: () -> Unit,
    onNewConversation: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenTaskCenter: () -> Unit,
    onLaunchKimiWeb: () -> Unit,
    kimiWebLabel: String,
    canStopKimiWeb: Boolean,
    onStopKimiWeb: () -> Unit,
    onRefreshKimiWeb: () -> Unit,
    onOpenBrowser: () -> Unit,
    homeCharacter: RoleplayChatUi?,
    onOpenCharacter: () -> Unit,
) {
    val isHome = route is AppRoute.Home
    val navigationIcon: @Composable () -> Unit = {
        if (isHome) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onOpenConversationPane) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ShortText,
                        modifier = Modifier.size(24.dp),
                        contentDescription = stringResource(R.string.action_conversation_history),
                    )
                }
                // 角色对话的身份标识放在顶栏左侧，点按进入角色详情；普通对话保持空标题。
                homeCharacter?.let { character ->
                    CharacterTopBarIdentity(character = character, onClick = onOpenCharacter)
                }
            }
        } else {
            MiuixBackButton(onClick = onBack)
        }
    }
    val actions: @Composable RowScope.() -> Unit = {
        if (isHome) {
            // 首页右上角只留三样：额度、新对话、更多。任务中心收进更多菜单。
            ApiQuotaChip()
            IconButton(onClick = onNewConversation) {
                Icon(
                    imageVector = Icons.Rounded.AddComment,
                    modifier = Modifier.size(22.dp),
                    contentDescription = stringResource(R.string.action_new_conversation),
                )
            }
            TopBarOverflowMenu(
                onOpenTaskCenter = onOpenTaskCenter,
                onOpenTerminal = onOpenTerminal,
                onLaunchKimiWeb = onLaunchKimiWeb,
                kimiWebLabel = kimiWebLabel,
                canStopKimiWeb = canStopKimiWeb,
                onStopKimiWeb = onStopKimiWeb,
                onRefreshKimiWeb = onRefreshKimiWeb,
                onOpenBrowser = onOpenBrowser,
            )
        } else if (route !is AppRoute.SubagentTaskCenter && route !is AppRoute.SubagentTaskDetail) {
            IconButton(onClick = onOpenTaskCenter) {
                Icon(
                    imageVector = Icons.Rounded.Hub,
                    modifier = Modifier.size(23.dp),
                    contentDescription = stringResource(R.string.action_open_task_center),
                )
            }
        }
    }

    // 首页聊天舞台与终端这类整屏工具页没有可驱动折叠的滚动列表，大标题会一直展开、
    // 白占一屏顶部；它们使用紧凑标题，其余二级内容页统一使用可折叠大标题。
    val compactTitle = isHome || route is AppRoute.Terminal
    if (compactTitle) {
        if (isHome) {
            InstrumentChatTopBar(
                agentTitle = titleForRoute(route),
                modelSubtitle = "GATTA CORE",
                isStreaming = false,
                surfaceMode = InstrumentSurfaceMode.VEIL,
                onCycleSurfaceMode = {},
                onOpenConversationPane = onOpenConversationPane,
                homeCharacter = homeCharacter,
                onOpenCharacter = onOpenCharacter,
                actions = actions,
            )
        } else {
            SmallTopAppBar(
                title = titleForRoute(route),
                color = color,
                scrollBehavior = scrollBehavior,
                navigationIcon = navigationIcon,
                actions = actions,
            )
        }
    } else {
        AdaptiveTopAppBar(
            title = titleForRoute(route),
            color = color,
            scrollBehavior = scrollBehavior,
            navigationIcon = navigationIcon,
            actions = actions,
        )
    }
}

@Composable
private fun LiquidGlassChatTopBar(
    title: String,
    color: Color,
    navigationIcon: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        navigationIcon()
        Text(
            text = title,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.SemiBold,
        )
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

private val TopBarMenuIconSize = 20.dp

/**
 * 首页顶栏溢出菜单。WindowListPopup 以父布局为锚点，因此与触发按钮包在同一个 Box 中，
 * 弹层从按钮下方右对齐展开。
 */
@Composable
private fun TopBarOverflowMenu(
    onOpenTaskCenter: () -> Unit,
    onOpenTerminal: () -> Unit,
    onLaunchKimiWeb: () -> Unit,
    kimiWebLabel: String,
    canStopKimiWeb: Boolean,
    onStopKimiWeb: () -> Unit,
    onRefreshKimiWeb: () -> Unit,
    onOpenBrowser: () -> Unit,
) {
    var showMenu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val speechSettings by remember { SpeechSettingsRepository.settingsFlow() }.collectAsState(initial = null)
    val hasSpeechPlayback = speechSettings?.let { it.tts != TtsProvider.NONE } == true
    val autoReadEnabled = speechSettings?.chatAutoSpeak == true
    Box {
        IconButton(onClick = { onRefreshKimiWeb(); showMenu = true }) {
            Icon(
                imageVector = Icons.Outlined.MoreHoriz,
                modifier = Modifier.size(24.dp),
                contentDescription = stringResource(R.string.action_more),
            )
        }
        WindowListPopup(
            show = showMenu,
            alignment = PopupPositionProvider.Align.End,
            onDismissRequest = { showMenu = false },
        ) {
            val taskCenterText = stringResource(R.string.action_open_task_center)
            val openTerminalText = stringResource(R.string.action_open_terminal)
            val launchKimiWebText = kimiWebLabel
            val stopKimiWebText = stringResource(R.string.capability_kimi_stop)
            val openBrowserText = stringResource(R.string.action_open_browser)
            val autoReadText = stringResource(
                if (autoReadEnabled) R.string.speech_disable_auto_read else R.string.speech_enable_auto_read,
            )
            // 每项自带点击动作，不再靠下标对应，增减菜单项不会错位。
            val entries = buildList<OverflowEntry> {
                add(
                    OverflowEntry(
                        DropdownItem(
                            text = taskCenterText,
                            icon = { modifier ->
                                Icon(
                                    imageVector = Icons.Rounded.Hub,
                                    contentDescription = null,
                                    modifier = modifier.size(TopBarMenuIconSize),
                                )
                            },
                        ),
                        onOpenTaskCenter,
                    ),
                )
                add(
                    OverflowEntry(
                        DropdownItem(
                            text = openTerminalText,
                            icon = { modifier ->
                                Icon(
                                    imageVector = Icons.Rounded.Terminal,
                                    contentDescription = null,
                                    modifier = modifier.size(TopBarMenuIconSize),
                                )
                            },
                        ),
                        onOpenTerminal,
                    ),
                )
                add(
                    OverflowEntry(
                        DropdownItem(
                            text = launchKimiWebText,
                            icon = { modifier ->
                                Icon(
                                    painter = painterResource(R.drawable.ic_kimi_code),
                                    contentDescription = null,
                                    modifier = modifier.size(TopBarMenuIconSize),
                                )
                            },
                        ),
                        onLaunchKimiWeb,
                    ),
                )
                add(
                    OverflowEntry(
                        DropdownItem(
                            text = openBrowserText,
                            icon = { modifier ->
                                Icon(
                                    imageVector = Icons.Rounded.Language,
                                    contentDescription = null,
                                    modifier = modifier.size(TopBarMenuIconSize),
                                )
                            },
                        ),
                        onOpenBrowser,
                    ),
                )
                if (canStopKimiWeb) {
                    add(
                        OverflowEntry(
                            DropdownItem(
                                text = stopKimiWebText,
                                icon = { modifier ->
                                    Icon(
                                        imageVector = Icons.Rounded.Stop,
                                        contentDescription = null,
                                        modifier = modifier.size(TopBarMenuIconSize),
                                    )
                                },
                            ),
                            onStopKimiWeb,
                        ),
                    )
                }
                if (hasSpeechPlayback) {
                    add(
                        OverflowEntry(
                            DropdownItem(
                                text = autoReadText,
                                icon = { modifier ->
                                    Icon(
                                        imageVector = if (autoReadEnabled) Icons.AutoMirrored.Rounded.VolumeUp
                                            else Icons.AutoMirrored.Rounded.VolumeOff,
                                        contentDescription = null,
                                        modifier = modifier.size(TopBarMenuIconSize),
                                    )
                                },
                            ),
                        ) {
                            speechSettings?.let { current ->
                                scope.launch {
                                    SpeechSettingsRepository.save(current.copy(chatAutoSpeak = !current.chatAutoSpeak))
                                }
                            }
                        },
                    )
                }
            }
            ListPopupColumn {
                entries.forEachIndexed { index, entry ->
                    DropdownImpl(
                        item = entry.item,
                        optionSize = entries.size,
                        isSelected = false,
                        index = index,
                        onSelectedIndexChange = {
                            showMenu = false
                            entry.onClick()
                        },
                    )
                }
            }
        }
    }
}

private class OverflowEntry(val item: DropdownItem, val onClick: () -> Unit)

@Composable
private fun titleForRoute(route: AppRoute?): String = when (route) {
    is AppRoute.Home, is AppRoute.Browser -> ""
    is AppRoute.Terminal -> stringResource(R.string.route_terminal)
    is AppRoute.Tools -> stringResource(R.string.route_tools)
    is AppRoute.WebToolsSettings -> stringResource(R.string.web_tools_settings_title)
    is AppRoute.PcControlSettings -> stringResource(R.string.pc_control_title)
    is AppRoute.EigenFlux -> stringResource(R.string.eigenflux_title)
    is AppRoute.EigenFluxMessages -> stringResource(R.string.route_eigenflux_messages)
    is AppRoute.Extensions -> stringResource(R.string.extensions_title)
    is AppRoute.Skills -> stringResource(R.string.route_skills)
    is AppRoute.Subagents -> "Subagent"
    is AppRoute.SubagentTaskCenter -> stringResource(R.string.route_task_center)
    is AppRoute.SubagentTaskDetail -> stringResource(R.string.subagent_task_detail_title)
    is AppRoute.Characters -> stringResource(R.string.route_characters)
    is AppRoute.CharacterDetail -> stringResource(R.string.route_character_detail)
    is AppRoute.CharacterEditor -> stringResource(R.string.route_character_editor)
    is AppRoute.CharacterPersona -> stringResource(R.string.route_character_persona)
    is AppRoute.CharacterMemory -> stringResource(R.string.route_character_memory)
    is AppRoute.Permissions -> stringResource(R.string.route_permissions)
    is AppRoute.SystemEnhance -> stringResource(R.string.route_system_enhancements)
    is AppRoute.Settings -> stringResource(R.string.route_settings)
    is AppRoute.ImageGenerationSettings -> stringResource(R.string.route_image_generation)
    is AppRoute.SpeechSettings -> stringResource(R.string.speech_settings_title)
    is AppRoute.SpeechRecognition -> stringResource(R.string.speech_recognition_title)
    is AppRoute.SpeechSynthesis -> stringResource(R.string.speech_synthesis_title)
    is AppRoute.SpeechOss -> stringResource(R.string.speech_oss_title)
    is AppRoute.AppearanceSettings -> stringResource(R.string.appearance_title)
    is AppRoute.MainConversationFlowSettings -> stringResource(R.string.main_flow_title)
    is AppRoute.ReadingSettings -> stringResource(R.string.reading_settings_title)
    is AppRoute.BackgroundImageSettings -> stringResource(R.string.appearance_bg_title)
    is AppRoute.GattaGifts -> stringResource(R.string.gatta_gifts_title)
    is AppRoute.WarGame -> stringResource(R.string.war_title)
    is AppRoute.WarRecords -> stringResource(R.string.war_records_title)
    is AppRoute.TruckSim -> stringResource(R.string.route_trucksim)
    is AppRoute.FrameworkManager -> stringResource(R.string.route_framework_manager)
    is AppRoute.PrivilegeHub -> stringResource(R.string.route_privilege_hub)
    is AppRoute.SelfDrive -> stringResource(R.string.route_selfdrive)
    is AppRoute.HookScripts -> stringResource(R.string.route_hook_scripts)
    is AppRoute.CapabilityHub -> stringResource(R.string.route_capability_hub)
    is AppRoute.Emotion -> stringResource(R.string.route_emotion)
    is AppRoute.DataBackup -> stringResource(R.string.data_backup_title)
    is AppRoute.Memory -> stringResource(R.string.route_memory)
    is AppRoute.Knowledge -> stringResource(R.string.settings_knowledge_title)
    is AppRoute.LinuxEnvironment -> stringResource(R.string.route_linux_environment)
    is AppRoute.Workspace -> stringResource(R.string.capability_workspace)
    is AppRoute.SharedFolders -> stringResource(R.string.route_shared_folders)
    is AppRoute.LinuxFiles -> stringResource(R.string.route_linux_files)
    is AppRoute.ModelProviders -> stringResource(R.string.route_model_providers)
    is AppRoute.CommunityCatalog -> stringResource(R.string.route_community_catalog)
    is AppRoute.CommunityCatalogProvider -> stringResource(R.string.route_community_catalog_provider)
    is AppRoute.McpServers -> stringResource(R.string.route_mcp_servers)
    is AppRoute.McpServerDetail -> stringResource(R.string.route_mcp_server_detail)
    is AppRoute.ModelProviderDetail -> stringResource(R.string.route_provider_details)
    is AppRoute.ModelProviderNew -> stringResource(R.string.route_new_provider)
    is AppRoute.PromptPreset -> stringResource(R.string.route_prompt_preset)
    null -> stringResource(R.string.app_name)
}

@Composable
private fun CharacterTopBarIdentity(character: RoleplayChatUi, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(start = 4.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CharacterAvatar(
            name = character.characterName,
            avatarPath = character.avatarPath,
            size = 32.dp,
            shape = CircleShape,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = character.characterName,
            style = MiuixTheme.textStyles.body1,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 180.dp),
        )
    }
}

