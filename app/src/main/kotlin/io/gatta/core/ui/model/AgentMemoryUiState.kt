package io.gatta.core.ui.model

import androidx.compose.runtime.Immutable
import io.gatta.core.agent.memory.MemoryLayout
import io.gatta.core.agent.memory.MemoryPrunePlan
import io.gatta.core.data.repository.AgentMemoryStore

@Immutable
internal data class AgentMemoryUiState(
    val enabled: Boolean = true,
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val draft: String = "",
    val savedContent: String = "",
    val draftBytes: Int = 0,
    val maxBytes: Int = AgentMemoryStore.MAX_FILE_BYTES,
    val coreBudgetChars: Int = 8_000,
    val notice: String? = null,
    /** 分层视图：每层几条、几个字符。null 表示还没读到。 */
    val layout: MemoryLayout? = null,
    /** 容量策略的 dry-run 计划；非 null 且 changed 时说明超限、有可淘汰条目。 */
    val prunePlan: MemoryPrunePlan? = null,
) {
    val hasUnsavedChanges: Boolean get() = draft != savedContent
    val canSave: Boolean
        get() = !isLoading && !isSaving && hasUnsavedChanges &&
            draftBytes <= maxBytes

    /** 有磁盘内容可清理时才允许点清理。 */
    val canPrune: Boolean
        get() = !isLoading && !isSaving && !hasUnsavedChanges && prunePlan?.changed == true
}
