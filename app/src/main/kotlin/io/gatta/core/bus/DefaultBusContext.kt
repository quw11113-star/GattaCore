package io.gatta.core.bus

import io.gatta.core.core.HookRegistrar
import io.gatta.core.core.ModuleLogger

/**
 * 总线上下文的最小实现。
 *
 * 只把 [GattaModule] 真正需要的东西交出去：注册器、日志、配置、事件。
 * 不暴露 [io.github.libxposed.api.XposedModule]，模块因此无法绕开总线
 * 直接安装 Hook，也无法凭空猜出框架对象。
 */
internal class DefaultBusContext(
    override val targetPackage: String,
    override val logger: ModuleLogger,
    override val xposedModule: io.github.libxposed.api.XposedModule,
    override val classLoader: ClassLoader,
    private val registrarProvider: (String) -> HookRegistrar,
    private val eventHub: BusEventHub,
    private val configStore: ConfigStore,
    private val moduleId: String,
) : BusContext {

    override val registrar: HookRegistrar by lazy { registrarProvider(moduleId) }

    override val config: BusModuleConfig = ModuleConfigView(configStore, moduleId)

    override fun publish(event: BusEvent) = eventHub.publish(event)

    override fun subscribe(type: Class<out BusEvent>, handler: (BusEvent) -> Unit): Subscription =
        eventHub.subscribe(type, handler)
}

/** 一个目标进程内的订阅中心。只在当前进程有效，不做跨进程。 */
internal class BusEventHub {

    private val handlers = linkedMapOf<Class<out BusEvent>, MutableList<(BusEvent) -> Unit>>()

    fun subscribe(type: Class<out BusEvent>, handler: (BusEvent) -> Unit): Subscription =
        // 订阅与发布必须共用同一把锁，否则并发订阅会破坏 handlers 的 LinkedHashMap 结构。
        synchronized(handlers) {
            val list = handlers.getOrPut(type) { mutableListOf() }
            list += handler
            Subscription { synchronized(handlers) { list.remove(handler) } }
        }

    fun publish(event: BusEvent) {
        val matched = synchronized(handlers) {
            handlers.entries
                .filter { it.key.isInstance(event) }
                .flatMap { it.value }
                .toList()
        }
        matched.forEach { handler ->
            // 单个订阅者异常不得影响其它订阅者与总线本体。
            try {
                handler(event)
            } catch (_: Exception) {
            }
        }
    }
}

/** 配置落盘接口。总线不规定存储介质，由调用方注入。 */
internal interface ConfigStore {
    fun getString(moduleId: String, key: String): String?
    fun getBoolean(moduleId: String, key: String, default: Boolean): Boolean
    fun put(moduleId: String, key: String, value: String?)
    fun put(moduleId: String, key: String, value: Boolean)
}

/** 把模块作用域拼到 key 上，避免模块之间互相覆盖。 */
private class ModuleConfigView(
    private val store: ConfigStore,
    private val moduleId: String,
) : BusModuleConfig {
    override fun getString(key: String): String? = store.getString(moduleId, key)

    override fun getBoolean(key: String, default: Boolean): Boolean =
        store.getBoolean(moduleId, key, default)

    override fun put(key: String, value: String?) = store.put(moduleId, key, value)

    override fun put(key: String, value: Boolean) = store.put(moduleId, key, value)
}
