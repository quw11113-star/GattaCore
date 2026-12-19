package io.gatta.core.ui.components

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateMapOf

/**
 * 目标状态：挂在 agent 身上，按会话隔离。
 *
 * 界面只负责显示「设了什么目标、推到第几步」，推进本身由 agent 自己驱动。
 * 切换对话不会串，因为 key 是会话 id。
 */
internal object AgentGoalStore {

    @Immutable
    data class Goal(
        val text: String = "",
        val active: Boolean = false,
        val rounds: Int = 0,
        val editing: Boolean = false,
        val statusText: String = "",
    ) {
        fun start(): Goal = copy(active = true, rounds = 1, editing = false)
        fun stop(): Goal = copy(active = false, statusText = "")
        fun nextRound(): Goal = copy(rounds = rounds + 1)

        companion object {
            // 只做失控兜底：正常由模型自己判断要不要继续，平时够不到这个数。
            const val MAX_ROUNDS = 30
        }
    }

    private val store = mutableStateMapOf<String, Goal>()

    fun get(conversationId: String?): Goal =
        conversationId?.let { store[it] } ?: Goal()

    fun update(conversationId: String?, transform: (Goal) -> Goal) {
        val id = conversationId ?: return
        store[id] = transform(store[id] ?: Goal())
    }

    fun clear(conversationId: String?) {
        val id = conversationId ?: return
        store.remove(id)
    }
}
