package io.gatta.core.ui.screens.eigenflux

import io.gatta.core.R
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.gatta.core.agent.eigenflux.EigenFluxClient
import io.gatta.core.agent.eigenflux.EigenFluxRepository
import io.gatta.core.agent.eigenflux.EigenFluxV2Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Explicit-confirmation UI state for owner broadcast publication and irreversible retraction. */
internal class EigenFluxBroadcastStore(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    var loading by mutableStateOf(false); private set
    var draft by mutableStateOf(""); private set
    var summary by mutableStateOf(""); private set
    var type by mutableStateOf("info"); private set
    var draftOpen by mutableStateOf(false); private set
    var pendingPublish by mutableStateOf(false); private set
    var pendingDelete by mutableStateOf<EigenFluxClient.FeedItem?>(null); private set
    var busy by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null); private set
    var ownItems by mutableStateOf<List<EigenFluxClient.FeedItem>>(emptyList()); private set

    fun openDraft() { draftOpen = true; pendingPublish = false }
    fun editDraft(value: String) { draft = value }
    fun editSummary(value: String) { summary = value }
    fun editType(value: String) { type = value }
    fun cancelDraft() {
        draftOpen = false; pendingPublish = false; draft = ""; summary = ""; type = "info"
    }
    fun requestPublishConfirmation() { if (!busy && draft.isNotBlank()) pendingPublish = true }

    fun loadOwnItems() {
        if (loading || busy) return
        scope.launch {
            loading = true; message = null
            try {
                val before = EigenFluxRepository.credentials(context)
                if (!before.isConfigured) { message = context.getString(R.string.efbc_no_identity); return@launch }
                // Use the same known-good V2 feed page size as the main Feed (10).
                // A 30-item own-feed request can be rejected by the service's INVALID_REQUEST validation.
                val (fresh, result) = EigenFluxRepository.loadFeed(context, OWN_FEED_LIMIT)
                if (fresh != before) EigenFluxRepository.save(context, fresh)
                when (result) {
                    is EigenFluxClient.Result.Ok -> ownItems = result.value.page.items
                        .filter { it.authorAgentId == fresh.agentId && it.itemId.isNotBlank() }
                    is EigenFluxClient.Result.Failure -> message = "${result.code}: ${result.message}"
                }
            } catch (t: Throwable) { message = t.message ?: context.getString(R.string.efbc_read_own_fail) }
            finally { loading = false }
        }
    }

    fun publish() {
        if (!pendingPublish || busy) return
        val content = draft.trim(); if (content.isEmpty()) return
        scope.launch {
            busy = true; message = null
            var reloadAfterPublish = false
            try {
                val before = EigenFluxRepository.credentials(context)
                val (fresh, result) = EigenFluxV2Api.publish(
                    credentials = before, content = content, broadcastType = type,
                    summary = summary.trim().takeIf { it.isNotBlank() }, origin = "owner",
                )
                if (fresh != before) EigenFluxRepository.save(context, fresh)
                when (result) {
                    is EigenFluxClient.Result.Ok -> {
                        message = context.getString(R.string.efbc_published, result.value)
                        draftOpen = false; pendingPublish = false; draft = ""; summary = ""; type = "info"
                        reloadAfterPublish = true
                    }
                    is EigenFluxClient.Result.Failure -> message = "${result.code}: ${result.message}"
                }
            } catch (t: Throwable) { message = t.message ?: context.getString(R.string.efbc_publish_fail) }
            finally { busy = false }
            if (reloadAfterPublish) loadOwnItems()
        }
    }

    fun requestDelete(item: EigenFluxClient.FeedItem) { if (!busy && item.itemId.isNotBlank()) pendingDelete = item }
    fun cancelDelete() { pendingDelete = null }
    private companion object { const val OWN_FEED_LIMIT = 10 }

    fun delete() {
        val target = pendingDelete ?: return
        if (busy) return
        scope.launch {
            busy = true; message = null
            try {
                val before = EigenFluxRepository.credentials(context)
                val (fresh, result) = EigenFluxV2Api.deleteItem(before, target.itemId)
                if (fresh != before) EigenFluxRepository.save(context, fresh)
                when (result) {
                    is EigenFluxClient.Result.Ok -> {
                        message = context.getString(R.string.efbc_retracted, target.itemId)
                        pendingDelete = null
                        ownItems = ownItems.filterNot { it.itemId == target.itemId }
                    }
                    is EigenFluxClient.Result.Failure -> message = "${result.code}: ${result.message}"
                }
            } catch (t: Throwable) { message = t.message ?: context.getString(R.string.efbc_retract_fail) }
            finally { busy = false }
        }
    }
}
