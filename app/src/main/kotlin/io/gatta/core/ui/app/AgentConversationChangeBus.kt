package io.gatta.core.ui.app

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Process-local invalidation signal for background writers such as Gatta Gifts. */
internal object AgentConversationChangeBus {
    private val mutableChanges = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val changes = mutableChanges.asSharedFlow()

    fun notifyChanged(conversationId: String) {
        if (conversationId.isNotBlank()) mutableChanges.tryEmit(conversationId)
    }
}