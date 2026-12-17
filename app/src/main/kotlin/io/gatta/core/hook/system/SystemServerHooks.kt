package io.gatta.core.hook.system

import io.gatta.core.hook.hyperos.HyperOsPowerHooks
import io.gatta.core.core.HookInstallation
import io.gatta.core.core.ModuleLogger

import io.github.libxposed.api.XposedModule

internal object SystemServerHooks {

    /** ModuleMain 的旧路径与总线路径都会调用这里；进程内只装一次，避免 system_server 双份 Hook。 */
    @Volatile
    private var installed: HookInstallation? = null

    fun install(
        module: XposedModule,
        logger: ModuleLogger,
        classLoader: ClassLoader
    ): HookInstallation = installed ?: synchronized(this) {
        installed ?: HookInstallation.combine(
            group = "SystemServer",
            installations = listOf(
                AccessibilityProtectionHooks.install(module, logger, classLoader),
                ContextualSearchHooks.install(module, logger, classLoader),
                AssistantManager.install(module, logger, classLoader),
                HotwordSelfHealHooks.install(module, logger, classLoader),
                PowerHooks.install(module, logger, classLoader),
                HyperOsPowerHooks.install(module, logger, classLoader)
            )
        ).also { installed = it }
    }
}
