package io.gatta.core

import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import io.gatta.core.config.Prefs
import io.gatta.core.bus.BusEvent
import io.gatta.core.bus.BusEventHub
import io.gatta.core.bus.BusModuleStatus
import io.gatta.core.bus.GattaCoreBus
import io.gatta.core.bus.GattaModule
import io.gatta.core.bus.ConfigStore
import io.gatta.core.bus.DefaultBusContext
import io.gatta.core.bus.modules.SystemServerModule
import io.gatta.core.core.HookInstallation
import io.gatta.core.core.ModuleConfig
import io.gatta.core.core.ModuleLogger
import io.gatta.core.core.safeLogType
import io.gatta.core.hook.aimemory.ColorOsMemoryHooks
import io.gatta.core.hook.breeno.BreenoHooks
import io.gatta.core.hook.colordirect.ColorDirectHooks
import io.gatta.core.hook.google.GoogleAppHooks
import io.gatta.core.hook.google.GoogleEligibilityHooks
import io.gatta.core.hook.hyperos.HyperOsLauncherHooks
import io.gatta.core.hook.hyperos.HyperOsScreenSearchHooks
import io.gatta.core.hook.system.SystemServerHooks
import io.gatta.core.hook.system.SystemUiHooks
import io.gatta.core.hook.xiaoai.XiaoAiHooks

class ModuleMain : XposedModule() {

    private val logger = ModuleLogger(this)
    private var currentProcessName: String? = null
    // 当前未启用热重载；保留句柄用于未来显式 unhook/replace，而不是维持 Hook 生效。
    private val hookHandles = mutableListOf<HookHandle>()

    /**
     * 总线实例。与旧分支并行存在，不替换任何现有安装路径。
     *
     * 阶段目标：先让总线跑通并由框架侧记录状态；确认稳定后，
     * 再逐个把旧分支迁进来。任何一步出问题都退回旧路径即可。
     */
    private val busEventHub = BusEventHub()
    private val bus = GattaCoreBus { targetModule: GattaModule, target: String ->
        DefaultBusContext(
            targetPackage = target,
            logger = logger,
            xposedModule = this,
            classLoader = busClassLoader ?: javaClass.classLoader ?: ClassLoader.getSystemClassLoader(),
            registrarProvider = { moduleId ->
                io.gatta.core.core.HookRegistrar(this, logger, moduleId)
            },
            eventHub = busEventHub,
            configStore = busConfigStore,
            moduleId = targetModule.id,
        )
    }
    /** 当前回调携带的 ClassLoader；总线上下文需要它来加载目标包内类。 */
    private var busClassLoader: ClassLoader? = null
    /**
     * 总线配置存储。骨架阶段全部返回默认值，不落盘：
     * 落盘格式与 RemotePreferences 的桥接放到管理界面阶段一起做，
     * 免得先定死一个将来要改的格式。
     */
    private val busConfigStore = object : ConfigStore {
        override fun getString(moduleId: String, key: String): String? = null
        override fun getBoolean(moduleId: String, key: String, default: Boolean): Boolean = default
        override fun put(moduleId: String, key: String, value: String?) = Unit
        override fun put(moduleId: String, key: String, value: Boolean) = Unit
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        currentProcessName = param.processName
        if (!shouldKeepLifecycleCallbacks(param)) {
            detach()
            return
        }
        // 缓存框架提供的只读 remote preferences，供所有 hook 拦截回调即时读取。
        // getRemotePreferences 是 XposedInterface 的方法，XposedModule 继承自其 Wrapper 可直接调用。
        // 调用失败时保留历史默认行为，但必须留下可诊断日志，不能伪装成配置同步正常。
        val fromFramework = try {
            getRemotePreferences(Prefs.GROUP)
        } catch (exception: Exception) {
            logger.warn("RemotePreferences 不可用，将使用兼容默认值: ${exception.safeLogType()}")
            null
        }
        // LSPosed 2.2.1 (7912) 不推送 service binder，getRemotePreferences 返回空 map 而非抛错。
        // 空 map 会让所有开关静默退回默认值，所以这里必须换成文件通道再读一次。
        val remotePreferences = if (fromFramework == null || fromFramework.all.isEmpty()) {
            val legacy = Prefs.openLegacyRemote { detail -> logger.warn("XSharedPreferences 读取失败: $detail") }
            if (legacy != null && legacy.all.isNotEmpty()) {
                logger.info("开关配置改走 XSharedPreferences，读取 ${legacy.all.size} 项")
                legacy
            } else {
                logger.warn(
                    "开关配置两条通道都为空: framework=${fromFramework?.all?.size ?: -1}, " +
                        "legacy=${legacy?.all?.size ?: -1}",
                )
                fromFramework
            }
        } else {
            fromFramework
        }
        Prefs.attachRemote(remotePreferences)
        logger.debug {
            "模块已加载 process=${param.processName}, framework=$frameworkName($frameworkVersionCode), api=$apiVersion"
        }
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        // 优先走总线路径；只在总线没装上时降级旧路径，彻底避免 system_server 被 Hook 两遍。
        val busInstalled = runBusForTarget(
            SystemServerModule.SYSTEM_SERVER_TARGET,
            param.classLoader,
            listOf(SystemServerModule()),
        )
        if (!busInstalled) {
            recordInstallation(SystemServerHooks.install(this, logger, param.classLoader))
        }
    }

    /**
     * 在总线里安装指定目标包的全部适用模块。
     *
     * 与旧分支完全并行：总线失败不影响旧分支已经装好的 Hook。
     * 过程与结果都写日志，失败原因不允许被吞掉。
     */
    @Synchronized
    private fun runBusForTarget(
        targetPackage: String,
        classLoader: ClassLoader,
        modules: List<GattaModule>,
    ): Boolean {
        busClassLoader = classLoader
        try {
            val report = bus.installAll(
                targetPackage = targetPackage,
                modules = modules,
                isEnabled = { true },
            )
            logger.scoped("bus").info(report.summary())
            report.results.forEach { result ->
                val level = when (result.status) {
                    BusModuleStatus.INSTALLED -> "ok"
                    BusModuleStatus.FAILED -> "fail"
                    else -> "skip"
                }
                logger.scoped("bus").debug {
                    "module=${result.moduleId} status=$level detail=${result.detail.orEmpty()}"
                }
                val event = when (result.status) {
                    BusModuleStatus.INSTALLED -> BusEvent.ModuleInstalled(result.moduleId, targetPackage)
                    BusModuleStatus.FAILED -> BusEvent.ModuleFailed(
                        result.moduleId, targetPackage, "InstallFailed", result.detail,
                    )
                    else -> BusEvent.ModuleSkipped(
                        result.moduleId, targetPackage, result.detail.orEmpty(),
                    )
                }
                busEventHub.publish(event)
            }
            busEventHub.publish(
                BusEvent.BusReady(targetPackage, report.installedCount, report.failedCount, report.skippedCount)
            )
            return report.installedCount > 0 && report.failedCount == 0
        } catch (error: Exception) {
            // 总线自身异常绝不允许拖垮旧分支。
            logger.error("总线安装异常 target=$targetPackage", error)
            return false
        } finally {
            busClassLoader = null
        }
    }

    override fun onPackageReady(param: PackageReadyParam) {
        when (param.packageName) {
            in ModuleConfig.XIAOMI_LAUNCHER_PACKAGES -> {
                if (param.isFirstPackage && currentProcessName == param.packageName) {
                    recordInstallation(HyperOsLauncherHooks.install(this, logger, param.classLoader))
                }
            }

            ModuleConfig.SYSTEM_UI_PACKAGE -> {
                if (currentProcessName == ModuleConfig.SYSTEM_UI_PACKAGE) {
                    recordInstallation(SystemUiHooks.install(this, logger, param.classLoader))
                }
            }

            ModuleConfig.GOOGLE_PACKAGE -> {
                if (isCurrentPackageProcess(ModuleConfig.GOOGLE_PACKAGE)) {
                    recordInstallation(
                        HookInstallation.combine(
                            group = "Google",
                            installations = listOf(
                                GoogleEligibilityHooks.install(this, logger, param.classLoader),
                                GoogleAppHooks.install(this, logger, param.classLoader)
                            )
                        )
                    )
                }
            }

            ModuleConfig.COLOR_DIRECT_PACKAGE -> {
                if (isCurrentPackageProcess(ModuleConfig.COLOR_DIRECT_PACKAGE)) {
                    recordInstallation(
                        ColorDirectHooks.install(this, logger, param.classLoader, param.applicationInfo)
                    )
                }
            }

            ModuleConfig.BREENO_PACKAGE -> {
                if (isCurrentPackageProcess(ModuleConfig.BREENO_PACKAGE)) {
                    recordInstallation(
                        BreenoHooks.install(this, logger, param.classLoader, param.applicationInfo)
                    )
                }
            }

            ModuleConfig.COLOROS_MEMORY_PACKAGE -> {
                if (currentProcessName == ModuleConfig.COLOROS_MEMORY_PACKAGE) {
                    recordInstallation(
                        ColorOsMemoryHooks.install(this, logger, param.classLoader, param.applicationInfo)
                    )
                }
            }

            ModuleConfig.XIAOAI_PACKAGE -> {
                if (isCurrentPackageProcess(ModuleConfig.XIAOAI_PACKAGE)) {
                    recordInstallation(HyperOsScreenSearchHooks.install(this, logger, param.classLoader))
                }
                if (isCurrentXiaoAiProcess()) {
                    recordInstallation(
                        XiaoAiHooks.install(
                            module = this,
                            rootLogger = logger,
                            classLoader = param.classLoader,
                        )
                    )
                }
            }
        }
    }

    private fun recordInstallation(installation: HookInstallation) {
        hookHandles += installation.handles
        logger.scoped(installation.report.group).info(installation.report.summary())
    }

    private fun isCurrentPackageProcess(packageName: String): Boolean {
        val processName = currentProcessName ?: return false
        return isPackageProcess(processName, packageName)
    }

    private fun shouldKeepLifecycleCallbacks(param: ModuleLoadedParam): Boolean {
        if (param.isSystemServer) return true
        val processName = param.processName
        return processName in ModuleConfig.XIAOMI_LAUNCHER_PACKAGES ||
            processName == ModuleConfig.SYSTEM_UI_PACKAGE ||
            isPackageProcess(processName, ModuleConfig.GOOGLE_PACKAGE) ||
            isPackageProcess(processName, ModuleConfig.COLOR_DIRECT_PACKAGE) ||
            isPackageProcess(processName, ModuleConfig.BREENO_PACKAGE) ||
            processName == ModuleConfig.COLOROS_MEMORY_PACKAGE ||
            isPackageProcess(processName, ModuleConfig.XIAOAI_PACKAGE)
    }

    private fun isCurrentXiaoAiProcess(): Boolean {
        val processName = currentProcessName ?: return false
        return processName == ModuleConfig.XIAOAI_PACKAGE ||
            processName == ModuleConfig.XIAOAI_CORE_PROCESS
    }

    private fun isPackageProcess(processName: String, packageName: String): Boolean =
        processName == packageName || processName.startsWith("$packageName:")
}
