package io.gatta.core.probe

import io.gatta.core.core.AndroidAgentLogger
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 探针运行时。
 *
 * 三条硬约束，写在最前面：
 *
 * 1. **开销必须近乎为零。** 没有启用任何规则时（绝大多数时候），
 *    [run] 只做一次 volatile 读和一次空列表判断，随即执行原逻辑。
 *    不能因为「装了个调试工具」让整个应用变慢。
 * 2. **探针自己出错绝不连累业务。** 记录、序列化、时间统计全部包在 runCatching 里，
 *    探针抛异常就当没装过，原逻辑该成功还是成功。
 * 3. **规则改了立刻生效，不需要重启。** [setRules] 一次性替换整张表。
 */
internal object ProbeRuntime {

    private val rules = java.util.concurrent.ConcurrentHashMap<String, ProbeRule>()

    /** 是否有任何启用的规则。为 false 时 [run] 直接走原逻辑。 */
    @Volatile
    private var active = false

    private val recentHits = ArrayDeque<ProbeHit>()
    private val hitCounts = HashMap<String, Int>()

    fun setRules(list: List<ProbeRule>) {
        rules.clear()
        list.filter { it.enabled }.forEach { rules[it.targetId] = it }
        active = rules.isNotEmpty()
    }

    fun rulesOf(): List<ProbeRule> = rules.values.toList()

    fun isActive(): Boolean = active

    fun recent(): List<ProbeHit> = synchronized(recentHits) { recentHits.toList() }

    fun counts(): Map<String, Int> = synchronized(hitCounts) { hitCounts.toMap() }

    fun clearHistory() = synchronized(recentHits) {
        recentHits.clear()
        hitCounts.clear()
    }

    /**
     * 执行一次带检查点的调用。
     *
     * @param target 检查点
     * @param args 会被记录的入参；只在启用规则时才求值
     * @param block 原逻辑
     */
    inline fun <T> run(target: ProbeTarget, args: () -> Map<String, Any?>, noinline block: () -> T): T {
        if (!isActive()) return block()
        return runObserved(target, args(), block)
    }

    @PublishedApi
    internal fun <T> runObserved(target: ProbeTarget, args: Map<String, Any?>, block: () -> T): T {
        val rule = rules[target.id] ?: return block()
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val rendered = args.map { (name, value) -> name to render(value) }

        if (rule.action == ProbeAction.DELAY && rule.delayMillis > 0) {
            runCatching { Thread.sleep(rule.delayMillis) }
        }
        if (rule.action == ProbeAction.THROW) {
            val message = "探针拦截：${target.label}"
            record(target, rule, rendered, android.os.SystemClock.elapsedRealtime() - startedAt, "已拦截")
            throw ProbeAbortException(message)
        }

        val result = runCatching(block)
        val failure = result.exceptionOrNull()
        record(
            target, rule, rendered,
            android.os.SystemClock.elapsedRealtime() - startedAt,
            if (failure == null) "成功" else "失败：${failure.javaClass.simpleName}",
        )
        // 原逻辑的异常照原样抛出，探针不吞也不改写。
        return result.getOrThrow()
    }

    private fun record(
        target: ProbeTarget,
        rule: ProbeRule,
        args: List<Pair<String, String>>,
        durationMillis: Long,
        outcome: String,
    ) {
        runCatching {
            val hit = ProbeHit(
                targetId = target.id,
                label = target.label,
                action = rule.action,
                args = args,
                durationMillis = durationMillis,
                outcome = outcome,
                at = System.currentTimeMillis(),
            )
            synchronized(recentHits) {
                recentHits.addFirst(hit)
                while (recentHits.size > MAX_HITS) recentHits.removeLast()
                hitCounts[target.id] = (hitCounts[target.id] ?: 0) + 1
            }
            AndroidAgentLogger.debug {
                "probe ${target.id} action=${rule.action.name} ${durationMillis}ms $outcome"
            }
        }
    }

    /** 把任意入参压成一行可读文本；超长截断，避免一条记录吃满界面。 */
    private fun render(value: Any?): String {
        val text = when (value) {
            null -> "null"
            is String -> value
            is CharSequence -> value.toString()
            is Map<*, *> -> value.entries.joinToString(", ") { "${it.key}=${it.value}" }
            is Iterable<*> -> value.joinToString(", ") { it.toString() }
            else -> value.toString()
        }
        return if (text.length <= MAX_VALUE_CHARS) text else text.take(MAX_VALUE_CHARS) + "…"
    }

    private const val MAX_HITS = 50
    private const val MAX_VALUE_CHARS = 160

    /** 探针是否持有一个启用中的规则；供界面判断要不要高亮。 */
    fun isRuleEnabled(targetId: String): Boolean = AtomicBoolean(rules.containsKey(targetId)).get()
}
