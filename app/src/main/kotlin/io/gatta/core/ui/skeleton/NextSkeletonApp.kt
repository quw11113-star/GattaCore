package io.gatta.core.ui.skeleton

import io.gatta.core.AppStrings
import androidx.annotation.StringRes
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.SupervisorAccount
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import io.gatta.core.R
import io.gatta.core.agent.browser.BrowserSessionRegistry
import io.gatta.core.agent.subagent.SubagentTaskRecord
import io.gatta.core.agent.subagent.SubagentTaskRuntime
import io.gatta.core.ui.AppearanceSettingsScreen
import io.gatta.core.ui.BackgroundImageSettingsScreen
import io.gatta.core.ui.MainActivityLaunchRequests
import io.gatta.core.ui.MainConversationFlowSettingsScreen
import io.gatta.core.ui.ReadingSettingsScreen
import io.gatta.core.ui.SettingsScreen
import io.gatta.core.ui.app.AgentAppStateHost
import io.gatta.core.ui.app.AgentHomeActionHandler
import io.gatta.core.ui.app.CharacterLibraryViewModel
import io.gatta.core.ui.app.ChatBackgroundLayer
import io.gatta.core.ui.app.CommunityCatalogViewModel
import io.gatta.core.ui.app.LocalAppearanceSettings
import io.gatta.core.ui.app.LocalBackgroundAnalysis
import io.gatta.core.ui.app.LocalBlurEnabled
import io.gatta.core.ui.app.MessageMutationTarget
import io.gatta.core.ui.app.buildToolsState
import io.gatta.core.ui.app.rememberExecutionNotificationRequest
import io.gatta.core.ui.components.ChatDrawerNav
import io.gatta.core.ui.components.ChatHomeDrawer
import io.gatta.core.ui.components.GattaPreferenceTheme
import io.gatta.core.ui.components.InstrumentChatTopBar
import io.gatta.core.ui.components.InstrumentMotion
import io.gatta.core.ui.components.InstrumentNavTab
import io.gatta.core.ui.components.InstrumentSectionBottomBar
import io.gatta.core.ui.components.InstrumentSurfaceMode
import io.gatta.core.ui.components.InstrumentSurfaceStore
import io.gatta.core.ui.components.InstrumentThemeHost
import io.gatta.core.ui.components.LocalInstrumentPalette
import io.gatta.core.ui.components.LocalWallpaperBackdrop
import io.gatta.core.ui.components.MiuixDialogActions
import io.gatta.core.ui.model.AgentMemoryAction
import io.gatta.core.ui.model.AgentSkillsAction
import io.gatta.core.ui.model.AgentSystemEnhanceAction
import io.gatta.core.ui.model.AgentToolsAction
import io.gatta.core.ui.model.PermissionHealthAction
import io.gatta.core.ui.model.SubagentTasksUiState
import io.gatta.core.ui.model.toUi
import io.gatta.core.ui.navigation.AgentNavigator
import io.gatta.core.ui.navigation.AppRoute
import io.gatta.core.ui.pages.providers.CommunityCatalogProviderScreen
import io.gatta.core.ui.pages.providers.CommunityCatalogScreen
import io.gatta.core.ui.pages.providers.ModelProviderDetailScreen
import io.gatta.core.ui.pages.providers.ModelProviderListScreen
import io.gatta.core.ui.screens.backup.DataBackupScreen
import io.gatta.core.ui.screens.browser.AgentBrowserActivity
import io.gatta.core.ui.screens.characters.CharacterDetailScreen
import io.gatta.core.ui.screens.characters.CharacterEditorScreen
import io.gatta.core.ui.screens.characters.CharacterLibraryScreen
import io.gatta.core.ui.screens.characters.CharacterMemoryScreen
import io.gatta.core.ui.screens.characters.CharacterPersonaScreen
import io.gatta.core.ui.screens.enhance.SystemEnhanceScreen
import io.gatta.core.ui.screens.extensions.ExtensionsScreen
import io.gatta.core.ui.screens.framework.FrameworkManagerScreen
import io.gatta.core.ui.screens.home.AgentHomeScreen
import io.gatta.core.ui.screens.hooks.HookScriptsScreen
import io.gatta.core.ui.screens.hub.CapabilityHubScreen
import io.gatta.core.ui.screens.knowledge.KnowledgeScreen
import io.gatta.core.ui.screens.mcp.McpServerDetailScreen
import io.gatta.core.ui.screens.mcp.McpServersScreen
import io.gatta.core.ui.screens.memory.AgentMemoryScreen
import io.gatta.core.ui.screens.pc.PcControlSettingsScreen
import io.gatta.core.ui.screens.permissions.PermissionHealthScreen
import io.gatta.core.ui.screens.permissions.PrivilegeHubScreen
import io.gatta.core.ui.screens.preset.PromptPresetScreen
import io.gatta.core.ui.screens.settings.ImageGenerationScreen
import io.gatta.core.ui.screens.skills.AgentSkillsScreen
import io.gatta.core.ui.screens.subagent.SubagentSettingsScreen
import io.gatta.core.ui.screens.subagent.SubagentTaskCenterScreen
import io.gatta.core.ui.screens.subagent.SubagentTaskDetailScreen
import io.gatta.core.ui.screens.terminal.LinuxEnvironmentScreen
import io.gatta.core.ui.screens.terminal.LinuxFilesScreen
import io.gatta.core.ui.screens.terminal.SharedFoldersScreen
import io.gatta.core.ui.screens.terminal.TerminalEntryScreen
import io.gatta.core.ui.screens.terminal.WorkspaceScreen
import io.gatta.core.ui.screens.tools.AgentToolsScreen
import io.gatta.core.ui.voice.SpeechOssScreen
import io.gatta.core.ui.voice.SpeechRecognitionScreen
import io.gatta.core.ui.voice.SpeechSettingsScreen
import io.gatta.core.ui.voice.SpeechSynthesisScreen
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.layout.DialogDefaults
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

/**
 * Gatta Core 全局精密仪器壳层（全 5 分区统一承载三态表皮 INK / PAPER / VEIL）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NextSkeletonApp(
    stateHost: AgentAppStateHost,
    launchRequests: MainActivityLaunchRequests,
    onLaunchRequestsChange: (MainActivityLaunchRequests, Boolean?) -> Unit,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    val agentState = stateHost.state
    val backStack = rememberNavBackStack<AppRoute>(AppRoute.Home)
    val navigator = remember(backStack) { AgentNavigator(backStack) }
    val requestExecutionNotifications = rememberExecutionNotificationRequest()
    var showConversationPicker by remember { mutableStateOf(false) }
    var showHomeDrawer by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<String?>(null) }
    var messageDeleteTarget by remember { mutableStateOf<MessageMutationTarget?>(null) }
    var messageRegenerateTarget by remember { mutableStateOf<MessageMutationTarget?>(null) }
    val conversationPaneState = agentState.conversationPaneState
    val toolsState = remember { buildToolsState(context) }
    val settingsListState = rememberLazyListState()
    val characterStore = viewModel<CharacterLibraryViewModel>().store
    val memoryStore = stateHost.viewModel.memory
    val permissionHealth = stateHost.viewModel.permissionHealth
    val communityCatalogStore = viewModel<CommunityCatalogViewModel>().store
    val skills = stateHost.viewModel.skills
    val appContext = context.applicationContext

    LaunchedEffect(appContext) {
        InstrumentSurfaceStore.init(appContext)
        SubagentTaskRuntime.start(appContext)
    }
    val subagentTaskRepository = remember(appContext) { SubagentTaskRuntime.repository(appContext) }
    val subagentTaskRows by subagentTaskRepository.observeAll().collectAsState(initial = emptyList())
    val subagentTaskState = remember(subagentTaskRows) {
        SubagentTasksUiState(subagentTaskRows.map(SubagentTaskRecord::toUi))
    }
    val taskScope = rememberCoroutineScope()
    val currentRoute = navigator.current()

    LaunchedEffect(launchRequests.terminal) {
        if (launchRequests.terminal) {
            navigator.push(AppRoute.Terminal)
            onLaunchRequestsChange(launchRequests.copy(terminal = false), null)
        }
    }
    LaunchedEffect(launchRequests.speechSettings) {
        if (launchRequests.speechSettings) {
            navigator.push(AppRoute.SpeechSettings)
            onLaunchRequestsChange(launchRequests.copy(speechSettings = false), null)
        }
    }
    LaunchedEffect(launchRequests.conversationId) {
        launchRequests.conversationId?.let { id ->
            agentState.selectConversation(id)
            navigator.popToHome()
            onLaunchRequestsChange(launchRequests.copy(conversationId = null), null)
        }
    }
    LaunchedEffect(launchRequests.archivedConversation) {
        launchRequests.archivedConversation?.let { request ->
            if (agentState.openArchivedConversation(request.source, request.conversationKey)) navigator.popToHome()
            onLaunchRequestsChange(launchRequests.copy(archivedConversation = null), null)
        }
    }
    LaunchedEffect(launchRequests.assistantConversationKey) {
        launchRequests.assistantConversationKey?.let { key ->
            val opened = agentState.openAssistantConversation(key)
            if (opened) navigator.popToHome()
            onLaunchRequestsChange(launchRequests.copy(assistantConversationKey = null), opened)
        }
    }
    LaunchedEffect(launchRequests.resumeAfterInstall, agentState.homeState.isConversationLoaded) {
        val text = launchRequests.resumeAfterInstall
        if (!text.isNullOrBlank() && agentState.homeState.isConversationLoaded) {
            agentState.prefillInput(text)
            onLaunchRequestsChange(launchRequests.copy(resumeAfterInstall = null), null)
        }
    }

    val selected = sectionFor(currentRoute)

    var lastDepth by remember { mutableIntStateOf(backStack.size) }
    val isPop = backStack.size < lastDepth
    SideEffect { lastDepth = backStack.size }

    BackHandler(enabled = backStack.size > 1) {
        navigator.pop()
    }

    val surfaceMode = InstrumentSurfaceStore.mode
    val blurEnabled = LocalBlurEnabled.current
    val bgSettings = LocalAppearanceSettings.current.backgroundImage
    val hasBackgroundImage = bgSettings.enabled && LocalBackgroundAnalysis.current != null
    val wallpaperBackdrop = if (surfaceMode == InstrumentSurfaceMode.VEIL && blurEnabled && isRuntimeShaderSupported()) {
        rememberLayerBackdrop {
            drawRect(Color(0xFF0A0C12))
            drawContent()
        }
    } else {
        null
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 壁纸层位于最底：VEIL 模式全局透出轻纱壁纸；无壁纸时以极克制星云底色兜底。
        // 仅捕获壁纸层作为毛玻璃 backdrop，绝不包含任何使用 textureBlur 的子树。
        if (surfaceMode == InstrumentSurfaceMode.VEIL) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (wallpaperBackdrop != null) Modifier.layerBackdrop(wallpaperBackdrop) else Modifier),
            ) {
                ChatBackgroundLayer()
                if (!hasBackgroundImage) ChatAtelierBackdrop()
            }
        }

        // 全局 InstrumentThemeHost 统一包裹全部 5 大分区、底栏与侧滑抽屉，彻底解决表皮割裂。
        CompositionLocalProvider(LocalWallpaperBackdrop provides wallpaperBackdrop) {
        InstrumentThemeHost(mode = surfaceMode) {
            val palette = LocalInstrumentPalette.current
            GattaPreferenceTheme {
            Scaffold(
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
            ) { _ ->
            Column(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    AnimatedContent(
                        targetState = currentRoute,
                        contentKey = { it },
                        transitionSpec = {
                            val dir = if (isPop) -1 else 1
                            (fadeIn(tween(240, easing = InstrumentMotion.EmphasizedDecelerate)) +
                                slideInHorizontally(tween(260, easing = InstrumentMotion.Emphasized)) {
                                    (it * 0.05f * dir).toInt()
                                }) togetherWith
                                (fadeOut(tween(180, easing = InstrumentMotion.EmphasizedAccelerate)) +
                                    slideOutHorizontally(tween(240, easing = InstrumentMotion.Emphasized)) {
                                        (-it * 0.04f * dir).toInt()
                                    }) using SizeTransform(clip = false)
                        },
                        label = "route",
                    ) { targetRoute ->
                    val targetSection = sectionFor(targetRoute)
                    if (targetSection == SkeletonSection.CHAT) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            val topBarFallbackTitle = conversationPaneState.conversations
                                .firstOrNull { it.id == conversationPaneState.selectedConversationId }
                                ?.title
                                ?.takeIf { it.isNotBlank() }
                                ?: stringResource(R.string.app_name)
                            InstrumentChatTopBar(
                                agentTitle = agentState.homeState.roleplay?.characterName ?: topBarFallbackTitle,
                                modelSubtitle = agentState.modelPickerState.selectedModel?.displayName ?: "--",
                                isStreaming = agentState.homeState.isStreaming,
                                surfaceMode = surfaceMode,
                                onCycleSurfaceMode = {
                                    InstrumentSurfaceStore.cycle(context)
                                },
                                onOpenConversationPane = { showHomeDrawer = true },
                                actions = {
                                    IconButton(
                                        onClick = { navigator.push(AppRoute.SubagentTaskCenter) },
                                        modifier = Modifier.size(34.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.SupervisorAccount,
                                            contentDescription = stringResource(R.string.chat_topbar_action_subagent_tasks),
                                            modifier = Modifier.size(17.dp),
                                            tint = palette.textPrimary,
                                        )
                                    }
                                },
                            )
                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                AgentHomeScreen(
                                    onOpenModelProviders = { navigator.push(AppRoute.ModelProviders) },
                                    state = agentState.homeState,
                                    modelPickerState = agentState.modelPickerState,
                                    conversationKey = agentState.conversationPaneState.selectedConversationId,
                                    onAction = { action ->
                                        AgentHomeActionHandler.handle(
                                            action = action,
                                            agentState = agentState,
                                            requestExecutionNotifications = requestExecutionNotifications,
                                            pushRoute = navigator::push,
                                            openConversationBrowser = {
                                                val sessionKey = conversationPaneState.selectedConversationId
                                                    ?: BrowserSessionRegistry.MANUAL_SESSION_KEY
                                                navigator.push(AppRoute.Browser(sessionKey))
                                            },
                                            onDeleteMessageConfirmation = { id, later ->
                                                messageDeleteTarget = MessageMutationTarget(id, later)
                                            },
                                            onRegenerateMessageConfirmation = { id, later ->
                                                messageRegenerateTarget = MessageMutationTarget(id, later)
                                            },
                                        )
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    } else {
                        when (val route = targetRoute) {
                            is AppRoute.Browser -> {
                                LaunchedEffect(route) {
                                    context.startActivity(AgentBrowserActivity.createIntent(context, route.sessionKey))
                                    backStack.remove(route)
                                    if (backStack.isEmpty()) backStack.add(AppRoute.Home)
                                }
                            }
                            AppRoute.Terminal -> {
                                LaunchedEffect(Unit) { requestExecutionNotifications() }
                                TerminalEntryScreen(
                                    terminalStore = stateHost.viewModel.terminalStore,
                                    consoleStore = stateHost.viewModel.consoleStore,
                                    onOpenEnvironment = { navigator.push(AppRoute.LinuxEnvironment) },
                                )
                            }
                            AppRoute.Workspace -> WorkspaceScreen(onBack = { navigator.pop() })
                            AppRoute.LinuxEnvironment -> LinuxEnvironmentScreen(
                                context = context,
                                onNavigate = { navigator.push(it) },
                                onBack = { navigator.pop() },
                            )
                            AppRoute.SharedFolders -> SharedFoldersScreen(
                                context = context,
                                onBack = { navigator.pop() },
                            )
                            is AppRoute.LinuxFiles -> LinuxFilesScreen(
                                context = context,
                                distribution = route.distribution,
                                onBack = { navigator.pop() },
                            )
                            AppRoute.Characters -> {
                                LaunchedEffect(currentRoute == AppRoute.Characters) {
                                    if (currentRoute == AppRoute.Characters) characterStore.loadLibrary()
                                }
                                CharacterLibraryScreen(
                                    store = characterStore,
                                    onNavigate = { if (navigator.current() == AppRoute.Characters) navigator.push(it) },
                                    onBack = { navigator.pop() },
                                )
                            }
                            is AppRoute.CharacterDetail -> {
                                LaunchedEffect(route.characterId, currentRoute == route) {
                                    if (currentRoute == route) characterStore.loadDetail(route.characterId)
                                }
                                CharacterDetailScreen(
                                    id = route.characterId,
                                    store = characterStore,
                                    onNavigate = { if (navigator.current() == route) navigator.push(it) },
                                    onBack = { navigator.pop() },
                                    onStart = { binding, greeting ->
                                        agentState.startCharacterConversation(binding, greeting)
                                        navigator.popToHome()
                                    },
                                )
                            }
                            is AppRoute.CharacterEditor -> {
                                LaunchedEffect(route.characterId, currentRoute == route) {
                                    if (currentRoute == route) characterStore.loadEditor(route.characterId)
                                }
                                CharacterEditorScreen(
                                    id = route.characterId,
                                    store = characterStore,
                                    onBack = { navigator.pop() },
                                    onSaved = { id ->
                                        if (navigator.current() == route) navigator.replace(AppRoute.CharacterDetail(id))
                                    },
                                )
                            }
                            AppRoute.PromptPreset -> PromptPresetScreen(onBack = { navigator.pop() })
                            AppRoute.CharacterPersona -> {
                                LaunchedEffect(currentRoute == AppRoute.CharacterPersona) {
                                    if (currentRoute == AppRoute.CharacterPersona) characterStore.loadPersona()
                                }
                                CharacterPersonaScreen(characterStore) { navigator.pop() }
                            }
                            is AppRoute.CharacterMemory -> {
                                LaunchedEffect(route.characterId, currentRoute == route) {
                                    if (currentRoute == route) characterStore.loadMemory(route.characterId)
                                }
                                CharacterMemoryScreen(route.characterId, characterStore) { navigator.pop() }
                            }
                            AppRoute.Knowledge -> {
                                KnowledgeScreen(
                                    onBack = { navigator.pop() },
                                    onUseInChat = { entry ->
                                        navigator.pop()
                                        val prompt = buildString {
                                            append(AppStrings.get(R.string.nsa_000)).append(entry.title).append(AppStrings.get(R.string.nsa_001))
                                            append(entry.body.take(4000))
                                            append(AppStrings.get(R.string.nsa_002))
                                        }
                                        agentState.prefillInput(prompt)
                                        agentState.sendCurrentMessage(prompt)
                                    },
                                    onOrganize = { prompt ->
                                        navigator.pop()
                                        agentState.prefillInput(prompt)
                                        agentState.sendCurrentMessage(prompt)
                                    },
                                )
                            }
                            AppRoute.Memory -> {
                                LaunchedEffect(currentRoute == AppRoute.Memory) {
                                    if (currentRoute == AppRoute.Memory) memoryStore.refreshMemory()
                                }
                                AgentMemoryScreen(
                                    state = memoryStore.memoryState,
                                    onAction = { action ->
                                        when (action) {
                                            AgentMemoryAction.NavigateBack -> navigator.pop()
                                            is AgentMemoryAction.ToggleEnabled -> memoryStore.setMemoryEnabled(action.enabled)
                                            is AgentMemoryAction.DraftChanged -> memoryStore.updateMemoryDraft(action.content)
                                            AgentMemoryAction.Save -> memoryStore.saveMemory()
                                            AgentMemoryAction.Clear -> memoryStore.clearMemory()
                                            AgentMemoryAction.DismissNotice -> memoryStore.dismissMemoryNotice()
                                            AgentMemoryAction.Prune -> memoryStore.pruneMemory()
                                        }
                                    },
                                )
                            }
                            AppRoute.Tools -> AgentToolsScreen(
                                state = toolsState,
                                onAction = { action ->
                                    when (action) {
                                        AgentToolsAction.NavigateBack -> navigator.pop()
                                        AgentToolsAction.OpenBrowser -> {
                                            val sessionKey = conversationPaneState.selectedConversationId
                                                ?: BrowserSessionRegistry.MANUAL_SESSION_KEY
                                            navigator.push(AppRoute.Browser(sessionKey))
                                        }
                                        AgentToolsAction.OpenEnhancements -> navigator.push(AppRoute.SystemEnhance)
                                        AgentToolsAction.OpenPermissions -> navigator.push(AppRoute.Permissions)
                                    }
                                },
                            )
                            AppRoute.Skills -> {
                                LaunchedEffect(Unit) { skills.refreshSkills() }
                                AgentSkillsScreen(
                                    state = skills.skillsState,
                                    onAction = { action ->
                                        when (action) {
                                            AgentSkillsAction.NavigateBack -> navigator.pop()
                                            is AgentSkillsAction.ImportZip -> skills.importSkillZip(action.uri)
                                            AgentSkillsAction.ConfirmZipReplacement -> skills.confirmSkillZipReplacement()
                                            AgentSkillsAction.CancelZipReplacement -> skills.cancelSkillZipReplacement()
                                            AgentSkillsAction.DismissNotice -> skills.dismissSkillNotice()
                                            is AgentSkillsAction.ToggleSkill -> skills.toggleSkill(action.skillId, action.enabled)
                                            is AgentSkillsAction.DeleteSkill -> skills.deleteSkill(action.skillId)
                                            is AgentSkillsAction.ReinstallBuiltin -> skills.reinstallBuiltin(action.skillId)
                                        }
                                    },
                                )
                            }
                            AppRoute.Subagents -> SubagentSettingsScreen(onBack = { navigator.pop() })
                            AppRoute.SubagentTaskCenter -> SubagentTaskCenterScreen(
                                state = subagentTaskState,
                                currentConversationKey = conversationPaneState.selectedConversationId,
                                onBack = { navigator.pop() },
                                onOpenTask = { navigator.push(AppRoute.SubagentTaskDetail(it)) },
                                onCancelTask = { taskId -> taskScope.launch { SubagentTaskRuntime.cancel(appContext, taskId) } },
                            )
                            is AppRoute.SubagentTaskDetail -> {
                                SubagentTaskDetailScreen(
                                    task = subagentTaskState.task(route.taskId),
                                    onBack = { navigator.pop() },
                                    onCancelTask = { taskId -> taskScope.launch { SubagentTaskRuntime.cancel(appContext, taskId) } },
                                )
                            }
                            AppRoute.McpServers -> McpServersScreen(
                                onNavigate = { navigator.push(it) },
                                onBack = { navigator.pop() },
                            )
                            is AppRoute.McpServerDetail -> McpServerDetailScreen(
                                serverId = route.serverId,
                                onBack = { navigator.pop() },
                            )
                            AppRoute.Extensions -> ExtensionsScreen(onBack = { navigator.pop() })
                            AppRoute.CapabilityHub -> CapabilityHubScreen(
                                onBack = { navigator.pop() },
                                onNavigate = { navigator.push(it) },
                            )
                            AppRoute.AppearanceSettings -> AppearanceSettingsScreen(
                                onBack = { navigator.pop() },
                                onNavigate = { navigator.push(it) },
                            )
                            AppRoute.ReadingSettings -> ReadingSettingsScreen(onBack = { navigator.pop() })
                            AppRoute.MainConversationFlowSettings -> MainConversationFlowSettingsScreen(onBack = { navigator.pop() })
                            AppRoute.BackgroundImageSettings -> BackgroundImageSettingsScreen(onBack = { navigator.pop() })
                            AppRoute.ImageGenerationSettings -> ImageGenerationScreen(onBack = { navigator.pop() })
                            AppRoute.SpeechSettings -> SpeechSettingsScreen(
                                onBack = { navigator.pop() },
                                onNavigate = { navigator.push(it) },
                            )
                            AppRoute.SpeechRecognition -> SpeechRecognitionScreen(
                                onBack = { navigator.pop() },
                                onOpenOss = { navigator.push(AppRoute.SpeechOss) },
                            )
                            AppRoute.SpeechSynthesis -> SpeechSynthesisScreen(onBack = { navigator.pop() })
                            AppRoute.SpeechOss -> SpeechOssScreen(onBack = { navigator.pop() })
                            AppRoute.ModelProviders -> ModelProviderListScreen(
                                onNavigate = { navigator.push(it) },
                                onBack = { navigator.pop() },
                            )
                            is AppRoute.ModelProviderDetail -> ModelProviderDetailScreen(
                                providerId = route.providerId,
                                onBack = { navigator.pop() },
                            )
                            is AppRoute.ModelProviderNew -> ModelProviderDetailScreen(
                                newType = route.providerType,
                                onBack = { navigator.pop() },
                            )
                            AppRoute.FrameworkManager -> FrameworkManagerScreen(onBack = { navigator.pop() })
                            AppRoute.PrivilegeHub -> PrivilegeHubScreen(
                                onBack = { navigator.pop() },
                                onAskAi = { prompt ->
                                    agentState.prefillInput(prompt)
                                    navigator.popToHome()
                                },
                            )
                            AppRoute.HookScripts -> HookScriptsScreen(onBack = { navigator.pop() })
                            AppRoute.DataBackup -> DataBackupScreen(
                                context = context,
                                onBack = { navigator.pop() },
                                onExport = agentState::exportBackup,
                                onInspect = agentState::inspectBackup,
                                onImport = agentState::importBackup,
                            )
                            AppRoute.CommunityCatalog -> CommunityCatalogScreen(
                                store = communityCatalogStore,
                                onNavigate = { navigator.push(it) },
                                onBack = { navigator.pop() },
                            )
                            is AppRoute.CommunityCatalogProvider -> CommunityCatalogProviderScreen(
                                catalogId = route.catalogId,
                                store = communityCatalogStore,
                                onImported = { navigator.replace(AppRoute.ModelProviderDetail(it)) },
                                onBack = { navigator.pop() },
                            )
                            AppRoute.Permissions -> {
                                LaunchedEffect(currentRoute == AppRoute.Permissions) {
                                    if (currentRoute == AppRoute.Permissions) permissionHealth.refreshPermissionHealth()
                                }
                                PermissionHealthScreen(
                                    state = permissionHealth.permissionHealthState,
                                    onAction = { action ->
                                        when (action) {
                                            PermissionHealthAction.NavigateBack -> navigator.pop()
                                            PermissionHealthAction.RefreshPrivilege -> permissionHealth.refreshPrivilege()
                                            PermissionHealthAction.RequestShizukuPermission -> permissionHealth.requestShizukuPermission()
                                            is PermissionHealthAction.OpenItemAction -> runCatching {
                                                context.startActivity(
                                                    android.content.Intent(
                                                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                        android.net.Uri.parse("package:${context.packageName}"),
                                                    ),
                                                )
                                            }
                                        }
                                    },
                                )
                            }
                            AppRoute.SystemEnhance -> SystemEnhanceScreen(
                                onAction = { action ->
                                    when (action) {
                                        AgentSystemEnhanceAction.NavigateBack -> navigator.pop()
                                        AgentSystemEnhanceAction.RequestRoot -> io.gatta.core.agent.device.RootAccess.request(context)
                                        AgentSystemEnhanceAction.RefreshRoot -> io.gatta.core.agent.device.RootAccess.refresh(context)
                                    }
                                },
                            )
                            AppRoute.PcControlSettings -> PcControlSettingsScreen(onBack = { navigator.pop() })
                            AppRoute.EigenFlux -> io.gatta.core.ui.screens.eigenflux.EigenFluxScreen(
                                onBack = { navigator.pop() },
                                onOpenMessages = { navigator.push(AppRoute.EigenFluxMessages()) },
                                onReplyToFeed = { item ->
                                    navigator.push(
                                        AppRoute.EigenFluxMessages(
                                            replyItemId = item.itemId,
                                            replyAgentId = item.authorAgentId,
                                            replyName = item.authorName,
                                            replyShortId = item.authorShortId,
                                        ),
                                    )
                                },
                            )
                            is AppRoute.EigenFluxMessages -> io.gatta.core.ui.screens.eigenflux.EigenFluxMessagesScreen(
                                onBack = { navigator.pop() },
                                initialReplyItemId = route.replyItemId,
                                initialReplyAgentId = route.replyAgentId,
                                initialReplyName = route.replyName,
                                initialReplyShortId = route.replyShortId,
                            )
                            AppRoute.Settings -> {
                                var showKnowledge by remember { mutableStateOf(false) }
                                BackHandler(enabled = showKnowledge) { showKnowledge = false }
                                Box(modifier = Modifier.fillMaxSize()) {
                                    SettingsScreen(
                                        context = context,
                                        onNavigate = { destination ->
                                            if (destination is AppRoute.Browser) {
                                                val key = conversationPaneState.selectedConversationId ?: destination.sessionKey
                                                context.startActivity(AgentBrowserActivity.createIntent(context, key))
                                            } else if (destination is AppRoute.Knowledge) {
                                                showKnowledge = true
                                            } else {
                                                navigator.push(destination)
                                            }
                                        },
                                        onBack = { navigator.pop() },
                                        listState = settingsListState,
                                    )
                                    if (showKnowledge) {
                                        KnowledgeScreen(
                                            onBack = { showKnowledge = false },
                                            onUseInChat = { entry ->
                                                showKnowledge = false
                                                val prompt = buildString {
                                                    append(AppStrings.get(R.string.nsa_003)).append(entry.title).append(AppStrings.get(R.string.nsa_004))
                                                    append(entry.body.take(4000))
                                                    append(AppStrings.get(R.string.nsa_005))
                                                }
                                                agentState.prefillInput(prompt)
                                                agentState.sendCurrentMessage(prompt)
                                            },
                                            onOrganize = { prompt ->
                                                showKnowledge = false
                                                agentState.prefillInput(prompt)
                                                agentState.sendCurrentMessage(prompt)
                                            },
                                        )
                                    }
                                }
                            }
                            AppRoute.WebToolsSettings -> LaunchedEffect(Unit) { navigator.pop() }
                            else -> Box(
                                modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(targetSection.iconRes),
                                        contentDescription = null,
                                        tint = palette.textMuted,
                                        modifier = Modifier.size(44.dp),
                                    )
                                    Text(
                                        text = stringResource(targetSection.placeholderRes),
                                        style = MiuixTheme.textStyles.body2,
                                        color = palette.textSecondary,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                    }
                }

            }

            ChatHomeDrawer(
                visible = showHomeDrawer,
                conversations = conversationPaneState.conversations,
                selectedConversationId = conversationPaneState.selectedConversationId,
                modelName = agentState.modelPickerState.selectedModel?.displayName
                    ?: stringResource(R.string.skeleton_no_model),
                currentNav = when (selected) {
                    SkeletonSection.CHAT -> ChatDrawerNav.CHAT
                    SkeletonSection.WORK -> ChatDrawerNav.WORK
                    SkeletonSection.ABILITY -> ChatDrawerNav.ABILITY
                    SkeletonSection.MEMORY -> ChatDrawerNav.MEMORY
                    SkeletonSection.ME -> ChatDrawerNav.ME
                },
                onDismiss = { showHomeDrawer = false },
                onNewConversation = {
                    agentState.createConversation()
                    showHomeDrawer = false
                },
                onSelectConversation = { id ->
                    agentState.selectConversation(id)
                    showHomeDrawer = false
                },
                onRenameConversation = { conversation -> renameTarget = conversation.id },
                onDeleteConversation = { conversation -> deleteTarget = conversation.id },
                onNavigate = { nav ->
                    showHomeDrawer = false
                    when (nav) {
                        ChatDrawerNav.CHAT -> navigator.popToHome()
                        ChatDrawerNav.WORK -> navigator.push(AppRoute.Terminal)
                        ChatDrawerNav.ABILITY -> navigator.push(AppRoute.Tools)
                        ChatDrawerNav.MEMORY -> navigator.push(AppRoute.Characters)
                        ChatDrawerNav.ME -> navigator.push(AppRoute.Settings)
                    }
                },
                onOpenModelProviders = {
                    showHomeDrawer = false
                    navigator.push(AppRoute.ModelProviders)
                },
                onOpenTaskCenter = {
                    showHomeDrawer = false
                    navigator.push(AppRoute.SubagentTaskCenter)
                },
                onOpenSettings = {
                    showHomeDrawer = false
                    navigator.push(AppRoute.Settings)
                },
            )
            }
            }
        }
        }
    }

    val colors = MiuixTheme.colorScheme
    if (showConversationPicker) {
        WindowDialog(
            show = true,
            cornerRadius = DialogDefaults.CornerRadius,
            title = stringResource(R.string.chat_picker_sessions),
            onDismissRequest = { showConversationPicker = false },
        ) {
            Column {
                Text(
                    text = stringResource(R.string.chat_picker_new),
                    modifier = Modifier.fillMaxWidth().clickable {
                        agentState.createConversation()
                        showConversationPicker = false
                    }.padding(vertical = 13.dp),
                    color = colors.onSurface,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = stringResource(R.string.chat_picker_model_providers),
                    modifier = Modifier.fillMaxWidth().clickable {
                        showConversationPicker = false
                        navigator.push(AppRoute.ModelProviders)
                    }.padding(vertical = 13.dp),
                    color = colors.onSurface,
                )
                Text(
                    text = stringResource(R.string.chat_picker_bg_tasks),
                    modifier = Modifier.fillMaxWidth().clickable {
                        showConversationPicker = false
                        navigator.push(AppRoute.SubagentTaskCenter)
                    }.padding(vertical = 13.dp),
                    color = colors.onSurface,
                )
                Box(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp)
                        .height(1.dp).background(colors.outline.copy(alpha = 0.2f)),
                )
                LazyColumn(modifier = Modifier.fillMaxWidth().sizeIn(maxHeight = 380.dp)) {
                    items(conversationPaneState.conversations, key = { it.id }) { conversation ->
                        val isCurrent = conversation.id == conversationPaneState.selectedConversationId
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    agentState.selectConversation(conversation.id)
                                    showConversationPicker = false
                                }
                                .padding(vertical = 11.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = conversation.title.ifBlank { conversation.preview },
                                    color = if (isCurrent) colors.primary else colors.onSurface,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                )
                                if (isCurrent) {
                                    Text(
                                        text = stringResource(R.string.chat_picker_current_session),
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = colors.onSurfaceVariantSummary,
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier.size(34.dp).clip(CircleShape)
                                    .clickable { renameTarget = conversation.id },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = stringResource(R.string.action_rename),
                                    modifier = Modifier.size(16.dp),
                                    tint = colors.onSurfaceVariantSummary,
                                )
                            }
                            Box(
                                modifier = Modifier.size(34.dp).clip(CircleShape)
                                    .clickable { deleteTarget = conversation.id },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.action_delete),
                                    modifier = Modifier.size(16.dp),
                                    tint = colors.error,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    deleteTarget?.let { id ->
        WindowDialog(
            show = true,
            cornerRadius = DialogDefaults.CornerRadius,
            title = stringResource(R.string.chat_delete_title),
            summary = stringResource(R.string.chat_delete_summary),
            onDismissRequest = { deleteTarget = null },
        ) {
            MiuixDialogActions(
                confirmText = stringResource(R.string.action_delete),
                destructive = true,
                onCancel = { deleteTarget = null },
                onConfirm = {
                    agentState.deleteConversation(id)
                    deleteTarget = null
                },
            )
        }
    }

    renameTarget?.let { id ->
        val current = conversationPaneState.conversations.firstOrNull { it.id == id }
        var draft by remember(id) {
            mutableStateOf(current?.title?.ifBlank { current.preview }.orEmpty())
        }
        WindowDialog(
            show = true,
            cornerRadius = DialogDefaults.CornerRadius,
            title = stringResource(R.string.chat_rename_title),
            onDismissRequest = { renameTarget = null },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                TextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = stringResource(R.string.chat_rename_field),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
                MiuixDialogActions(
                    confirmText = stringResource(R.string.action_save),
                    onCancel = { renameTarget = null },
                    onConfirm = {
                        if (draft.isNotBlank()) agentState.renameConversation(id, draft)
                        renameTarget = null
                    },
                )
            }
        }
    }

    messageDeleteTarget?.let { target ->
        WindowDialog(
            show = true,
            cornerRadius = DialogDefaults.CornerRadius,
            title = stringResource(R.string.conversation_delete_message_title),
            summary = if (target.laterTurnCount == 0) stringResource(R.string.conversation_delete_message_body)
            else pluralStringResource(R.plurals.conversation_delete_later_turns, target.laterTurnCount, target.laterTurnCount),
            onDismissRequest = { messageDeleteTarget = null },
        ) {
            MiuixDialogActions(
                confirmText = stringResource(R.string.action_delete),
                destructive = true,
                onCancel = { messageDeleteTarget = null },
                onConfirm = { agentState.deleteMessageTurn(target.messageId); messageDeleteTarget = null },
            )
        }
    }

    messageRegenerateTarget?.let { target ->
        WindowDialog(
            show = true,
            cornerRadius = DialogDefaults.CornerRadius,
            title = stringResource(R.string.conversation_regenerate_title),
            summary = if (target.laterTurnCount == 0) stringResource(R.string.conversation_regenerate_current_turn)
            else pluralStringResource(R.plurals.conversation_regenerate_later_turns, target.laterTurnCount, target.laterTurnCount),
            onDismissRequest = { messageRegenerateTarget = null },
        ) {
            MiuixDialogActions(
                confirmText = stringResource(R.string.action_regenerate),
                destructive = true,
                onCancel = { messageRegenerateTarget = null },
                onConfirm = { agentState.regenerateMessage(target.messageId); messageRegenerateTarget = null },
            )
        }
    }
}

@Composable
private fun ChatAtelierBackdrop() {
    val dark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    val primaryGlow = if (dark) Color(0xFF47578A).copy(alpha = 0.22f)
    else Color(0xFFB6ABE8).copy(alpha = 0.20f)
    val secondaryGlow = if (dark) Color(0xFF28334E).copy(alpha = 0.18f)
    else Color(0xFFA8BCE8).copy(alpha = 0.16f)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0C12))
            .drawBehind {
                val maxDim = maxOf(size.width, size.height)
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(primaryGlow, Color.Transparent),
                        center = Offset(size.width * 0.15f, size.height * 0.10f),
                        radius = maxDim * 0.9f,
                    ),
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(secondaryGlow, Color.Transparent),
                        center = Offset(size.width * 0.90f, size.height * 0.85f),
                        radius = maxDim * 0.7f,
                    ),
                )
            },
    )
}

private fun sectionFor(route: Any?): SkeletonSection = when (route) {
    AppRoute.Home -> SkeletonSection.CHAT
    AppRoute.Terminal, is AppRoute.Browser, AppRoute.Workspace,
    AppRoute.LinuxEnvironment, AppRoute.SharedFolders, is AppRoute.LinuxFiles -> SkeletonSection.WORK
    AppRoute.Tools, AppRoute.WebToolsSettings, AppRoute.Skills, AppRoute.Subagents,
    AppRoute.SubagentTaskCenter, is AppRoute.SubagentTaskDetail, AppRoute.McpServers,
    is AppRoute.McpServerDetail, AppRoute.Extensions, AppRoute.CapabilityHub,
    AppRoute.SystemEnhance, AppRoute.Permissions -> SkeletonSection.ABILITY
    AppRoute.Characters, is AppRoute.CharacterDetail, is AppRoute.CharacterEditor,
    AppRoute.PromptPreset, AppRoute.CharacterPersona, is AppRoute.CharacterMemory, AppRoute.Memory -> SkeletonSection.MEMORY
    AppRoute.Settings, AppRoute.AppearanceSettings, AppRoute.ReadingSettings, AppRoute.MainConversationFlowSettings,
    AppRoute.BackgroundImageSettings, AppRoute.ImageGenerationSettings,
    AppRoute.SpeechSettings, AppRoute.SpeechRecognition,
    AppRoute.SpeechSynthesis, AppRoute.SpeechOss, AppRoute.ModelProviders,
    is AppRoute.ModelProviderDetail, is AppRoute.ModelProviderNew, AppRoute.EigenFlux, is AppRoute.EigenFluxMessages,
    AppRoute.PcControlSettings, AppRoute.FrameworkManager, AppRoute.PrivilegeHub, AppRoute.DataBackup,
    AppRoute.HookScripts, AppRoute.CommunityCatalog,
    is AppRoute.CommunityCatalogProvider -> SkeletonSection.ME
    else -> SkeletonSection.CHAT
}

internal enum class SkeletonSection(
    @StringRes val titleRes: Int,
    @StringRes val placeholderRes: Int,
    val iconRes: Int,
) {
    CHAT(R.string.instrument_nav_chat, R.string.skeleton_placeholder_chat, R.drawable.ic_chat),
    WORK(R.string.instrument_nav_work, R.string.skeleton_placeholder_work, R.drawable.ic_terminal),
    ABILITY(R.string.instrument_nav_ability, R.string.skeleton_placeholder_ability, R.drawable.ic_tools),
    MEMORY(R.string.instrument_nav_memory, R.string.skeleton_placeholder_memory, R.drawable.ic_memory),
    ME(R.string.instrument_nav_me, R.string.skeleton_placeholder_me, R.drawable.ic_settings),
}
