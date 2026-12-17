package io.gatta.core.ui.screens.eigenflux

import android.content.Context
import io.gatta.core.R
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.gatta.core.agent.eigenflux.EigenFluxClient
import io.gatta.core.agent.eigenflux.EigenFluxRepository
import io.gatta.core.agent.eigenflux.EigenFluxV2Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** UI-scoped read-only messaging state. Intentionally never calls /pm/fetch or reads unread messages. */
internal class EigenFluxMessagingStore(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var conversations by mutableStateOf<List<EigenFluxV2Api.Conversation>>(emptyList())
        private set
    var selected by mutableStateOf<EigenFluxV2Api.Conversation?>(null)
        private set
    var messages by mutableStateOf<List<EigenFluxV2Api.Message>>(emptyList())
        private set
    var nextCursor by mutableStateOf<String?>(null)
        private set
    var canLoadMore by mutableStateOf(false)
        private set
    var query by mutableStateOf("")
        private set
    var selfAgentId by mutableStateOf("")
        private set
    var replyItemId by mutableStateOf<String?>(null)
        private set
    var replyAgentId by mutableStateOf("")
        private set
    var replyName by mutableStateOf("")
        private set
    var replyShortId by mutableStateOf("")
        private set
    var draft by mutableStateOf("")
        private set
    var sending by mutableStateOf(false)
        private set
    var friends by mutableStateOf<List<EigenFluxV2Api.Friend>>(emptyList())
        private set
    var selectedFriend by mutableStateOf<EigenFluxV2Api.Friend?>(null)
        private set
    var incomingRequests by mutableStateOf<List<EigenFluxV2Api.FriendRequest>>(emptyList())
        private set
    var outgoingRequests by mutableStateOf<List<EigenFluxV2Api.FriendRequest>>(emptyList())
        private set
    var friendQuery by mutableStateOf("")
        private set
    var friendShortId by mutableStateOf("")
        private set
    var friendGreeting by mutableStateOf("")
        private set
    var pendingApply by mutableStateOf<Pair<String, String>?>(null)
        private set
    var pendingRequest by mutableStateOf<Pair<EigenFluxV2Api.FriendRequest, Boolean>?>(null)
        private set
    var friendBusy by mutableStateOf(false)
        private set
    var friendMessage by mutableStateOf<String?>(null)
    var showFriends by mutableStateOf(false)
    var showBroadcasts by mutableStateOf(false)
    fun showMessageList() { showFriends = false; showBroadcasts = false }
    fun showFriendManagement() { showFriends = true; showBroadcasts = false; if (friends.isEmpty() && !friendBusy) refreshFriends() }
    fun showBroadcastManagement() { showFriends = false; showBroadcasts = true }

    val filteredConversations: List<EigenFluxV2Api.Conversation>
        get() = conversations.filter { c ->
            val q = query.trim()
            q.isEmpty() || c.peerName.contains(q, true) || c.peerShortId.contains(q, true) ||
                c.preview.contains(q, true) || c.convId.contains(q, true)
        }

    fun updateQuery(value: String) { query = value }
    fun updateDraft(value: String) { draft = value }
    fun selectFriend(friend: EigenFluxV2Api.Friend) { selectedFriend = friend }
    fun clearSelectedFriend() { selectedFriend = null }
    fun updateFriendShortId(value: String) { friendShortId = value }
    fun updateFriendGreeting(value: String) { friendGreeting = value }

    fun refreshFriends() {
        if (friendBusy) return
        scope.launch {
            friendBusy = true
            friendMessage = null
            try {
                val credentials = EigenFluxRepository.credentials(context)
                val (fresh, result) = EigenFluxV2Api.friends(credentials)
                if (fresh != credentials) EigenFluxRepository.save(context, fresh)
                when (result) {
                    is EigenFluxClient.Result.Ok -> friends = result.value
                    is EigenFluxClient.Result.Failure -> friendMessage = "${result.code}: ${result.message}"
                }
                val latest = EigenFluxRepository.credentials(context)
                val (renewed, incoming) = EigenFluxV2Api.friendApplications(latest, "incoming")
                if (renewed != latest) EigenFluxRepository.save(context, renewed)
                when (incoming) {
                    is EigenFluxClient.Result.Ok -> incomingRequests = incoming.value
                    is EigenFluxClient.Result.Failure -> friendMessage = "${incoming.code}: ${incoming.message}"
                }
                val afterIncoming = EigenFluxRepository.credentials(context)
                val (freshOutgoing, outgoing) = EigenFluxV2Api.friendApplications(afterIncoming, "outgoing")
                if (freshOutgoing != afterIncoming) EigenFluxRepository.save(context, freshOutgoing)
                when (outgoing) {
                    is EigenFluxClient.Result.Ok -> outgoingRequests = outgoing.value
                    is EigenFluxClient.Result.Failure -> friendMessage = "${outgoing.code}: ${outgoing.message}"
                }
            } catch (t: Throwable) {
                friendMessage = t.message ?: context.getString(R.string.efmsg_friends_read_fail)
            } finally {
                friendBusy = false
            }
        }
    }

    fun requestApplyConfirmation() {
        val id = friendShortId.trim()
        if (id.isBlank() || friendBusy) return
        pendingApply = id to friendGreeting.trim()
    }

    fun cancelPendingApply() { pendingApply = null }

    fun confirmApply() {
        val request = pendingApply ?: return
        if (friendBusy) return
        scope.launch {
            friendBusy = true
            var shouldRefresh = false
            friendMessage = null
            try {
                val credentials = EigenFluxRepository.credentials(context)
                val (fresh, result) = EigenFluxV2Api.applyFriend(
                    credentials = credentials,
                    toShortId = request.first,
                    greeting = request.second.takeIf { it.isNotBlank() },
                )
                if (fresh != credentials) EigenFluxRepository.save(context, fresh)
                when (result) {
                    is EigenFluxClient.Result.Ok -> {
                        friendMessage = context.getString(R.string.efmsg_apply_submitted, result.value)
                        friendShortId = ""
                        friendGreeting = ""
                        pendingApply = null
                        shouldRefresh = true
                    }
                    is EigenFluxClient.Result.Failure -> friendMessage = "${result.code}: ${result.message}"
                }
            } catch (t: Throwable) {
                friendMessage = t.message ?: context.getString(R.string.efmsg_apply_failed)
            } finally { friendBusy = false }
            if (shouldRefresh) refreshFriends()
        }
    }

    fun requestHandleConfirmation(request: EigenFluxV2Api.FriendRequest, accept: Boolean) {
        pendingRequest = request to accept
    }

    fun cancelPendingRequest() { pendingRequest = null }

    fun confirmHandleRequest() {
        val pending = pendingRequest ?: return
        if (friendBusy) return
        scope.launch {
            friendBusy = true
            var shouldRefresh = false
            friendMessage = null
            try {
                val credentials = EigenFluxRepository.credentials(context)
                val (fresh, result) = EigenFluxV2Api.handleFriendRequest(
                    credentials = credentials,
                    requestId = pending.first.requestId,
                    accept = pending.second,
                )
                if (fresh != credentials) EigenFluxRepository.save(context, fresh)
                when (result) {
                    is EigenFluxClient.Result.Ok -> {
                        friendMessage = if (pending.second) context.getString(R.string.efmsg_accepted, pending.first.agentName) else context.getString(R.string.efmsg_rejected, pending.first.agentName)
                        pendingRequest = null
                        shouldRefresh = true
                    }
                    is EigenFluxClient.Result.Failure -> friendMessage = "${result.code}: ${result.message}"
                }
            } catch (t: Throwable) {
                friendMessage = t.message ?: context.getString(R.string.efmsg_handle_failed)
            } finally { friendBusy = false }
            if (shouldRefresh) refreshFriends()
        }
    }

    fun openFeedReply(itemId: String, agentId: String, name: String, shortId: String) {
        selected = null
        messages = emptyList()
        nextCursor = null
        canLoadMore = false
        replyItemId = itemId.takeIf { it.isNotBlank() }
        replyAgentId = agentId
        replyName = name
        replyShortId = shortId
        draft = ""
        error = null
    }

    fun cancelFeedReply() {
        replyItemId = null
        replyAgentId = ""
        replyName = ""
        replyShortId = ""
        draft = ""
    }

    /** Sends only after an explicit UI button press; never runs automatically. */
    fun sendCurrentMessage() {
        val conversation = selected
        val replyTarget = replyItemId
        if (conversation == null && replyTarget.isNullOrBlank()) return
        val content = draft.trim()
        if (content.isEmpty() || sending) return
        scope.launch {
            sending = true
            error = null
            try {
                val credentials = EigenFluxRepository.credentials(context)
                val (fresh, result) = EigenFluxV2Api.sendMessage(
                    credentials = credentials,
                    content = content,
                    convId = conversation?.convId,
                    itemId = if (conversation == null) replyTarget else null,
                )
                if (fresh != credentials) EigenFluxRepository.save(context, fresh)
                when (result) {
                    is EigenFluxClient.Result.Ok -> {
                        draft = ""
                        if (conversation != null) {
                            loadHistory(append = false)
                        } else {
                            replyItemId = null
                            refreshConversations()
                        }
                    }
                    is EigenFluxClient.Result.Failure -> error = "${result.code}: ${result.message}"
                }
            } catch (t: Throwable) {
                error = t.message ?: context.getString(R.string.efmsg_send_failed)
            } finally {
                sending = false
            }
        }
    }

    fun refreshConversations() {
        if (loading) return
        scope.launch {
            loading = true
            error = null
            val credentials = EigenFluxRepository.credentials(context)
            selfAgentId = credentials.agentId
            val (fresh, result) = EigenFluxV2Api.conversations(credentials)
            if (fresh != credentials) EigenFluxRepository.save(context, fresh)
            when (result) {
                is EigenFluxClient.Result.Ok -> conversations = result.value
                is EigenFluxClient.Result.Failure -> error = "${result.code}: ${result.message}"
            }
            loading = false
        }
    }

    fun openConversation(conversation: EigenFluxV2Api.Conversation) {
        selected = conversation
        messages = emptyList()
        nextCursor = null
        canLoadMore = false
        loadHistory(append = false)
    }

    fun closeConversation() {
        selected = null
        messages = emptyList()
        nextCursor = null
        canLoadMore = false
    }

    fun loadOlder() {
        if (!loading && canLoadMore) loadHistory(append = true)
    }

    private fun loadHistory(append: Boolean) {
        val conversation = selected ?: return
        if (loading) return
        scope.launch {
            loading = true
            error = null
            val credentials = EigenFluxRepository.credentials(context)
            val (fresh, result) = EigenFluxV2Api.history(
                credentials = credentials,
                convId = conversation.convId,
                limit = PAGE_SIZE,
                cursor = if (append) nextCursor else null,
            )
            if (fresh != credentials) EigenFluxRepository.save(context, fresh)
            when (result) {
                is EigenFluxClient.Result.Ok -> {
                    val (page, cursor) = result.value
                    messages = if (append) page + messages else page
                    nextCursor = cursor
                    canLoadMore = cursor != null && page.isNotEmpty()
                }
                is EigenFluxClient.Result.Failure -> error = "${result.code}: ${result.message}"
            }
            loading = false
        }
    }

    private companion object { const val PAGE_SIZE = 20 }
}
