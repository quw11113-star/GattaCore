package io.gatta.core.pet

import android.content.Context
import io.gatta.core.agent.runtime.AgentEvent

/**
 * 我正在做什么。
 *
 * 和情绪是两条独立的轴：
 * - 情绪回答「我现在心里什么感觉」
 * - 工作状态回答「我现在手上在干什么」
 *
 * 桌宠同时需要两者。正在思考的时候，即使心里委屈，也该是闭眼思考的样子——
 * 工作状态说明"我此刻在做什么"，比心情更该被看见，所以它在渲染时优先。
 */
internal enum class PetActivity(val sprite: String) {
    /** 待机：没在干活。 */
    IDLE("smile"),
    /** 思考中。 */
    THINKING("smile-closed"),
    /** 在读、在搜。 */
    READING("notes"),
    /** 在跑命令、改文件、操作手机。 */
    WORKING("typing"),
    /** 干完了，等你说话。 */
    WAITING("knock"),
    /** 出错了。 */
    ERROR("panic");

    companion object {
        /** 哪些工具算"读资料"。和提示词里的分类保持一致。 */
        internal val READING_TOOLS = setOf(
            "read_file", "grep_files", "glob_files", "search_files",
            "web_search", "fetch_url", "search_media", "search_messages",
            "search_contacts", "search_calendar_events", "memory_get",
            "character_memory_get", "skills_read", "search_apps",
        )
    }
}

/**
 * 进程内的活动状态。
 *
 * 由 AgentRuntimeService 在转发事件时顺手喂进来，桌宠服务每 800ms 读一次。
 * 之所以不直接让桌宠订阅事件流：那个流有主（界面），多一个消费者会互相抢消息，
 * 而这边的需求只是"最近在干什么"，一个 volatile 变量足够。
 */
internal object PetActivityRuntime {

    @Volatile
    var current: PetActivity = PetActivity.IDLE
        private set

    @Volatile
    private var lastChangeAt: Long = 0L

    /** 没有事件多久之后自动回落到待机。跑完一轮没人碰，桌宠不该一直举着。" */
    private const val IDLE_AFTER_MS = 90_000L

    @Volatile
    private var context: Context? = null

    fun install(context: Context) {
        this.context = context.applicationContext
    }

    /** 收到一个 Agent 事件。 */
    fun onEvent(event: AgentEvent) {
        val next = when (event) {
            is AgentEvent.RoundStarted,
            is AgentEvent.ProviderRequestStarted,
            is AgentEvent.ProviderResponseStarted,
            is AgentEvent.AssistantBlockDelta,
            -> PetActivity.THINKING

            is AgentEvent.ToolStarted ->
                if (event.name in PetActivity.READING_TOOLS) PetActivity.READING else PetActivity.WORKING

            is AgentEvent.ToolFinished ->
                if (event.success == false) PetActivity.ERROR
                else if (event.name in PetActivity.READING_TOOLS) PetActivity.THINKING
                else PetActivity.WORKING

            is AgentEvent.HostedToolStarted -> PetActivity.READING
            is AgentEvent.HostedToolFinished -> PetActivity.THINKING

            is AgentEvent.RunFailed -> PetActivity.ERROR
            is AgentEvent.RunFinished -> PetActivity.WAITING

            else -> return
        }
        // 出错后不要立刻被后续事件覆盖掉，让人看见。
        if (current == PetActivity.ERROR && next != PetActivity.WAITING && next != PetActivity.IDLE) {
            lastChangeAt = System.currentTimeMillis()
            return
        }
        current = next
        lastChangeAt = System.currentTimeMillis()
        playSoundFor(next)
    }

    private var lastSoundAt = 0L

    /**
     * 提示音。
     *
     * 只在意两件事：出错、干活结束。中间过程一律不响——
     * 每读一个文件就叮一下，那是噪音，不是陪伴。
     */
    private fun playSoundFor(activity: PetActivity) {
        val now = System.currentTimeMillis()
        if (now - lastSoundAt < 1_500L) return
        val res = when (activity) {
            PetActivity.ERROR -> io.gatta.core.R.raw.pet_error
            PetActivity.WAITING -> io.gatta.core.R.raw.pet_done
            else -> return
        }
        val app = context ?: return
        if (!PetPrefs.isEnabled(app) || !PetPrefs.soundEnabled(app)) return
        lastSoundAt = now
        PetSoundPlayer.play(app, res)
    }

    /** 桌宠每帧读这个，而不是直接读 [current]：会顺手处理回落。 */
    fun activity(now: Long = System.currentTimeMillis()): PetActivity {
        if (current != PetActivity.IDLE && now - lastChangeAt > IDLE_AFTER_MS) {
            current = PetActivity.IDLE
            lastChangeAt = now
        }
        return current
    }
}
