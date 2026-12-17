package io.gatta.core.ui.app

/**
 * 消息删除/重新生成的目标。
 *
 * 原先定义在旧骨架 `AgentAppRoot` 文件末尾，新骨架也在用；
 * 旧骨架移除时把它挪到这里，成为两边共用的独立类型。
 */
internal data class MessageMutationTarget(
    val messageId: String,
    val laterTurnCount: Int,
)
