package io.gatta.core.agent.subagent

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** 后台子智能体进入终态（完成 / 失败 / 超时）时发给主智能体协同总线的通知。 */
internal data class SubagentTerminalEvent(
    val taskId: String,
    val conversationKey: String,
    val subagentType: String,
    val title: String,
    val status: String,
    val output: String,
    val error: String,
    val files: List<SubagentArtifact>,
    val parentQuestion: SubagentParentQuestion?,
    val completedAt: Long,
)

/** 进程内子智能体终态汇报总线；由调度器发布、LongTaskOrchestrator 订阅。 */
internal object SubagentCompletionBus {
    private val mutableEvents = MutableSharedFlow<SubagentTerminalEvent>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val events: SharedFlow<SubagentTerminalEvent> = mutableEvents.asSharedFlow()

    fun publish(event: SubagentTerminalEvent) {
        mutableEvents.tryEmit(event)
    }
}
