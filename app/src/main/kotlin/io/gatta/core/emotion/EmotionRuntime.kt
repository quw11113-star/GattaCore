package io.gatta.core.emotion

import android.content.Context
import io.gatta.core.core.AndroidAgentLogger

/**
 * 进程内的情绪状态。
 *
 * 一个双保险：
 * - 内存里挂一份，读它不碰磁盘（每轮对话都要读，不能每次都开文件）。
 * - 变化后异步落盘，失败只记日志——情绪存不下不该影响说话。
 *
 * 全局开关放在 SharedPreferences 里（[ENABLED]）。关掉时 [current] 恒等于中性，
 * 注入层会直接跳过，不留任何额外 token。
 */
internal object EmotionRuntime {

    private const val PREFS = "gatta_emotion"
    private const val ENABLED = "emotion_enabled"

    @Volatile
    private var cached: EmotionState = EmotionState()

    @Volatile
    private var initialized = false

    @Volatile
    private var context: Context? = null

    fun install(context: Context) {
        val app = context.applicationContext
        this.context = app
        cached = EmotionStore.load(app)
        initialized = true
    }

    fun isEnabled(): Boolean {
        val app = context ?: return false
        return runCatching {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ENABLED, true)
        }.getOrDefault(true)
    }

    fun setEnabled(enabled: Boolean) {
        val app = context ?: return
        runCatching {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(ENABLED, enabled).apply()
        }
        if (!enabled) {
            // 关掉就地归零，不留一个冷藏的情绪在后台慢慢发酵。
            cached = EmotionState(updatedAt = System.currentTimeMillis())
            persist()
        }
    }

    /** 当前状态；关着时返回中性值。 */
    fun current(): EmotionState {
        if (!initialized) return EmotionState()
        if (!isEnabled()) return EmotionState()
        return cached
    }

    /** 把经过的时间结算一次，返回新的当下状态。每轮开始前调一次。 */
    fun tick(now: Long = System.currentTimeMillis()): EmotionState {
        if (!initialized || !isEnabled()) return EmotionState()
        val next = EmotionEngine.settle(cached, now)
        if (next != cached) {
            cached = next
            persist()
        }
        return next
    }

    /** 统一入口：先结算时间，再套用一次变化。 */
    fun update(now: Long = System.currentTimeMillis(), change: (EmotionState) -> EmotionState) {
        if (!initialized || !isEnabled()) return
        val settled = EmotionEngine.settle(cached, now)
        val next = runCatching { change(settled) }.getOrElse {
            AndroidAgentLogger.warn("emotion: 更新失败 ${it.javaClass.simpleName}")
            settled
        }
        cached = next.copy(updatedAt = now)
        persist()
    }

    fun reset(now: Long = System.currentTimeMillis()) {
        cached = EmotionState(updatedAt = now)
        persist()
    }

    private fun persist() {
        val app = context ?: return
        val snapshot = cached
        runCatching { EmotionStore.save(app, snapshot) }
            .onFailure { AndroidAgentLogger.warn("emotion: 落盘异常 ${it.javaClass.simpleName}") }
    }

    fun storagePath(): String = context?.let(EmotionStore::path).orEmpty()
}
