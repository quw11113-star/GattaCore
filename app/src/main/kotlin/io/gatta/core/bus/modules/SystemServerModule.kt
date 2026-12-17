package io.gatta.core.bus.modules

import io.gatta.core.bus.BusContext
import io.gatta.core.bus.GattaModule
import io.gatta.core.core.ModuleConfig
import io.gatta.core.hook.system.SystemServerHooks

/**
 * system_server 的试跑模块。
 *
 * 只做一件事：把现有 [SystemServerHooks] 包装成总线模块，
 * 内部逻辑一行不改。它的存在是为了验证总线链路完整：
 * 发现 → 排序 → 进入 install → 状态回报。
 *
 * 注意：system_server 走的是 SystemServerStarting 回调，
 * 与 PackageReady 路径不同，因此 [targets] 里放的是特殊标记
 * [SYSTEM_SERVER_TARGET]，由接线层识别。
 */
internal class SystemServerModule : GattaModule {

    override val id: String = "system.server"

    override val displayName: String = "系统服务 Hook"

    override val version: String = "1.0.0"

    override val targets: Set<String> = setOf(SYSTEM_SERVER_TARGET)

    override fun install(context: BusContext) {
        val installation = SystemServerHooks.install(
            module = context.xposedModule,
            logger = context.logger.scoped(id),
            classLoader = context.classLoader,
        )
        val report = installation.report
        if (report.failedCount > 0) {
            // 有失败项就抛出去，让总线记 FAILED；已安装的句柄仍由框架持有。
            val failed = report.entries
                .filter { it.status == io.gatta.core.core.HookInstallStatus.FAILED }
                .joinToString { it.description }
            error("${report.summary()} $failed")
        }
        context.logger.info(report.summary())
    }

    companion object {
        /** system_server 在 PackageReady 回调中不存在包名，用这个稳定标记。 */
        const val SYSTEM_SERVER_TARGET = "android"
    }
}
