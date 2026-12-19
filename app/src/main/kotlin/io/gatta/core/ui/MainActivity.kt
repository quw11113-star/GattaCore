package io.gatta.core.ui

import io.gatta.core.AppStrings
import io.gatta.core.R
import android.app.UiModeManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import io.gatta.core.agent.runtime.AgentRuntimeService
import io.gatta.core.agent.voice.GattaAssistantOverlayService
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.data.model.AppearanceThemeMode
import io.gatta.core.data.repository.AppearanceSettingsRepository
import io.gatta.core.data.repository.ReadingSettingsRepository
import io.gatta.core.data.model.ReadingSettings
import io.gatta.core.ui.app.AgentAppTheme
import io.gatta.core.ui.app.PredictiveBackController
import io.gatta.core.ui.app.installStartupSplash
import io.gatta.core.ui.components.InstrumentMotion
import io.gatta.core.ui.components.InstrumentSurfaceMode
import io.gatta.core.ui.components.InstrumentSurfaceStore
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var launchRequests by mutableStateOf(MainActivityLaunchRequests())
    private var appliedPredictiveBackEnabled = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AndroidAgentLogger.info("Agent UI created: task=$taskId restored=${savedInstanceState != null}")
        var contentReady = false
        installStartupSplash { contentReady }
        enableEdgeToEdge()
        launchRequests = MainActivityLaunchRequests.restore(savedInstanceState, intent)
        lifecycleScope.launch {
            val initialAppearance = AppearanceSettingsRepository.settings()
            appliedPredictiveBackEnabled = initialAppearance.predictiveBackEnabled
            setContent {
                val appearance by AppearanceSettingsRepository.settingsFlow()
                    .collectAsState(initial = initialAppearance)
                val reading by ReadingSettingsRepository.settingsFlow()
                    .collectAsState(initial = ReadingSettings())

                LaunchedEffect(appearance.themeMode) {
                    updateApplicationNightMode(appearance.themeMode)
                }

                LaunchedEffect(appearance.predictiveBackEnabled) {
                    val enabled = appearance.predictiveBackEnabled
                    if (enabled != appliedPredictiveBackEnabled &&
                        PredictiveBackController.apply(applicationInfo, enabled)
                    ) {
                        appliedPredictiveBackEnabled = enabled
                        recreateWithoutTransition()
                    }
                }

                AgentAppTheme(
                    appearance = appearance,
                    applyInterfaceScale = true,
                    onResolvedDarkModeChange = ::updateSystemBars,
                    reading = reading,
                ) {
                    val onboardingCtx = LocalContext.current
                    var onboardingDone by remember {
                        mutableStateOf(
                            io.gatta.core.ui.onboarding.InstrumentOnboardingPrefs.isCompleted(onboardingCtx),
                        )
                    }
                    AnimatedContent(
                        targetState = onboardingDone,
                        transitionSpec = {
                            fadeIn(tween(420, easing = InstrumentMotion.Emphasized)) togetherWith
                                fadeOut(tween(240, easing = InstrumentMotion.EmphasizedAccelerate))
                        },
                        label = "onboarding_root",
                    ) { isDone ->
                    if (!isDone) {
                        io.gatta.core.ui.onboarding.InstrumentPaperOnboardingScreen(
                            onFinish = { result ->
                                InstrumentSurfaceStore.set(
                                    applicationContext,
                                    if (result.darkSurface) InstrumentSurfaceMode.INK else InstrumentSurfaceMode.PAPER,
                                )
                                io.gatta.core.ui.onboarding.InstrumentOnboardingPrefs.markCompleted(
                                    context = onboardingCtx,
                                    runtimeMode = result.runtimeMode,
                                    distro = result.distro,
                                )
                                if (result.apiKey.isNotBlank() && result.baseUrl.isNotBlank()) {
                                    lifecycleScope.launch {
                                        runCatching {
                                            io.gatta.core.data.repository.ProviderRepository.init(applicationContext)
                                            val model = io.gatta.core.data.model.Model(
                                                id = "${result.providerKey}-${result.modelId}",
                                                modelId = result.modelId,
                                                displayName = result.modelId,
                                                isEnabled = true,
                                            )
                                            val provider = if (result.providerKey == "anthropic") {
                                                io.gatta.core.data.model.AnthropicProviderSetting(
                                                    id = "onboarding-anthropic",
                                                    name = AppStrings.get(R.string.ma_000),
                                                    baseUrl = result.baseUrl,
                                                    apiKey = result.apiKey,
                                                    models = listOf(model),
                                                )
                                            } else {
                                                io.gatta.core.data.model.OpenAiCompatibleProviderSetting(
                                                    id = "onboarding-${result.providerKey}",
                                                    name = AppStrings.get(R.string.ma_001, result.providerKey),
                                                    baseUrl = result.baseUrl,
                                                    apiKey = result.apiKey,
                                                    models = listOf(model),
                                                )
                                            }
                                            io.gatta.core.data.repository.ProviderRepository.addProvider(provider)
                                        }.onFailure {
                                            AndroidAgentLogger.warnThrottled("onboarding_provider_save_failed") {
                                                "Failed to persist onboarding provider"
                                            }
                                        }
                                    }
                                }
                                onboardingDone = true
                            },
                        )
                    } else {
                    // App 级状态宿主在这里统一持有：旧骨架与新骨架共用同一份 agentState。
                    // 不传 stateHost 时 AgentAppRoot 会按旧路径自取，实例同源。
                    val appStateHost = io.gatta.core.ui.app.rememberAgentAppStateHost()
                    val eggHaptics = remember {
                        io.gatta.core.easteregg.state.InfectionHaptics(this@MainActivity)
                    }
                    val eggController = remember {
                        io.gatta.core.easteregg.state.InfectionController(
                            scope = this@MainActivity.lifecycleScope,
                            haptics = eggHaptics,
                        )
                    }
                    val eggHome = appStateHost.state.homeState
                    val eggState by eggController.state.collectAsState()
                    val isEggCli = eggState.mode == io.gatta.core.easteregg.state.InfectionMode.Cli
                    val appVersionName = remember {
                        this@MainActivity.packageManager
                            .getPackageInfo(this@MainActivity.packageName, 0).versionName.orEmpty()
                    }
                    var eggDraft by remember { mutableStateOf("") }
                    val eggMessages = remember(isEggCli, eggHome.messages) {
                        if (!isEggCli) {
                            emptyList()
                        } else {
                            eggHome.messages.mapNotNull { message ->
                                when (message) {
                                    is io.gatta.core.ui.model.UserMessageUi -> {
                                        if (message.hidden) {
                                            null
                                        } else {
                                            io.gatta.core.easteregg.cli.CliChatEntry(
                                                id = message.id,
                                                timestampText = "",
                                                isUser = true,
                                                content = message.content,
                                            )
                                        }
                                    }
                                    is io.gatta.core.ui.model.AgentMessageUi -> io.gatta.core.easteregg.cli.CliChatEntry(
                                        id = message.id,
                                        timestampText = "",
                                        isUser = false,
                                        content = message.content,
                                    )
                                    else -> null
                                }
                            }
                        }
                    }
                    val eggBridge = io.gatta.core.easteregg.cli.CliHostBridge(
                        versionName = appVersionName,
                        messages = eggMessages,
                        inputText = eggDraft,
                        isAgentRunning = eggHome.isStreaming,
                        onInputChange = { eggDraft = it },
                        onSend = {
                            val text = eggDraft.trim()
                            if (text.isNotEmpty()) {
                                eggDraft = ""
                                appStateHost.state.sendCurrentMessage(text)
                            }
                        },
                        onStop = { appStateHost.state.stopCurrentRun() },
                        onToggleReducedMotion = {
                            eggController.setReducedMotion(!eggController.state.value.reducedMotion)
                        },
                    )
                    io.gatta.core.easteregg.InfectionHostContainer(
                        controller = eggController,
                        cliBridge = eggBridge,
                    ) {
                        io.gatta.core.ui.skeleton.NextSkeletonApp(
                            stateHost = appStateHost,
                            launchRequests = launchRequests,
                            onLaunchRequestsChange = { updated, assistantOpened ->
                                launchRequests = updated
                                intent?.action = null
                                if (assistantOpened == true) {
                                    GattaAssistantOverlayService.notifyHandoffReady(this@MainActivity)
                                }
                            },
                            onExit = {},
                        )
                    }
                    }
                    }
                }
            }
            contentReady = true
        }
    }

    override fun onStart() {
        super.onStart()
        startedInstances.add(this)
        isInForeground = true
        AgentRuntimeService.onGattaUiVisibilityChanged()
    }

    override fun onStop() {
        startedInstances.remove(this)
        isInForeground = startedInstances.isNotEmpty() || isChangingConfigurations
        AgentRuntimeService.onGattaUiVisibilityChanged()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val fromLauncher = intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)
        AndroidAgentLogger.info("Agent UI new intent: task=$taskId launcher=$fromLauncher")
        setIntent(intent)
        launchRequests = launchRequests.accept(intent)
    }

    override fun onDestroy() {
        startedInstances.remove(this)
        isInForeground = startedInstances.isNotEmpty() || isChangingConfigurations
        AndroidAgentLogger.info(
            "Agent UI destroyed: task=$taskId changing_configuration=$isChangingConfigurations finishing=$isFinishing",
        )
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        launchRequests.saveTo(outState)
        super.onSaveInstanceState(outState)
    }

    private fun updateApplicationNightMode(themeMode: AppearanceThemeMode) {
        val mode = when (themeMode) {
            AppearanceThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
            AppearanceThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
            // 应用级 AUTO 清除夜间模式覆盖，恢复跟随系统。
            AppearanceThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
        }
        getSystemService(UiModeManager::class.java).setApplicationNightMode(mode)
    }

    private fun updateSystemBars(isDark: Boolean) {
        val style = if (isDark) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(
                scrim = android.graphics.Color.TRANSPARENT,
                darkScrim = android.graphics.Color.TRANSPARENT,
            )
        }
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
        window.decorView.post {
            WindowInsetsControllerCompat(window, window.decorView).apply {
                isAppearanceLightStatusBars = !isDark
                isAppearanceLightNavigationBars = !isDark
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun recreateWithoutTransition() {
        overridePendingTransition(0, 0)
        recreate()
        overridePendingTransition(0, 0)
    }

    companion object {
        private val startedInstances = Collections.newSetFromMap(IdentityHashMap<MainActivity, Boolean>())

        @Volatile
        internal var isInForeground: Boolean = false
            private set

        const val ACTION_OPEN_TERMINAL = "io.gatta.core.action.OPEN_TERMINAL"
        /** 安装/更新后自动续接：把界面拉回来，并在输入框旁显示用户填的续接提示。 */
        const val ACTION_RESUME_AFTER_INSTALL = "io.gatta.core.action.RESUME_AFTER_INSTALL"
        const val EXTRA_RESUME_TEXT = "io.gatta.core.extra.RESUME_TEXT"
        /** 运行浮层的结果卡片回到本体：App 发起的 run 带会话 ID，直接打开该会话。 */
        const val ACTION_OPEN_CONVERSATION_ID = "io.gatta.core.action.OPEN_CONVERSATION_ID"
        const val EXTRA_CONVERSATION_ID = "io.gatta.core.extra.CONVERSATION_ID"
        /** 系统助手等外部入口发起的 run 按来源与会话键归档，回到本体时打开对应的归档会话。 */
        const val ACTION_OPEN_ARCHIVED_CONVERSATION = "io.gatta.core.action.OPEN_ARCHIVED_CONVERSATION"
        const val EXTRA_HANDOFF_SOURCE = "io.gatta.core.extra.HANDOFF_SOURCE"
        const val EXTRA_CONVERSATION_KEY = "io.gatta.core.extra.CONVERSATION_KEY"
    }
}
