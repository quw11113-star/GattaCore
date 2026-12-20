package io.gatta.core.ui.model

import io.gatta.core.data.model.ReasoningEffort

sealed interface AgentHomeAction {
    /** 把文本预填进输入框，不发送。用于安装后自动续接等外部注入。 */
    data class PrefillInput(val text: String) : AgentHomeAction
    data object LoadEarlierMessages : AgentHomeAction
    data class HistoryViewportChanged(val atLatest: Boolean) : AgentHomeAction
    data object RetryConversationLoad : AgentHomeAction
    data object CompactContext : AgentHomeAction
    data class ReasoningEffortChanged(val effort: ReasoningEffort) : AgentHomeAction
    data class ModelSelected(val modelId: String) : AgentHomeAction
    /** 启动目标闭环：新对话尚未落盘 ID 时也会先分配会话 ID 再启动长期目标。 */
    data class StartGoal(val goalText: String) : AgentHomeAction
    /** 目标推进：内容喂给模型，但不在对话里留下用户气泡。 */
    data class AdvanceGoal(val prompt: String) : AgentHomeAction
    data class SubmitMessage(val text: String) : AgentHomeAction
    data class InterruptAndSubmitMessage(val text: String) : AgentHomeAction
    data class SteerQueuedMessage(val id: String) : AgentHomeAction
    data class RecallQueuedMessage(val id: String, val currentDraftText: String) : AgentHomeAction
    data class RemoveQueuedMessage(val id: String) : AgentHomeAction
    data object StopRun : AgentHomeAction
    data class ImageAttached(val uri: String) : AgentHomeAction
    data class RemoveImage(val id: String) : AgentHomeAction
    data class FilesAttached(val uris: List<String>) : AgentHomeAction
    data class FolderAttached(val uri: String) : AgentHomeAction
    data class FilePathAttached(val path: String) : AgentHomeAction
    data class RemoveFileReference(val id: String) : AgentHomeAction
    data class EditMessage(val id: String) : AgentHomeAction
    data object CancelMessageEdit : AgentHomeAction
    data class DeleteMessage(val id: String) : AgentHomeAction
    data class RegenerateMessage(val id: String) : AgentHomeAction
    data class SelectReplyCandidate(val id: String, val index: Int) : AgentHomeAction
    data object OpenTools : AgentHomeAction
    data object OpenSkills : AgentHomeAction
    data object OpenPermissions : AgentHomeAction
    data object OpenSystemEnhance : AgentHomeAction
    data object OpenSettings : AgentHomeAction
    data object OpenBrowser : AgentHomeAction
    data class OpenConversation(val conversationId: String) : AgentHomeAction
    data object AcceptPendingHandoff : AgentHomeAction
    data object ExpandRunTrace : AgentHomeAction
    data object DismissReplySuggestions : AgentHomeAction
}

sealed interface PermissionHealthAction {
    data class OpenItemAction(val itemId: String) : PermissionHealthAction
    data object NavigateBack : PermissionHealthAction

    /** 重新跑一次权限探针，会执行 su（可能弹授权窗），所以只能由用户点击触发。 */
    data object RefreshPrivilege : PermissionHealthAction

    /** 拉起 Shizuku 授权弹窗；未安装或 binder 未启动时无效果。 */
    data object RequestShizukuPermission : PermissionHealthAction
}

sealed interface AgentToolsAction {
    data object OpenEnhancements : AgentToolsAction
    data object OpenPermissions : AgentToolsAction
    data object NavigateBack : AgentToolsAction
    data object OpenBrowser : AgentToolsAction
}

sealed interface AgentSkillsAction {
    data object NavigateBack : AgentSkillsAction
    data class ImportZip(val uri: String) : AgentSkillsAction
    data object ConfirmZipReplacement : AgentSkillsAction
    data object CancelZipReplacement : AgentSkillsAction
    data object DismissNotice : AgentSkillsAction
    data class ToggleSkill(val skillId: String, val enabled: Boolean) : AgentSkillsAction
    data class DeleteSkill(val skillId: String) : AgentSkillsAction
    data class ReinstallBuiltin(val skillId: String) : AgentSkillsAction
}

sealed interface AgentSystemEnhanceAction {
    data object NavigateBack : AgentSystemEnhanceAction
    data object RequestRoot : AgentSystemEnhanceAction
    data object RefreshRoot : AgentSystemEnhanceAction
}

sealed interface AgentMemoryAction {
    data object NavigateBack : AgentMemoryAction
    data class ToggleEnabled(val enabled: Boolean) : AgentMemoryAction
    data class DraftChanged(val content: String) : AgentMemoryAction
    data object Save : AgentMemoryAction
    data object Clear : AgentMemoryAction
    data object DismissNotice : AgentMemoryAction

    /** 按容量策略清理可淘汰层里最旧的条目。 */
    data object Prune : AgentMemoryAction
}
