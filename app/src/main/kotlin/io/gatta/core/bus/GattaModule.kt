package io.gatta.core.bus

import io.gatta.core.core.HookRegistrar
import io.gatta.core.core.ModuleLogger

/**
 * Gatta Core 总线上的一个可插拔模块。
 *
 * 契约只约束「怎么声明」，不约束「怎么来」：编译期注册和运行期加载
 * 都实现这个接口，总线因此不需要为来源分支。
 *
 * 实现要求：
 * - 必须是幂等的，同一目标包内重复调用 [install] 不应产生重复 Hook；
 * - 必须自行处理安装失败，向上抛出会被总线记为 FAILED，但不影响其它模块。
 */
internal interface GattaModule {

    /** 模块唯一标识，需匹配 [a-z0-9][a-z0-9._-]*。 */
    val id: String

    /** 管理界面展示名。 */
    val displayName: String

    /** 语义化版本，形如 1.0.0。 */
    val version: String

    /** 期望注入的目标包名。总线只在这些包内安装本模块。 */
    val targets: Set<String>

    /**
     * 依赖的其它模块 id。任一依赖未安装则本模块记为 SKIPPED。
     *
     * 默认无依赖，兼容最简单的模块。
     */
    val requires: Set<String>
        get() = emptySet()

    /**
     * 在指定目标进程内完成安装。
     *
     * [context] 是模块能拿到的全部能力，也是总线唯一暴露给模块的面。
     */
    fun install(context: BusContext)
}

/**
 * 总线交给单个模块的全部能力。
 *
 * 模块不直接持有 [io.github.libxposed.api.XposedModule]，只通过这里拿
 * 注册器、日志、配置和事件通道。这样模块可替换、可测试，也便于将来
 * 把安装逻辑搬到独立进程而不改模块代码。
 */
internal interface BusContext {

    /** 当前正在注入的目标包名。模块据此决定跳过哪些不适用分支。 */
    val targetPackage: String

    /**
     * 框架对象。
     *
     * 之所以暴露它：现有 14 个 Hook 组的签名都是
     * `install(XposedModule, ModuleLogger, ClassLoader)`，不交出框架对象
     * 就必须改动全部 Hook 文件。
     *
     * 折中方案：包装层拿到它即可透传给旧 Hook；新写的模块应当优先使用
     * [registrar]，避免绕过总线的去重与状态记录。
     */
    val xposedModule: io.github.libxposed.api.XposedModule

    /** 当前目标包的 ClassLoader，由框架在回调中提供。 */
    val classLoader: ClassLoader

    /**
     * Hook 注册器。复用现有 [HookRegistrar]：
     * 它已经提供去重、句柄管理和 PROTECTIVE 异常隔离，
     * 总线不重复造一层。
     */
    val registrar: HookRegistrar

    /** 已按模块 id 划分作用域的日志器。 */
    val logger: ModuleLogger

    /** 读写本模块自己的配置，不污染其它模块。 */
    val config: BusModuleConfig

    /** 向总线广播一个进程内事件。 */
    fun publish(event: BusEvent)

    /** 订阅某类事件，返回可取消的句柄。 */
    fun subscribe(type: Class<out BusEvent>, handler: (BusEvent) -> Unit): Subscription
}

/** 模块级配置读写。实现由总线提供，模块无需关心落盘方式。 */
internal interface BusModuleConfig {
    fun getString(key: String): String?
    fun getBoolean(key: String, default: Boolean): Boolean
    fun put(key: String, value: String?)
    fun put(key: String, value: Boolean)
}

/** 可取消的订阅句柄。 */
internal fun interface Subscription {
    fun cancel()
}
