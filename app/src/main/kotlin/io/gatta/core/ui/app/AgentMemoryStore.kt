package io.gatta.core.ui.app

import io.gatta.core.AppStrings
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.gatta.core.R
import io.gatta.core.agent.memory.AgentMemoryBudget
import io.gatta.core.agent.memory.AgentMemoryContextBuilder
import io.gatta.core.agent.memory.AgentMemoryLayers
import io.gatta.core.agent.memory.MemoryBudgetPolicy
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.core.safeLogType
import io.gatta.core.data.repository.AgentMemoryRepository
import io.gatta.core.data.repository.RuntimeConfigRepository
import io.gatta.core.ui.model.AgentMemoryUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 记忆页的读取、编辑与保存状态；与会话和 Agent run 无共享状态。 */
internal class AgentMemoryStore(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext

    var memoryState by mutableStateOf(AgentMemoryUiState())
        private set

    fun refreshMemory() {
        memoryState = memoryState.copy(isLoading = true, notice = null)
        scope.launch(Dispatchers.IO) {
            runCatching {
                val snapshot = AgentMemoryRepository.snapshot()
                val enabled = AgentMemoryRepository.isEnabled()
                val contextWindow = RuntimeConfigRepository.currentRuntimeConfig()?.contextWindow
                // 分层与淘汰计划一次算完：两者都只读，且都基于同一份内容。
                val layout = AgentMemoryLayers.parse(snapshot.content)
                val plan = AgentMemoryBudget.plan(snapshot.content, MemoryBudgetPolicy())
                LoadedMemory(
                    snapshot = snapshot,
                    enabled = enabled,
                    coreBudget = AgentMemoryContextBuilder.coreBudgetChars(contextWindow),
                    layout = layout,
                    prunePlan = plan,
                )
            }.fold(
                onSuccess = { loaded ->
                    withContext(Dispatchers.Main) {
                        memoryState = AgentMemoryUiState(
                            enabled = loaded.enabled,
                            isLoading = false,
                            draft = loaded.snapshot.content,
                            savedContent = loaded.snapshot.content,
                            draftBytes = loaded.snapshot.byteSize,
                            coreBudgetChars = loaded.coreBudget,
                            layout = loaded.layout,
                            prunePlan = loaded.prunePlan,
                        )
                    }
                },
                onFailure = { throwable ->
                    AndroidAgentLogger.warnThrottled("agent_memory_ui_load_failed") {
                        "Agent memory UI load failed: type=${throwable.safeLogType()}"
                    }
                    withContext(Dispatchers.Main) {
                        memoryState = memoryState.copy(
                            isLoading = false,
                            notice = appContext.getString(R.string.state_ui_failed_to_read_memory_please_try_again_later_caeaa6),
                        )
                    }
                },
            )
        }
    }

    fun updateMemoryDraft(content: String) {
        memoryState = memoryState.copy(
            draft = content,
            draftBytes = content.toByteArray(Charsets.UTF_8).size,
            notice = null,
        )
    }

    fun setMemoryEnabled(enabled: Boolean) {
        scope.launch(Dispatchers.IO) {
            runCatching { AgentMemoryRepository.setEnabled(enabled) }
                .fold(
                    onSuccess = {
                        withContext(Dispatchers.Main) {
                            memoryState = memoryState.copy(enabled = enabled, notice = null)
                        }
                    },
                    onFailure = { throwable ->
                        AndroidAgentLogger.warnThrottled("agent_memory_toggle_failed") {
                            "Agent memory setting update failed: type=${throwable.safeLogType()}"
                        }
                        withContext(Dispatchers.Main) {
                            memoryState = memoryState.copy(notice = appContext.getString(R.string.state_ui_memory_switch_failed_to_save_83b5d6))
                        }
                    },
                )
        }
    }

    fun saveMemory() {
        if (!memoryState.canSave) return
        val target = memoryState.draft
        memoryState = memoryState.copy(isSaving = true, notice = null)
        scope.launch(Dispatchers.IO) {
            runCatching { AgentMemoryRepository.replaceAll(target) }
                .fold(
                    onSuccess = { snapshot ->
                        withContext(Dispatchers.Main) {
                            memoryState = memoryState.copy(
                                isSaving = false,
                                savedContent = snapshot.content,
                                draft = if (memoryState.draft == target) {
                                    snapshot.content
                                } else {
                                    memoryState.draft
                                },
                                draftBytes = memoryState.draft.toByteArray(Charsets.UTF_8).size,
                                // 内容变了，分层与淘汰计划必须跟着重算，否则界面显示的是旧数字。
                                layout = AgentMemoryLayers.parse(snapshot.content),
                                prunePlan = AgentMemoryBudget.plan(snapshot.content, MemoryBudgetPolicy()),
                                notice = appContext.getString(R.string.state_ui_memory_saved_a2c61c),
                            )
                        }
                    },
                    onFailure = { throwable ->
                        AndroidAgentLogger.warnThrottled("agent_memory_ui_save_failed") {
                            "Agent memory UI save failed: type=${throwable.safeLogType()}"
                        }
                        withContext(Dispatchers.Main) {
                            memoryState = memoryState.copy(
                                isSaving = false,
                                notice = throwable.message ?: appContext.getString(R.string.state_ui_memory_save_failed_1f501e),
                            )
                        }
                    },
                )
        }
    }

    fun clearMemory() {
        if (memoryState.isSaving) return
        memoryState = memoryState.copy(isSaving = true, notice = null)
        scope.launch(Dispatchers.IO) {
            runCatching { AgentMemoryRepository.replaceAll("") }
                .fold(
                    onSuccess = {
                        withContext(Dispatchers.Main) {
                            memoryState = memoryState.copy(
                                isSaving = false,
                                draft = "",
                                savedContent = "",
                                draftBytes = 0,
                                layout = AgentMemoryLayers.parse(""),
                                prunePlan = AgentMemoryBudget.plan("", MemoryBudgetPolicy()),
                                notice = appContext.getString(R.string.state_ui_memory_cleared_b415bb),
                            )
                        }
                    },
                    onFailure = { throwable ->
                        AndroidAgentLogger.warnThrottled("agent_memory_ui_clear_failed") {
                            "Agent memory UI clear failed: type=${throwable.safeLogType()}"
                        }
                        withContext(Dispatchers.Main) {
                            memoryState = memoryState.copy(
                                isSaving = false,
                                notice = throwable.message ?: appContext.getString(R.string.state_ui_memory_clearing_failed_7f0aba),
                            )
                        }
                    },
                )
        }
    }

    fun dismissMemoryNotice() {
        memoryState = memoryState.copy(notice = null)
    }

    /**
     * 执行容量策略淘汰。
     *
     * 有未保存修改时挡住 —— 否则会拿旧草稿的 revision 去删磁盘。
     * 落盘走 AgentMemoryRepository.prune(dryRun = false)，它自带 revision 校验，
     * 并发改动只返回 Conflict，不会覆盖别人刚写的内容。
     */
    fun pruneMemory() {
        if (!memoryState.canPrune) return
        val before = memoryState.prunePlan
        memoryState = memoryState.copy(isSaving = true, notice = null)
        scope.launch(Dispatchers.IO) {
            runCatching {
                AgentMemoryRepository.prune(MemoryBudgetPolicy(), dryRun = false)
            }.fold(
                onSuccess = { result ->
                    withContext(Dispatchers.Main) {
                        val snapshot = result.snapshot
                        memoryState = memoryState.copy(
                            isSaving = false,
                            draft = snapshot.content,
                            savedContent = snapshot.content,
                            draftBytes = snapshot.byteSize,
                            layout = AgentMemoryLayers.parse(snapshot.content),
                            prunePlan = AgentMemoryBudget.plan(snapshot.content, MemoryBudgetPolicy()),
                            notice = when {
                                result.applied -> AppStrings.get(R.string.ams2_000, before?.steps?.size ?: 0) +
                                    AppStrings.get(R.string.ams2_001, snapshot.content.length)
                                else -> AppStrings.get(R.string.ams2_002)
                            },
                        )
                    }
                },
                onFailure = { throwable ->
                    AndroidAgentLogger.warnThrottled("agent_memory_ui_prune_failed") {
                        "Agent memory UI prune failed: type=${throwable.safeLogType()}"
                    }
                    withContext(Dispatchers.Main) {
                        memoryState = memoryState.copy(
                            isSaving = false,
                            notice = throwable.message
                                ?: appContext.getString(R.string.state_ui_memory_save_failed_1f501e),
                        )
                    }
                },
            )
        }
    }

    private data class LoadedMemory(
        val snapshot: io.gatta.core.data.repository.AgentMemorySnapshot,
        val enabled: Boolean,
        val coreBudget: Int,
        val layout: io.gatta.core.agent.memory.MemoryLayout,
        val prunePlan: io.gatta.core.agent.memory.MemoryPrunePlan,
    )
}
