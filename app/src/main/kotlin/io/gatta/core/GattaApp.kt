package io.gatta.core

import io.gatta.core.agent.voice.SpeechOssUpload
import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Handler
import android.os.Looper
import io.gatta.core.agent.skill.SkillRuntime
import io.gatta.core.agent.browser.BrowserSessionRegistry
import io.gatta.core.agent.device.RootAccess
import io.gatta.core.agent.subagent.SubagentTaskRuntime
import io.gatta.core.agent.shizuku.SelfShizukuController
import io.gatta.core.agent.terminal.TerminalRuntime
import io.gatta.core.config.Prefs
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.core.GattaCoreRuntime
import io.gatta.core.core.safeLogType
import io.gatta.core.data.datastore.SettingsDataStore
import io.gatta.core.data.repository.AgentMemoryRepository
import io.gatta.core.data.repository.KnowledgeRepository
import io.gatta.core.data.repository.AppearanceSettingsRepository
import io.gatta.core.data.repository.McpServerRepository
import io.gatta.core.data.repository.LinuxEnvironmentSettingsRepository
import io.gatta.core.data.repository.ProviderRepository
import io.gatta.core.ui.app.PredictiveBackController
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * 模块 UI 进程的 Application。
 *
 * 在进程启动时注册 [XposedServiceHelper] 监听器，框架会通过 XposedProvider 推送 binder，
 * 随后 UI 即可拿到 [XposedService] 写入 RemotePreferences，跨进程同步到各 hook 进程。
 *
 * UI 侧通过 [XposedService] 写入 RemotePreferences。
 */
class GattaApp : Application(), XposedServiceHelper.OnServiceListener {

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gattaCoreRuntime by lazy { GattaCoreRuntime(this) }

    interface ServiceStateListener {
        fun onServiceStateChanged(service: XposedService?)
    }

    override fun onCreate() {
        super.onCreate()
        AppStrings.init(this)
        Prefs.initLocal(this)
        // 开关配置的本地可写副本：Hook 侧用 XSharedPreferences 读同一份文件。
        Prefs.initGroup(this)
        if (!AppProcessPolicy.shouldInitializeFullRuntime(Application.getProcessName(), packageName)) {
            return
        }
        applicationScope.launch {
            runCatching {
                runtimeInstance = gattaCoreRuntime
                gattaCoreRuntime.start()
            }.onFailure { AndroidAgentLogger.warn("Gatta Core initialization failed: type=${it.javaClass.simpleName}") }
        }
        TerminalRuntime.initialize(this)
        RootAccess.initialize(this)
        // 权限画像：只读探测一次，给后续所有能力判断提供档位。
        // 放在 RootAccess 之后，因为探测会实测 su，需要授权状态先就绪。
        io.gatta.core.agent.privilege.PrivilegeProfileStore.refresh(AndroidAgentLogger)
        applicationScope.launch { TerminalRuntime.backgroundJobs(this@GattaApp).resume() }
        // 后台子任务调度器随进程起来：进程被系统冷启动（没有 Activity）时也能恢复排队任务，
        // 不会等到用户点开对话页才把队列捡起来。
        SubagentTaskRuntime.start(this)
        SettingsDataStore.init(this)
        val predictiveBackEnabled = runBlocking(Dispatchers.IO) {
            AppearanceSettingsRepository.settings().predictiveBackEnabled
        }
        PredictiveBackController.apply(applicationInfo, predictiveBackEnabled)
        AgentMemoryRepository.init(this)
        KnowledgeRepository.init(this)
        ProviderRepository.init(this)
        McpServerRepository.init(this)
        io.gatta.core.gift.GattaGifts.schedule(this)
        // 探针规则在启动时装进运行时：否则重启后要先进一次框架管理页才生效。
        io.gatta.core.probe.ProbeStore.install(this)
        // 自省总开关同样要在启动时读：关着就是关着，不能因为没打开过页面就默认开着。
        io.gatta.core.selfdrive.SelfDriveStore.install(this)
        // hook 脚本同理：启动时装进运行时，否则要先进一次页面才生效。
        io.gatta.core.hook.HookScriptRuntime.install(this)
        // 情绪状态同样要在启动时读：它跨会话累积，不能因为没打开过页面就归零。
        io.gatta.core.emotion.EmotionRuntime.install(this)
        // 桌宠开着就跟着进程起来。没有悬浮窗权限时服务会自己退出，不会崩。
        io.gatta.core.pet.PetActivityRuntime.install(this)
        if (io.gatta.core.pet.PetPrefs.isEnabled(this)) {
            applicationScope.launch { runCatching { io.gatta.core.pet.PetOverlayService.start(this@GattaApp) } }
        }
        XposedServiceHelper.registerListener(this)
        applicationScope.launch {
            try {
                SpeechOssUpload(this@GattaApp).retryPending(this@GattaApp)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                AndroidAgentLogger.warn("Gatta speech cleanup unavailable: type=${error.javaClass.simpleName}")
            }
        }
        applicationScope.launch {
            LinuxEnvironmentSettingsRepository.initialize(this@GattaApp)
            SelfShizukuController.refreshEnabled(this@GattaApp)
            runCatching {
                SkillRuntime.createIndexService(this@GattaApp).listInstalledSkills()
            }.onFailure { throwable ->
                AndroidAgentLogger.warn(
                    "Agent skill index prewarm failed: type=${throwable.safeLogType()}"
                )
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            BrowserSessionRegistry.releaseIdlePages()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        BrowserSessionRegistry.releaseIdlePages()
    }

    override fun onServiceBind(service: XposedService) {
        serviceInstance = service
        Prefs.reconcileAgentPreferences(service)
        dispatch(service)
    }

    override fun onServiceDied(service: XposedService) {
        // 只有当前持有的 service 死亡时才清空并派发 null；
        // 多 framework 场景下死掉的可能是已被替换的旧实例，无需影响 UI。
        if (serviceInstance === service) {
            serviceInstance = null
            dispatch(null)
        }
    }

    companion object {
        @Volatile
        var serviceInstance: XposedService? = null
            private set

        /**
         * 已初始化的 GattaCoreRuntime，供界面读取扩展列表。
         *
         * 未初始化时返回 null —— 调用方要处理这种情况（通常显示"尚未加载"）。
         * 界面只做读取，不要长期缓存这个引用。
         */
        @Volatile
        private var runtimeInstance: GattaCoreRuntime? = null

        val gattaCoreRuntimeOrNull: GattaCoreRuntime? get() = runtimeInstance

        private val listeners = CopyOnWriteArraySet<ServiceStateListener>()
        private val mainHandler = Handler(Looper.getMainLooper())

        fun addServiceStateListener(listener: ServiceStateListener, notifyImmediately: Boolean) {
            listeners.add(listener)
            if (notifyImmediately) {
                dispatchTo(listener, serviceInstance)
            }
        }

        fun removeServiceStateListener(listener: ServiceStateListener) {
            listeners.remove(listener)
        }

        private fun dispatch(service: XposedService?) {
            listeners.forEach { dispatchTo(it, service) }
        }

        private fun dispatchTo(listener: ServiceStateListener, service: XposedService?) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                listener.onServiceStateChanged(service)
            } else {
                mainHandler.post {
                    if (listeners.contains(listener)) {
                        listener.onServiceStateChanged(service)
                    }
                }
            }
        }
    }
}
