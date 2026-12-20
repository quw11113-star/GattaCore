package io.gatta.core.ui.app

import io.gatta.core.ui.model.AgentHomeAction
import io.gatta.core.ui.navigation.AppRoute

/** Shared Home action dispatcher. Keep branch ordering and notification timing aligned with the legacy handler. */
internal object AgentHomeActionHandler {
    fun handle(
        action: AgentHomeAction,
        agentState: AgentAppState,
        requestExecutionNotifications: () -> Unit,
        pushRoute: (AppRoute) -> Unit,
        openConversationBrowser: () -> Unit,
        onDeleteMessageConfirmation: (messageId: String, laterTurnCount: Int) -> Unit,
        onRegenerateMessageConfirmation: (messageId: String, laterTurnCount: Int) -> Unit,
    ) {
        when (action) {
            is AgentHomeAction.ReasoningEffortChanged -> agentState.updateReasoningEffort(action.effort)
            AgentHomeAction.CompactContext -> agentState.compactCurrentContext()
            AgentHomeAction.LoadEarlierMessages -> agentState.loadEarlierMessages()
            is AgentHomeAction.HistoryViewportChanged -> agentState.updateHistoryViewport(action.atLatest)
            AgentHomeAction.RetryConversationLoad -> agentState.retryConversationLoad()
            is AgentHomeAction.ModelSelected -> agentState.selectModel(action.modelId)
            is AgentHomeAction.StartGoal -> { requestExecutionNotifications(); agentState.startGoalLoop(action.goalText) }
            is AgentHomeAction.AdvanceGoal -> { agentState.submitGoalAdvance(action.prompt) }
        is AgentHomeAction.SubmitMessage -> { requestExecutionNotifications(); agentState.sendCurrentMessage(action.text) }
            is AgentHomeAction.InterruptAndSubmitMessage -> { requestExecutionNotifications(); agentState.interruptAndSendCurrentMessage(action.text) }
            is AgentHomeAction.SteerQueuedMessage -> { requestExecutionNotifications(); agentState.steerQueuedMessage(action.id) }
            is AgentHomeAction.RecallQueuedMessage -> agentState.recallQueuedMessage(action.id, action.currentDraftText)
            is AgentHomeAction.PrefillInput -> agentState.prefillInput(action.text)
            is AgentHomeAction.RemoveQueuedMessage -> agentState.removeQueuedMessage(action.id)
            AgentHomeAction.StopRun -> agentState.stopCurrentRun()
            is AgentHomeAction.ImageAttached -> agentState.attachImage(action.uri)
            is AgentHomeAction.RemoveImage -> agentState.removePendingImage(action.id)
            is AgentHomeAction.FilesAttached -> agentState.attachFiles(action.uris)
            is AgentHomeAction.FolderAttached -> agentState.attachFolder(action.uri)
            is AgentHomeAction.FilePathAttached -> agentState.attachFilePath(action.path)
            is AgentHomeAction.RemoveFileReference -> agentState.removePendingFileReference(action.id)
            is AgentHomeAction.EditMessage -> agentState.beginMessageEdit(action.id)
            AgentHomeAction.CancelMessageEdit -> agentState.cancelMessageEdit()
            is AgentHomeAction.DeleteMessage -> {
                agentState.messageRevisionImpact(action.id)?.let { impact ->
                    onDeleteMessageConfirmation(action.id, impact.laterTurnCount)
                }
            }
            is AgentHomeAction.RegenerateMessage -> {
                val impact = agentState.messageRevisionImpact(action.id)
                if (agentState.homeState.roleplay != null || impact?.laterTurnCount == 0) {
                    agentState.regenerateMessage(action.id)
                } else if (impact != null) {
                    onRegenerateMessageConfirmation(action.id, impact.laterTurnCount)
                }
            }
            is AgentHomeAction.SelectReplyCandidate -> agentState.selectReplyCandidate(action.id, action.index)
            AgentHomeAction.OpenTools -> pushRoute(AppRoute.Tools)
            AgentHomeAction.OpenSkills -> pushRoute(AppRoute.Skills)
            AgentHomeAction.OpenPermissions -> pushRoute(AppRoute.Permissions)
            AgentHomeAction.OpenSystemEnhance -> pushRoute(AppRoute.SystemEnhance)
            AgentHomeAction.OpenSettings -> pushRoute(AppRoute.Settings)
            AgentHomeAction.OpenBrowser -> openConversationBrowser()
            is AgentHomeAction.OpenConversation -> agentState.selectConversation(action.conversationId)
            AgentHomeAction.AcceptPendingHandoff -> agentState.acceptPendingHandoff()
            AgentHomeAction.ExpandRunTrace -> Unit
            AgentHomeAction.DismissReplySuggestions -> agentState.dismissCurrentReplySuggestions()
        }
    }
}
