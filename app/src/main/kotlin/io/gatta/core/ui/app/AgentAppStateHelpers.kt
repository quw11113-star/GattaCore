package io.gatta.core.ui.app

import android.content.Context
import io.gatta.core.R
import io.gatta.core.agent.device.AgentFileReferenceGateway
import io.gatta.core.agent.model.AgentFileReference
import io.gatta.core.agent.model.AgentFileReferencePolicy
import io.gatta.core.agent.model.AgentFileReferencePromptCodec
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.ui.model.PendingImageUi
import io.gatta.core.ui.model.SystemNoticeCode

internal const val AGENT_MAX_TITLE_CHARS = 24

internal fun List<PendingImageUi>.toHistoryImages(): List<AgentModelClient.ModelImage> =
    map { image ->
        AgentModelClient.ModelImage(
            reference = image.dataUrl,
            mimeType = image.mimeType,
            bytes = image.dataUrl.length,
            source = image.uri,
        )
    }

internal fun String.imageMimeType(): String =
    takeIf { startsWith("data:") }
        ?.substringAfter("data:")
        ?.substringBefore(';')
        ?.takeIf { it.startsWith("image/") }
        ?: "image/jpeg"

internal fun String.defaultConversationTitle(): String =
    lineSequence().firstOrNull().orEmpty().trim().take(AGENT_MAX_TITLE_CHARS)

internal fun defaultConversationTitle(
    request: String,
    references: List<AgentFileReference>,
): String = AgentFileReferencePolicy
    .titleSource(request, references)
    .defaultConversationTitle()

internal fun String.defaultConversationTitleFromMessage(): String {
    val parsed = AgentFileReferencePromptCodec.parse(this)
    return defaultConversationTitle(parsed.request, parsed.references)
}

internal fun systemNoticeText(context: Context, code: SystemNoticeCode): String =
    context.getString(
        when (code) {
            SystemNoticeCode.Stopped -> R.string.system_notice_stopped
            SystemNoticeCode.EmptyResult -> R.string.system_notice_empty_result
            SystemNoticeCode.ContextCompaction -> R.string.context_compaction
            SystemNoticeCode.ModelRetry -> R.string.system_notice_model_retry
            SystemNoticeCode.RuntimeFailed -> R.string.system_notice_runtime_failed
            SystemNoticeCode.Interrupted -> R.string.system_notice_interrupted
        },
    )

internal fun buildConversationMarkdownLabels(context: Context): ConversationMarkdownExporter.Labels =
    ConversationMarkdownExporter.Labels(
        user = context.getString(R.string.conversation_export_user),
        assistant = context.getString(R.string.conversation_export_assistant),
        thinking = context.getString(R.string.conversation_export_thinking),
        toolLineFormat = context.getString(R.string.conversation_export_tool_line),
        toolsLineFormat = context.getString(R.string.conversation_export_tools_line),
        argumentsFormat = context.getString(R.string.conversation_export_tool_arguments),
        resultFormat = context.getString(R.string.conversation_export_tool_result),
        imagesFormat = context.getString(R.string.conversation_export_images),
        toolStatusRunning = context.getString(R.string.tool_status_running),
        toolStatusSuccess = context.getString(R.string.tool_status_success),
        toolStatusFailed = context.getString(R.string.tool_status_failed),
        toolStatusUnknown = context.getString(R.string.tool_status_unknown),
        noticeStopped = systemNoticeText(context, SystemNoticeCode.Stopped),
        noticeEmptyResult = systemNoticeText(context, SystemNoticeCode.EmptyResult),
        noticeModelRetry = systemNoticeText(context, SystemNoticeCode.ModelRetry),
        noticeContextCompaction = systemNoticeText(context, SystemNoticeCode.ContextCompaction),
        noticeRuntimeFailed = systemNoticeText(context, SystemNoticeCode.RuntimeFailed),
        noticeInterrupted = systemNoticeText(context, SystemNoticeCode.Interrupted),
    )

internal fun fileReferenceErrorMessage(
    context: Context,
    error: AgentFileReferenceGateway.Error,
): String = when (error) {
    AgentFileReferenceGateway.Error.UnsupportedDocumentProvider ->
        context.getString(R.string.capability_import_denied)
    AgentFileReferenceGateway.Error.InvalidPath ->
        context.getString(R.string.state_ui_please_enter_a_valid_absolute_path_6afeb4)
    AgentFileReferenceGateway.Error.PathNotFound ->
        context.getString(R.string.state_ui_the_path_does_not_exist_or_is_no_longer_accessib_a9776e)
    AgentFileReferenceGateway.Error.UnsupportedFileType ->
        context.getString(R.string.state_ui_only_supports_normal_files_and_folders_4adea0)
    AgentFileReferenceGateway.Error.TypeMismatch ->
        context.getString(R.string.state_ui_the_selected_project_type_does_not_match_3a5c49)
    AgentFileReferenceGateway.Error.RootUnavailable ->
        context.getString(R.string.state_ui_root_is_not_available_and_the_path_cannot_be_ver_fc4c81)
    AgentFileReferenceGateway.Error.AccessDenied ->
        context.getString(R.string.capability_import_denied)
    AgentFileReferenceGateway.Error.ImportFailed ->
        context.getString(R.string.capability_import_failed)
    AgentFileReferenceGateway.Error.ImportTooLarge ->
        context.getString(R.string.capability_import_too_large)
    AgentFileReferenceGateway.Error.ValidationTimedOut ->
        context.getString(R.string.state_ui_path_verification_timed_out_please_try_again_703687)
}
