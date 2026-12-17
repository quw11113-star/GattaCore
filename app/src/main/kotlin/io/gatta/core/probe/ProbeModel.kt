package io.gatta.core.probe

/**
 * 自检探针的数据模型。
 *
 * 说明一件重要的事：这里**不是**在运行时改写已编译的方法（那需要 Xposed 或更高权限），
 * 而是在本应用自己的代码里预留「检查点」。组件在关键位置调用 [ProbeRuntime.run]，
 * 探针就能读到它的入参、耗时与结果，并按规则改写行为。
 *
 * 这样做换来三件事：
 * - 只影响本应用，不碰系统、不碰别的应用，也不需要重启；
 * - 规则随时开关，关掉即恢复原样，没有残留；
 * - 没有反射与字节码操作，不会因为系统版本变化而崩。
 *
 * 代价只有一个，必须说清楚：**只有显式经过检查点的代码才会被观测**。
 * 没接进来的方法看不到——这正是它安全的原因。
 */

/** 一个检查点。由组件在自己的代码里声明，界面据此展示。 */
internal data class ProbeTarget(
    /** 稳定标识，规则按它匹配。改名会让旧规则失效，因此要慎重。 */
    val id: String,
    /** 给人看的名字。 */
    val label: String,
    /** 这个检查点在哪儿、能观察到什么。 */
    val description: String,
    /** 会被记录的参数名，仅用于界面提示。 */
    val params: List<String>,
)

/** 命中一次探针后可以做的事。 */
internal enum class ProbeAction(val label: String, val hint: String) {
    /** 只记录，不改变任何行为。 */
    LOG("只记录", "记下入参、耗时与结果"),

    /** 记一笔后照常执行，但额外拉长耗时，用来观察超时与卡顿。 */
    DELAY("延迟执行", "照常执行，但先等一会儿"),

    /** 不执行原逻辑，直接抛出探针异常。 */
    THROW("抛出异常", "模拟异常路径，验证错误处理"),
}

/** 一条规则：某个检查点 + 某种动作 + 是否启用。 */
internal data class ProbeRule(
    val targetId: String,
    val action: ProbeAction,
    val enabled: Boolean,
    /** [ProbeAction.DELAY] 使用；毫秒。 */
    val delayMillis: Long = 0L,
)

/** 一次命中留下的记录。 */
internal data class ProbeHit(
    val targetId: String,
    val label: String,
    val action: ProbeAction,
    val args: List<Pair<String, String>>,
    val durationMillis: Long,
    val outcome: String,
    val at: Long,
)

/** 探针拒绝继续执行时抛出的异常。调用方按普通失败处理即可。 */
internal class ProbeAbortException(message: String) : RuntimeException(message)
