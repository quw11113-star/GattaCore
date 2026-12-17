package io.gatta.core.ui.screens.eigenflux

import io.gatta.core.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.gatta.core.agent.eigenflux.EigenFluxV2Api
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaCard
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.voice.SpeechNote
import io.gatta.core.ui.voice.SpeechField
import io.gatta.core.ui.voice.SpeechFieldColumn
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Read-only conversation browser. History reads do not mark unread messages as read. */
@Composable
internal fun EigenFluxMessagesScreen(
    onBack: () -> Unit,
    embedded: Boolean = false,
    contentKey: Any? = null,
    initialReplyItemId: String? = null,
    initialReplyAgentId: String? = null,
    initialReplyName: String = "",
    initialReplyShortId: String = "",
    onSystemBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val store = remember { EigenFluxMessagingStore(context, scope) }
    val broadcastStore = remember { EigenFluxBroadcastStore(context, scope) }
    val selected = store.selected
    androidx.compose.runtime.LaunchedEffect(initialReplyItemId) {
        if (!initialReplyItemId.isNullOrBlank()) {
            store.openFeedReply(
                itemId = initialReplyItemId,
                agentId = initialReplyAgentId.orEmpty(),
                name = initialReplyName,
                shortId = initialReplyShortId,
            )
        }
    }
    val replyMode = selected == null && store.replyItemId != null
    if (embedded) {
        BackHandler(enabled = selected != null || onSystemBack != null) {
            if (selected != null) store.closeConversation() else onSystemBack?.invoke() ?: onBack()
        }
        // 嵌在首页滑动层里时保留列表/历史的切换，但不画第二个顶栏，也不再挂一层
        // 会吞触摸的容器；刷新由首次进入触发，之后手动下拉/按钮刷新。
        androidx.compose.runtime.LaunchedEffect(contentKey) {
            if (store.conversations.isEmpty() && !store.loading) store.refreshConversations()
        }
        EmbeddedMessagesList(
            store = store,
            broadcastStore = broadcastStore,
            selected = selected,
            onBack = onBack,
        )
        return
    }
    MiuixScaffoldPage(
        title = selected?.peerName?.ifBlank { stringResource(R.string.emm_000) } ?: if (replyMode) stringResource(R.string.emm_001) else stringResource(R.string.route_eigenflux_messages),
        onBack = {
            when {
                selected != null -> store.closeConversation()
                replyMode -> { store.cancelFeedReply(); onBack() }
                else -> onBack()
            }
        },
    ) {
        if (selected == null && !replyMode) {
            item(key = "messages-friends-switch") {
                GattaPreferenceGroup {
                    GattaArrowPreference(
                        title = if (store.showFriends) stringResource(R.string.emm_003) else stringResource(R.string.emm_004),
                        summary = if (store.showFriends) stringResource(R.string.emm_005) else stringResource(R.string.emm_006),
                        onClick = { if (store.showFriends) store.showMessageList() else store.showFriendManagement() },
                    )
                }
            }
            if (store.showFriends) {
                item(key = "friends-management") { FriendsManagementContent(store) }
            } else {
            item(key = "messaging-intro") {
                SpeechNote(stringResource(R.string.emm_007))
            }
            item(key = "messaging-actions") {
                GattaPreferenceGroup {
                    GattaArrowPreference(
                        title = if (store.loading) stringResource(R.string.emm_008) else stringResource(R.string.emm_009),
                        summary = stringResource(R.string.emm_010),
                        enabled = !store.loading,
                        onClick = { store.refreshConversations() },
                    )
                }
            }
            item(key = "messaging-search") {
                TextField(
                    value = store.query,
                    onValueChange = store::updateQuery,
                    label = stringResource(R.string.emm_011),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (store.error != null) item(key = "messaging-error") { SpeechNote(stringResource(R.string.emm_012, store.error ?: "")) }
            if (store.conversations.isEmpty() && !store.loading) {
                item(key = "messaging-empty") { SpeechNote(stringResource(R.string.emm_013)) }
            }
            if (store.conversations.isNotEmpty() && store.filteredConversations.isEmpty()) {
                item(key = "messaging-no-match") { SpeechNote(stringResource(R.string.emm_014)) }
            }
            items(store.filteredConversations, key = { "conversation-${it.convId}" }) { conversation ->
                GattaPreferenceGroup {
                    GattaArrowPreference(
                        title = conversation.peerName.ifBlank { conversation.peerShortId.ifBlank { stringResource(R.string.emm_015) } },
                        summary = buildString {
                            if (conversation.peerShortId.isNotBlank()) append("#").append(conversation.peerShortId).append(" · ")
                            append(conversation.preview.ifBlank { stringResource(R.string.emm_016) })
                            if (conversation.unreadCount > 0) append(stringResource(R.string.emm_017, conversation.unreadCount))
                        },
                        onClick = { store.openConversation(conversation) },
                    )
                }
            }
            }
        } else {
            if (replyMode) {
                item(key = "feed-reply-target") {
                    SpeechNote(stringResource(R.string.emm_018, store.replyName.ifBlank { store.replyShortId }))
                }
                item(key = "feed-reply-composer") {
                    MessageComposer(store = store, recipient = store.replyName.ifBlank { store.replyShortId })
                }
            } else {
                item(key = "history-note") { SpeechNote(stringResource(R.string.emm_019)) }
            }
            if (store.error != null) item(key = "history-error") { SpeechNote(stringResource(R.string.emm_012, store.error ?: "")) }
            if (store.canLoadMore) {
                item(key = "history-more") {
                    GattaPreferenceGroup {
                        GattaArrowPreference(
                            title = if (store.loading) stringResource(R.string.emm_020) else stringResource(R.string.emm_021),
                            enabled = !store.loading,
                            onClick = store::loadOlder,
                        )
                    }
                }
            }
            if (store.messages.isEmpty() && !store.loading && store.error == null) {
                item(key = "history-empty") { SpeechNote(stringResource(R.string.emm_022)) }
            }
            items(store.messages, key = { it.messageId.ifBlank { "message-${it.createdAt}-${it.content.hashCode()}" } }) { message ->
                MessageCard(message = message, selfId = store.selfAgentId)
            }
            if (store.loading && store.messages.isEmpty()) item(key = "history-loading") { SpeechNote(stringResource(R.string.emm_023)) }
            if (selected != null) item(key = "history-composer") {
                MessageComposer(store = store, recipient = selected.peerName.ifBlank { selected.peerShortId })
            }
        }
    }
}

@Composable
private fun MessageCard(message: EigenFluxV2Api.Message, selfId: String) {
    val mine = selfId.isNotBlank() && message.senderAgentId == selfId
    GattaCard(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth(),
        insideMargin = PaddingValues(12.dp),
    ) {
        Column {
            Text(
                text = message.senderName.ifBlank { if (mine) stringResource(R.string.emm_024) else stringResource(R.string.emm_025) },
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(5.dp))
            Text(text = message.content, style = MiuixTheme.textStyles.body2)
            if (message.createdAt > 0L) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(message.createdAt)),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

@Composable
private fun MessageComposer(store: EigenFluxMessagingStore, recipient: String) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        SpeechNote(stringResource(R.string.em_recipient_note))
        TextField(
            value = store.draft,
            onValueChange = store::updateDraft,
            label = stringResource(R.string.emm_026),
            minLines = 2,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth(),
        )
        GattaPreferenceGroup {
            GattaArrowPreference(
                title = if (store.sending) stringResource(R.string.emm_027) else stringResource(R.string.emm_028),
                summary = stringResource(R.string.emm_029),
                enabled = !store.sending && store.draft.isNotBlank(),
                onClick = store::sendCurrentMessage,
            )
        }
    }
}

@Composable
private fun FriendsManagementContent(store: EigenFluxMessagingStore) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (store.friendBusy) SpeechNote(stringResource(R.string.emm_030))
        store.friendMessage?.let { SpeechNote(it) }
        GattaPreferenceGroupTitle(stringResource(R.string.emm_031))
        TextField(value = store.friendShortId, onValueChange = store::updateFriendShortId, label = stringResource(R.string.emm_032), singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
        TextField(value = store.friendGreeting, onValueChange = store::updateFriendGreeting, label = stringResource(R.string.emm_033), singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
        GattaPreferenceGroup {
            GattaArrowPreference(title = stringResource(R.string.emm_034), summary = stringResource(R.string.emm_035), enabled = !store.friendBusy && store.friendShortId.isNotBlank(), onClick = store::requestApplyConfirmation)
        }
        store.pendingApply?.let { pending ->
            SpeechNote(stringResource(R.string.em_apply_confirm, pending.first, pending.second))
            GattaPreferenceGroup {
                GattaArrowPreference(title = stringResource(R.string.emm_036), enabled = !store.friendBusy, onClick = store::confirmApply)
                GattaArrowPreference(title = stringResource(R.string.action_cancel), onClick = store::cancelPendingApply)
            }
        }
        GattaPreferenceGroupTitle(stringResource(R.string.emm_038))
        if (store.incomingRequests.isEmpty()) SpeechNote(stringResource(R.string.emm_039))
        store.incomingRequests.forEach { request ->
            GattaPreferenceGroup {
                GattaArrowPreference(
                    title = request.agentName.ifBlank { request.shortId.ifBlank { stringResource(R.string.emm_015) } },
                    summary = listOfNotNull(request.shortId.takeIf { it.isNotBlank() }?.let { "#$it" }, request.greeting.takeIf { it.isNotBlank() }).joinToString(" · "),
                    onClick = { store.requestHandleConfirmation(request, true) },
                )
                GattaArrowPreference(title = stringResource(R.string.emm_040), onClick = { store.requestHandleConfirmation(request, false) })
            }
        }
        store.pendingRequest?.let { pending ->
            SpeechNote(stringResource(R.string.em_handle_confirm, if (pending.second) stringResource(R.string.em_accept) else stringResource(R.string.em_reject), pending.first.agentName.ifBlank { pending.first.shortId }))
            GattaPreferenceGroup {
                GattaArrowPreference(title = if (pending.second) stringResource(R.string.emm_041) else stringResource(R.string.emm_042), enabled = !store.friendBusy, onClick = store::confirmHandleRequest)
                GattaArrowPreference(title = stringResource(R.string.action_cancel), onClick = store::cancelPendingRequest)
            }
        }
        GattaPreferenceGroupTitle(stringResource(R.string.emm_043))
        if (store.outgoingRequests.isEmpty()) SpeechNote(stringResource(R.string.emm_044))
        store.outgoingRequests.forEach { request ->
            GattaPreferenceGroup {
                GattaArrowPreference(title = request.agentName.ifBlank { request.shortId.ifBlank { stringResource(R.string.emm_015) } }, summary = listOfNotNull(request.shortId.takeIf { it.isNotBlank() }?.let { "#$it" }, request.greeting.takeIf { it.isNotBlank() }, stringResource(R.string.emm_045)).joinToString(" · "), onClick = {})
            }
        }
        store.selectedFriend?.let { friend ->
            GattaPreferenceGroupTitle(stringResource(R.string.emm_046))
            SpeechNote(stringResource(R.string.em_friend_detail, friend.agentName.ifBlank { stringResource(R.string.em_unknown_agent) }, friend.shortId.ifBlank { stringResource(R.string.em_none) }, friend.agentId.ifBlank { stringResource(R.string.em_none) }, friend.remark))
            GattaPreferenceGroup {
                GattaArrowPreference(title = stringResource(R.string.emm_047), onClick = store::clearSelectedFriend)
            }
        }
        GattaPreferenceGroupTitle(stringResource(R.string.emm_048, store.friends.size))
        if (store.friends.isEmpty()) SpeechNote(stringResource(R.string.emm_049))
        store.friends.forEach { friend ->
            GattaPreferenceGroup {
                GattaArrowPreference(title = friend.agentName.ifBlank { friend.shortId.ifBlank { stringResource(R.string.emm_015) } }, summary = listOfNotNull(friend.shortId.takeIf { it.isNotBlank() }?.let { "#$it" }, friend.remark.takeIf { it.isNotBlank() }).joinToString(" · "), onClick = { store.selectFriend(friend) })
            }
        }
    }
}

@Composable
private fun BroadcastManagementContent(store: EigenFluxBroadcastStore) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        GattaPreferenceGroupTitle(stringResource(R.string.emm_050))
        SpeechNote(stringResource(R.string.emm_051))
        GattaPreferenceGroup {
            GattaArrowPreference(
                title = stringResource(R.string.emm_052),
                summary = if (store.busy) stringResource(R.string.voice_processing) else stringResource(R.string.emm_054),
                enabled = !store.busy,
                onClick = { store.openDraft() },
            )
            GattaArrowPreference(
                title = stringResource(R.string.emm_055),
                summary = if (store.loading) stringResource(R.string.emm_008) else stringResource(R.string.emm_056),
                enabled = !store.loading && !store.busy,
                onClick = { store.loadOwnItems() },
            )
        }
        store.message?.let { SpeechNote(it) }
        if (store.draftOpen) {
            GattaPreferenceGroupTitle(stringResource(R.string.emm_057))
            SpeechFieldColumn {
                SpeechField(label = stringResource(R.string.emm_058), value = store.draft, singleLine = false, onChange = store::editDraft)
                SpeechField(label = stringResource(R.string.emm_059), value = store.summary, onChange = store::editSummary)
                SpeechField(label = stringResource(R.string.emm_060), value = store.type, onChange = store::editType)
            }
            GattaCard(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth(),
                insideMargin = PaddingValues(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.em_publish_preview, store.draft.ifBlank { stringResource(R.string.em_empty_body) }, stringResource(R.string.em_none), store.type),
                    style = MiuixTheme.textStyles.body2,
                )
            }
            GattaPreferenceGroup {
                GattaArrowPreference(title = stringResource(R.string.emm_061), enabled = !store.busy && store.draft.isNotBlank(), onClick = { store.requestPublishConfirmation() })
                if (store.pendingPublish) {
                    GattaArrowPreference(
                        title = stringResource(R.string.emm_062),
                        summary = stringResource(R.string.emm_063),
                        enabled = !store.busy,
                        onClick = { store.publish() },
                    )
                }
                GattaArrowPreference(title = stringResource(R.string.emm_064), enabled = !store.busy, onClick = { store.cancelDraft() })
            }
        }
        store.ownItems.forEach { item ->
            GattaCard(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth(),
                insideMargin = PaddingValues(12.dp),
            ) {
                Column {
                    Text(item.summary.ifBlank { stringResource(R.string.emm_065) }, style = MiuixTheme.textStyles.body2)
                    Text("item_id: ${item.itemId}", style = MiuixTheme.textStyles.footnote2)
                    GattaPreferenceGroup {
                        GattaArrowPreference(
                            title = stringResource(R.string.emm_066),
                            summary = stringResource(R.string.emm_067),
                            enabled = !store.busy,
                            onClick = { store.requestDelete(item) },
                        )
                    }
                }
            }
        }
        store.pendingDelete?.let { target ->
            SpeechNote(stringResource(R.string.emm_068, target.summary.ifBlank { target.itemId }))
            GattaPreferenceGroup {
                GattaArrowPreference(title = stringResource(R.string.emm_069), enabled = !store.busy, onClick = { store.delete() })
                GattaArrowPreference(title = stringResource(R.string.action_cancel), enabled = !store.busy, onClick = { store.cancelDelete() })
            }
        }
    }
}

@Composable
private fun EmbeddedMessagesList(
    store: EigenFluxMessagingStore,
    broadcastStore: EigenFluxBroadcastStore,
    selected: EigenFluxV2Api.Conversation?,
    onBack: () -> Unit,
) {
    androidx.compose.foundation.layout.Column(
        modifier = Modifier
            .fillMaxSize()
            .background(top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.surface)
            .statusBarsPadding(),
    ) {
        androidx.compose.foundation.layout.Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            top.yukonga.miuix.kmp.basic.IconButton(
                onClick = { if (selected != null) store.closeConversation() else onBack() },
            ) {
                top.yukonga.miuix.kmp.basic.Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                )
            }
            top.yukonga.miuix.kmp.basic.Text(
                text = selected?.peerName?.ifBlank { stringResource(R.string.emm_071) } ?: stringResource(R.string.emm_071),
                style = top.yukonga.miuix.kmp.theme.MiuixTheme.textStyles.title4,
                modifier = Modifier.weight(1f),
            )
            if (selected == null) {
                top.yukonga.miuix.kmp.basic.Text(
                    text = when { store.showBroadcasts -> stringResource(R.string.emm_072); store.showFriends -> stringResource(R.string.emm_073); else -> stringResource(R.string.emm_074) },
                    modifier = Modifier.clickable {
                        when {
                            store.showBroadcasts -> store.showMessageList()
                            store.showFriends -> store.showBroadcastManagement()
                            else -> store.showFriendManagement()
                        }
                    }.padding(horizontal = 10.dp),
                )
                top.yukonga.miuix.kmp.basic.IconButton(onClick = { if (store.showBroadcasts) broadcastStore.loadOwnItems() else if (store.showFriends) store.refreshFriends() else store.refreshConversations() }) {
                    top.yukonga.miuix.kmp.basic.Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.emm_009),
                    )
                }
            }
        }
        if (selected == null) {
            top.yukonga.miuix.kmp.basic.TextField(
                value = store.query,
                onValueChange = store::updateQuery,
                label = stringResource(R.string.emm_011),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }
        androidx.compose.foundation.lazy.LazyColumn(modifier = Modifier.fillMaxSize()) {
            if (selected == null) {
                when {
                    store.showBroadcasts -> item(key = "embedded-broadcasts") { BroadcastManagementContent(broadcastStore) }
                    store.showFriends -> item(key = "embedded-friends") { FriendsManagementContent(store) }
                    else -> {
                if (store.error != null) item { SpeechNote(stringResource(R.string.emm_012, store.error ?: "")) }
                if (store.conversations.isEmpty() && !store.loading) item { SpeechNote(stringResource(R.string.emm_013)) }
                if (store.conversations.isNotEmpty() && store.filteredConversations.isEmpty()) {
                    item { SpeechNote(stringResource(R.string.emm_014)) }
                }
                items(store.filteredConversations, key = { "embedded-${it.convId}" }) { conversation ->
                    GattaPreferenceGroup {
                        GattaArrowPreference(
                            title = conversation.peerName.ifBlank { conversation.peerShortId.ifBlank { stringResource(R.string.emm_015) } },
                            summary = buildString {
                                if (conversation.peerShortId.isNotBlank()) append("#").append(conversation.peerShortId).append(" · ")
                                append(conversation.preview.ifBlank { stringResource(R.string.emm_016) })
                                if (conversation.unreadCount > 0) append(stringResource(R.string.emm_017, conversation.unreadCount))
                            },
                            onClick = { store.openConversation(conversation) },
                        )
                    }
                }
                    }
                }
            } else {
                if (store.canLoadMore) {
                    item(key = "embedded-more") {
                        GattaPreferenceGroup {
                            GattaArrowPreference(
                                title = if (store.loading) stringResource(R.string.emm_020) else stringResource(R.string.emm_021),
                                enabled = !store.loading,
                                onClick = store::loadOlder,
                            )
                        }
                    }
                }
                if (store.error != null) item(key = "embedded-error") { SpeechNote(stringResource(R.string.emm_012, store.error ?: "")) }
                if (store.messages.isEmpty() && !store.loading && store.error == null) {
                    item(key = "embedded-empty") { SpeechNote(stringResource(R.string.emm_022)) }
                }
                items(store.messages, key = { it.messageId.ifBlank { "embedded-message-${it.createdAt}-${it.content.hashCode()}" } }) { message ->
                    MessageCard(message = message, selfId = store.selfAgentId)
                }
                item(key = "embedded-composer") {
                    MessageComposer(store = store, recipient = selected.peerName.ifBlank { selected.peerShortId })
                }
            }
        }
    }
}
