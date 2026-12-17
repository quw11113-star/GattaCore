package io.gatta.core.bus

import io.gatta.core.core.HookRegistrar

/**
 * 总线核心：发现、排序、安装、汇总。
 *
 * 设计约束：
 * - 不感知模块来源，只调用 [GattaModule] 接口；
 * - 单模块异常隔离在模块边界，不影响其它模块；
 * - 不持有 XposedModule，注册能力由调用方通过 [BusContext] 注入。
 */
internal class GattaCoreBus(private val contextFactory: (GattaModule, String) -> BusContext) {

    /** 拓扑排序：依赖先于被依赖者。环依赖记为 SKIPPED，不抛异常。 */
    fun order(modules: List<GattaModule>): List<GattaModule> {
        val byId = modules.associateBy { it.id }
        val ordered = mutableListOf<GattaModule>()
        val visiting = mutableSetOf<String>()
        val done = mutableSetOf<String>()

        fun visit(module: GattaModule) {
            if (module.id in done) return
            if (!visiting.add(module.id)) return // 环：中断，交由下方过滤
            module.requires.forEach { dependency ->
                byId[dependency]?.let { visit(it) }
            }
            visiting.remove(module.id)
            done.add(module.id)
            ordered.add(module)
        }

        modules.forEach { visit(it) }
        return ordered
    }

    /**
     * 在某个目标包内安装全部适用模块。
     *
     * @param isEnabled 用户开关查询；关闭的模块记为 DISABLED，不尝试安装。
     */
    fun installAll(
        targetPackage: String,
        modules: List<GattaModule>,
        isEnabled: (String) -> Boolean,
    ): BusInstallReport {
        val ordered = order(modules)
        val installedIds = mutableSetOf<String>()
        val results = mutableListOf<BusModuleResult>()

        for (module in ordered) {
            val base = BusModuleResult(
                moduleId = module.id,
                displayName = module.displayName,
                version = module.version,
                targetPackage = targetPackage,
                status = BusModuleStatus.SKIPPED,
            )
            if (targetPackage !in module.targets) {
                results += base.copy(detail = "目标包不在模块声明范围内")
                continue
            }
            if (!isEnabled(module.id)) {
                results += base.copy(status = BusModuleStatus.DISABLED, detail = "用户已关闭")
                continue
            }
            val missingDependency = module.requires.firstOrNull { it !in installedIds }
            if (missingDependency != null) {
                results += base.copy(detail = "依赖未安装: $missingDependency")
                continue
            }
            results += try {
                module.install(contextFactory(module, targetPackage))
                installedIds += module.id
                base.copy(status = BusModuleStatus.INSTALLED)
            } catch (error: Exception) {
                // 模块边界隔离：只记录，不向上传播，不阻断后续模块。
                base.copy(
                    status = BusModuleStatus.FAILED,
                    detail = "${error.javaClass.simpleName}: ${error.message.orEmpty()}",
                )
            }
        }
        return BusInstallReport(targetPackage, results)
    }
}
