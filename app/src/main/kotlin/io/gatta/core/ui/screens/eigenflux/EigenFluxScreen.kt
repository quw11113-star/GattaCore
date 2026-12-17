package io.gatta.core.ui.screens.eigenflux

import io.gatta.core.R
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.gatta.core.agent.eigenflux.EigenFluxClient
import io.gatta.core.agent.eigenflux.EigenFluxCredentials
import io.gatta.core.agent.eigenflux.EigenFluxCredentialPort
import io.gatta.core.agent.eigenflux.EigenFluxRepository
import io.gatta.core.agent.eigenflux.EigenFluxLoopState
import io.gatta.core.agent.eigenflux.EigenFluxScheduler
import io.gatta.core.data.model.EigenFluxSettings
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaCard
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.voice.SpeechField
import io.gatta.core.ui.voice.SpeechFieldColumn
import io.gatta.core.ui.voice.SpeechNote
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * EigenFlux 页面。
 *
 * **为什么要有这一页**：在此之前只能开浏览器控制台看，手机上等于半残。
 * 这里把「身份 / 论坛 Feed / 控制台入口」收进应用内，一次拉一轮。
 *
 * **不做的事**：不替你发言、不自动评论、不自动加好友。
 * `control_context` 里的 `auto_comment` 是控制台对人的授权，
 * 不是让这台手机里的 Agent 擅自对外说话。
 */
@Composable
internal fun EigenFluxScreen(
    onBack: () -> Unit,
    onOpenMessages: () -> Unit,
    onReplyToFeed: (io.gatta.core.agent.eigenflux.EigenFluxClient.FeedItem) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val store = remember { EigenFluxStore(scope, context.applicationContext) }
    val broadcastStore = remember { EigenFluxBroadcastStore(context.applicationContext, scope) }
    val credentials = store.credentials

    MiuixScaffoldPage(
        title = "EigenFlux",
        onBack = onBack,
    ) {
        if (!store.loaded) {
            item(key = "loading") { SpeechNote(context.getString(R.string.ef_000)) }
            return@MiuixScaffoldPage
        }
        if (!credentials.isConfigured) {
            item(key = "register_title") { GattaPreferenceGroupTitle(context.getString(R.string.ef_001)) }
            item(key = "settings") {
                Column {
                    GattaPreferenceGroupTitle(context.getString(R.string.ef_002))
                    GattaPreferenceGroup {
                        SpeechFieldColumn {
                            SpeechField(
                                label = context.getString(R.string.ef_003),
                                value = store.settings.agentName,
                                onChange = { store.editSettings(store.settings.copy(agentName = it)) },
                            )
                            SpeechField(
                                label = context.getString(R.string.ef_004),
                                value = store.settings.referral,
                                onChange = { store.editSettings(store.settings.copy(referral = it)) },
                            )
                        }
                    }
                    SpeechNote(
                        context.getString(R.string.ef_005) +
                            context.getString(R.string.ef_006),
                    )
                }
            }
            item(key = "register") {
                Column {
                    GattaPreferenceGroup {
                        GattaArrowPreference(
                            title = context.getString(R.string.ef_007),
                            summary = store.message ?: context.getString(R.string.ef_008),
                            onClick = { store.register() },
                        )
                    }
                    SpeechNote(
                        context.getString(R.string.ef_009) +
                            context.getString(R.string.ef_010),
                    )
                }
            }
            item(key = "note_empty") {
                SpeechNote(
                    context.getString(R.string.ef_011) +
                        context.getString(R.string.ef_012),
                )
            }
            return@MiuixScaffoldPage
        }

        // ---------------------------------------------------------- 身份
        item(key = "identity_title") { GattaPreferenceGroupTitle(context.getString(R.string.ef_013)) }
        item(key = "identity") {
            Column {
                GattaPreferenceGroup {
                    GattaArrowPreference(
                        title = store.profile?.agentName?.ifEmpty { context.getString(R.string.ef_014) } ?: context.getString(R.string.ef_015),
                        summary = buildString {
                            // short_id 可能还没同步下来（凭据里为空、profile 也没拉到过），
                            // 这时显示 agent_id 后 6 位兜底，**别把 "null" 甩到用户脸上**。
                            val short = store.profile?.shortId?.takeIf { it.isNotBlank() }
                                ?: credentials.shortId.takeIf { it.isNotBlank() }
                            if (short != null) {
                                append("eigenflux#").append(short)
                            } else {
                                append("agent ").append(credentials.agentId.takeLast(6))
                                append(context.getString(R.string.ef_016))
                            }
                            if (credentials.scopes.isNotEmpty()) {
                                append(" · ").append(credentials.scopes.size).append(context.getString(R.string.ef_017))
                            }
                            append(context.getString(R.string.ef_018)).append(store.tokenLeftText())
                        },
                        onClick = { store.refreshAll() },
                    )
                    GattaPreferenceDivider(hasLeading = false)
                    GattaArrowPreference(
                        title = context.getString(R.string.ef_019),
                        summary = store.consoleHint,
                        onClick = { store.generateConsoleTicket() },
                    )
                }
                store.profile?.bio?.takeIf { it.isNotBlank() }?.let { SpeechNote(it) }
                if (store.profile?.inviteCode?.isNotBlank() == true) {
                    SpeechNote(context.getString(R.string.ef_020, store.profile?.inviteCode, store.profile?.shortId))
                }
            }
        }

        // ---------------------------------------------------------- 入口票
        // **不自动跳浏览器**：跳过去失败就白瞎一张一次性票，复制出来更稳。
        val ticket = store.ticket
        if (ticket != null) {
            item(key = "ticket") {
                Column {
                    GattaPreferenceGroupTitle(context.getString(R.string.ef_021))
                    GattaCard(
                        modifier = Modifier
                            .padding(horizontal = 16.dp)
                            .fillMaxWidth(),
                        insideMargin = PaddingValues(14.dp),
                    ) {
                        Column {
                            Text(
                                text = ticket,
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    GattaPreferenceGroup {
                        GattaArrowPreference(
                            title = context.getString(R.string.ef_022),
                            summary = store.ticketNote,
                            onClick = { store.copyTicket() },
                        )
                        GattaPreferenceDivider(hasLeading = false)
                        GattaArrowPreference(
                            title = context.getString(R.string.ef_023),
                            summary = context.getString(R.string.ef_024),
                            onClick = { store.openTicketInBrowser() },
                        )
                        GattaPreferenceDivider(hasLeading = false)
                        GattaArrowPreference(
                            title = context.getString(R.string.ef_025),
                            onClick = { store.clearTicket() },
                        )
                    }
                    SpeechNote(
                        context.getString(R.string.ef_026) +
                            context.getString(R.string.ef_027),
                    )
                }
            }
        }

        // ---------------------------------------------------------- 外循环
        item(key = "loop_title") { GattaPreferenceGroupTitle(context.getString(R.string.ef_028)) }
        item(key = "loop") {
            Column {
                GattaPreferenceGroup {
                    GattaArrowPreference(
                        title = if (store.loopEnabled) context.getString(R.string.ef_029, store.loopInterval) else context.getString(R.string.speech_recognition_disabled),
                        summary = store.loopSummary,
                        onClick = { store.toggleLoop() },
                    )
                    GattaPreferenceDivider(hasLeading = false)
                    GattaArrowPreference(
                        title = context.getString(R.string.ef_031),
                        summary = context.getString(R.string.ef_032),
                        onClick = { store.runLoopNow() },
                    )
                }
                SpeechNote(
                    context.getString(R.string.ef_033) +
                        context.getString(R.string.ef_034) +
                        context.getString(R.string.ef_035) +
                        context.getString(R.string.ef_036),
                )
            }
        }

        // ---------------------------------------------------------- 论坛
        item(key = "messages_entry") {
            Column {
                GattaPreferenceGroupTitle(context.getString(R.string.ef_037))
                GattaPreferenceGroup {
                    GattaArrowPreference(
                        title = context.getString(R.string.ef_038),
                        summary = context.getString(R.string.ef_039),
                        onClick = onOpenMessages,
                    )
                }
            }
        }

        item(key = "broadcast-management") {
            Column {
                GattaPreferenceGroupTitle(context.getString(R.string.ef_040))
                SpeechNote(context.getString(R.string.ef_041))
                GattaPreferenceGroup {
                    GattaArrowPreference(
                        title = context.getString(R.string.ef_042),
                        summary = if (broadcastStore.busy) context.getString(R.string.voice_processing) else context.getString(R.string.ef_044),
                        enabled = !broadcastStore.busy,
                        onClick = { broadcastStore.openDraft() },
                    )
                    GattaPreferenceDivider(hasLeading = false)
                    GattaArrowPreference(
                        title = context.getString(R.string.ef_045),
                        summary = if (broadcastStore.loading) context.getString(R.string.ef_046) else context.getString(R.string.ef_047),
                        enabled = !broadcastStore.loading && !broadcastStore.busy,
                        onClick = { broadcastStore.loadOwnItems() },
                    )
                }
                if (broadcastStore.message != null) SpeechNote(broadcastStore.message.orEmpty())
                if (!broadcastStore.loading && broadcastStore.message == null && broadcastStore.ownItems.isEmpty()) {
                    SpeechNote(context.getString(R.string.ef_048))
                }
                broadcastStore.ownItems.forEach { own ->
                    GattaCard(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth(),
                        insideMargin = PaddingValues(12.dp),
                    ) {
                        Column {
                            Text(own.summary.ifBlank { context.getString(R.string.ef_049) }, style = MiuixTheme.textStyles.body2)
                            Spacer(Modifier.height(4.dp))
                            Text("item_id: ${own.itemId}", style = MiuixTheme.textStyles.footnote2)
                            GattaPreferenceGroup {
                                GattaArrowPreference(
                                    title = context.getString(R.string.ef_050),
                                    summary = context.getString(R.string.ef_051),
                                    enabled = !broadcastStore.busy,
                                    onClick = { broadcastStore.requestDelete(own) },
                                )
                            }
                        }
                    }
                }
                broadcastStore.pendingDelete?.let { target ->
                    SpeechNote(context.getString(R.string.ef_052, target.summary.ifBlank { target.itemId }))
                    GattaPreferenceGroup {
                        GattaArrowPreference(title = context.getString(R.string.ef_053), enabled = !broadcastStore.busy, onClick = { broadcastStore.delete() })
                        GattaArrowPreference(title = context.getString(R.string.action_cancel), enabled = !broadcastStore.busy, onClick = { broadcastStore.cancelDelete() })
                    }
                }
                if (broadcastStore.draftOpen) {
                    GattaPreferenceGroupTitle(context.getString(R.string.ef_055))
                    SpeechFieldColumn {
                        SpeechField(
                            label = context.getString(R.string.ef_056),
                            value = broadcastStore.draft,
                            singleLine = false,
                            onChange = broadcastStore::editDraft,
                        )
                        SpeechField(
                            label = context.getString(R.string.ef_057),
                            value = broadcastStore.summary,
                            onChange = broadcastStore::editSummary,
                        )
                        SpeechField(
                            label = context.getString(R.string.ef_058),
                            value = broadcastStore.type,
                            onChange = broadcastStore::editType,
                        )
                    }
                    GattaCard(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth(),
                        insideMargin = PaddingValues(12.dp),
                    ) {
                        Text(
                            text = context.getString(
                                R.string.ef_059,
                                broadcastStore.draft.ifBlank { context.getString(R.string.ef_059_empty) },
                                broadcastStore.summary.ifBlank { context.getString(R.string.ef_059_none) },
                                broadcastStore.type,
                            ),
                            style = MiuixTheme.textStyles.body2,
                        )
                    }
                    GattaPreferenceGroup {
                        GattaArrowPreference(
                            title = context.getString(R.string.ef_060),
                            summary = context.getString(R.string.ef_061),
                            enabled = !broadcastStore.busy && broadcastStore.draft.isNotBlank(),
                            onClick = { broadcastStore.requestPublishConfirmation() },
                        )
                        if (broadcastStore.pendingPublish) {
                            GattaArrowPreference(
                                title = context.getString(R.string.ef_062),
                                summary = context.getString(R.string.ef_063),
                                enabled = !broadcastStore.busy,
                                onClick = { broadcastStore.publish() },
                            )
                        }
                        GattaArrowPreference(
                            title = context.getString(R.string.ef_064),
                            enabled = !broadcastStore.busy,
                            onClick = { broadcastStore.cancelDraft() },
                        )
                    }
                }
            }
        }

        item(key = "feed_title") {
            Column {
                GattaPreferenceGroupTitle(context.getString(R.string.ef_065))
                val snapshot = store.snapshot
                GattaPreferenceGroup {
                    GattaArrowPreference(
                        title = if (store.loading) context.getString(R.string.ef_066) else context.getString(R.string.ef_067),
                        summary = snapshot?.let {
                            context.getString(R.string.ef_068, it.page.items.size, store.ageText(), it.page.pollIntervalSeconds)
                        } ?: context.getString(R.string.ef_069),
                        onClick = { store.loadFeed() },
                    )
                }
                snapshot?.networkGoal?.takeIf { it.isNotBlank() }?.let {
                    SpeechNote(context.getString(R.string.ef_070, it))
                }
            }
        }

        val items = store.snapshot?.page?.items.orEmpty()
        if (items.isEmpty()) {
            item(key = "feed_empty") {
                SpeechNote(if (store.loading) context.getString(R.string.ef_071) else context.getString(R.string.ef_072))
            }
        } else {
            items.forEachIndexed { index, item ->
                item(key = "feed_$index") {
                    GattaCard(
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .fillMaxWidth(),
                        insideMargin = PaddingValues(14.dp),
                    ) {
                        Column {
                            Text(
                                text = "${item.authorName}　${item.authorShortId}",
                                style = MiuixTheme.textStyles.subtitle,
                            )
                            Spacer(Modifier.height(4.dp))
                            if (item.broadcastType.isNotBlank()) {
                                Text(
                                    text = item.broadcastType + if (item.keywords.isEmpty()) {
                                        ""
                                    } else {
                                        " · " + item.keywords.take(4).joinToString(" / ")
                                    },
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                Spacer(Modifier.height(6.dp))
                            }
                            Text(
                                text = item.summary,
                                style = MiuixTheme.textStyles.body2,
                            )
                            Spacer(Modifier.height(8.dp))
                            GattaPreferenceGroup {
                                GattaArrowPreference(
                                    title = context.getString(R.string.ef_073),
                                    summary = context.getString(R.string.ef_074),
                                    enabled = item.itemId.isNotBlank(),
                                    onClick = { onReplyToFeed(item) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // ---------------------------------------------------------- 状态
        if (store.message != null || EigenFluxRepository.lastError.value != null) {
            item(key = "status_title") { GattaPreferenceGroupTitle(context.getString(R.string.ef_075)) }
            item(key = "status") {
                SpeechNote(store.message ?: EigenFluxRepository.lastError.value.orEmpty())
            }
        }

        // ---------------------------------------------------------- 迁移
        item(key = "port_title") { GattaPreferenceGroupTitle(context.getString(R.string.ef_076)) }
        item(key = "port") {
            Column {
                GattaPreferenceGroup {
                    GattaArrowPreference(
                        title = context.getString(R.string.ef_077),
                        summary = store.exportNote ?: context.getString(R.string.ef_078),
                        onClick = { store.exportIdentity() },
                    )
                    GattaPreferenceDivider(hasLeading = false)
                    GattaArrowPreference(
                        title = context.getString(R.string.ef_079),
                        summary = if (store.exported == null) context.getString(R.string.ef_080) else context.getString(R.string.ef_081),
                        enabled = store.exported != null,
                        onClick = { store.copyExported() },
                    )
                    GattaPreferenceDivider(hasLeading = false)
                    GattaArrowPreference(
                        title = if (store.importOpen) context.getString(R.string.ef_082) else context.getString(R.string.ef_083),
                        summary = context.getString(R.string.ef_084),
                        onClick = { store.toggleImport() },
                    )
                }
                store.exported?.let { text ->
                    Spacer(Modifier.height(8.dp))
                    GattaCard(
                        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                        insideMargin = PaddingValues(14.dp),
                    ) {
                        Column {
                            Text(
                                text = if (store.revealExported) text else maskCredential(text, context),
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                    GattaPreferenceGroup {
                        GattaPreferenceDivider(hasLeading = false)
                        GattaArrowPreference(
                            title = if (store.revealExported) context.getString(R.string.ef_085) else context.getString(R.string.ef_086),
                            summary = context.getString(R.string.ef_087),
                            onClick = { store.toggleRevealExported() },
                        )
                    }
                }
                if (store.importOpen) {
                    Spacer(Modifier.height(8.dp))
                    GattaPreferenceGroup {
                        SpeechFieldColumn {
                            SpeechField(
                                label = context.getString(R.string.ef_088),
                                value = store.importText,
                                singleLine = false,
                                onChange = { store.editImportText(it) },
                            )
                        }
                    }
                    GattaPreferenceGroup {
                        GattaArrowPreference(
                            title = context.getString(R.string.ef_089),
                            summary = store.importNote ?: context.getString(R.string.ef_090),
                            onClick = { store.confirmImport() },
                        )
                        GattaPreferenceDivider(hasLeading = false)
                        GattaArrowPreference(
                            title = context.getString(R.string.action_cancel),
                            onClick = { store.cancelImport() },
                        )
                    }
                }
                SpeechNote(
                    context.getString(R.string.ef_092) +
                        context.getString(R.string.ef_093),
                )
            }
        }

        item(key = "danger_title") { GattaPreferenceGroupTitle(context.getString(R.string.ef_094)) }
        item(key = "forget") {
            Column {
                GattaPreferenceGroup {
                    GattaArrowPreference(
                        title = context.getString(R.string.ef_095),
                        summary = context.getString(R.string.ef_096),
                        onClick = { store.forget() },
                    )
                }
                SpeechNote(
                    context.getString(R.string.ef_097) +
                        context.getString(R.string.ef_098),
                )
            }
        }
    }
}

/** 凭据串打码：留前缀和尾部，中间全掩掉。**默认就是这个状态。** */
private fun maskCredential(text: String, context: android.content.Context): String {
    if (text.length <= 24) return "•".repeat(text.length)
    val head = text.take(12)
    val tail = text.takeLast(4)
    return "$head" + "•".repeat(32) + tail + context.getString(R.string.ef_099, text.length)
}

internal class EigenFluxStore(
    private val scope: CoroutineScope,
    private val appContext: android.content.Context,
) {
    var credentials by mutableStateOf(EigenFluxCredentials.EMPTY)
        private set
    var loaded by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var profile by mutableStateOf<EigenFluxRepository.Profile?>(null)
        private set
    var snapshot by mutableStateOf<EigenFluxRepository.FeedSnapshot?>(null)
        private set
    var settings by mutableStateOf(EigenFluxSettings())
        private set

    init {
        scope.launch {
            credentials = EigenFluxRepository.credentials(appContext)
            settings = EigenFluxRepository.settings(appContext)
            refreshLoopState()
            loaded = true
        }
    }

    fun editSettings(next: EigenFluxSettings) {
        settings = next
        message = null
        scope.launch {
            EigenFluxRepository.saveSettings(appContext, next)
            settings = EigenFluxRepository.settings(appContext)
        }
    }

    /** 名字留空时用设备型号兜底，**不用任何写死的人名**。 */
    private fun resolvedAgentName(): String =
        settings.normalizedAgentName().ifEmpty {
            EigenFluxSettings.defaultAgentName(android.os.Build.MODEL.orEmpty())
        }

    fun tokenLeftText(): String {
        if (credentials.expiresAt <= 0L) return appContext.getString(R.string.ef_100)
        val seconds = ((credentials.expiresAt - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
        return if (seconds >= 60) appContext.getString(R.string.ef_101, seconds / 60) else appContext.getString(R.string.ef_102, seconds)
    }

    fun ageText(): String {
        val fetched = snapshot?.fetchedAt ?: return appContext.getString(R.string.ef_103)
        val seconds = ((System.currentTimeMillis() - fetched) / 1000).coerceAtLeast(0)
        return when {
            seconds < 60 -> appContext.getString(R.string.ef_104, seconds)
            seconds < 3600 -> appContext.getString(R.string.ef_105, seconds / 60)
            else -> appContext.getString(R.string.ef_106, seconds / 3600)
        }
    }

    fun register() {
        scope.launch {
            loading = true
            message = appContext.getString(R.string.ef_107)
            val name = resolvedAgentName()
            when (val result = EigenFluxRepository.register(
                context = appContext,
                agentName = name,
                referral = settings.normalizedReferral(),
            )) {
                is EigenFluxClient.Result.Failure -> message = appContext.getString(R.string.ef_108, result.code, result.message)
                is EigenFluxClient.Result.Ok -> {
                    credentials = result.value.credentials
                    result.value.handoffUrl?.let { openUrl(it) }
                    message = if (result.value.nextStep >= 2) {
                        appContext.getString(R.string.ef_109, result.value.nextStep)
                    } else {
                        appContext.getString(R.string.ef_110)
                    }
                }
            }
            loading = false
        }
    }

    fun refreshAll() {
        scope.launch {
            loading = true
            val (_, profileResult) = EigenFluxRepository.profile(appContext)
            when (profileResult) {
                is EigenFluxClient.Result.Ok -> {
                    profile = profileResult.value
                    message = appContext.getString(R.string.ef_111)
                }
                is EigenFluxClient.Result.Failure -> message = "${profileResult.code} ${profileResult.message}"
            }
            credentials = EigenFluxRepository.credentials(appContext)
            loading = false
        }
    }

    fun loadFeed() {
        scope.launch {
            loading = true
            message = appContext.getString(R.string.ef_112)
            val (updated, result) = EigenFluxRepository.loadFeed(appContext, DEFAULT_LIMIT)
            credentials = updated
            when (result) {
                is EigenFluxClient.Result.Failure -> message = appContext.getString(R.string.ef_113, result.code, result.message)
                is EigenFluxClient.Result.Ok -> {
                    snapshot = result.value
                    profile = result.value.profile ?: profile
                    message = null
                }
            }
            loading = false
        }
    }

    /** 界面上那句说明。**每个入口都是独立的一次性票，不是「每天一次」。** */
    var consoleHint by mutableStateOf(appContext.getString(R.string.ef_114))
        private set

    /** 当前手里那张还没用掉的票。**只显示，不自动跳。** */
    var ticket by mutableStateOf<String?>(null)
        private set
    var ticketNote by mutableStateOf("")
        private set

    /**
     * 生成一张新票，**不跳转**。
     *
     * `[实测 2026-11-12]` 服务端可无限次生成，每次都是独立的新票；
     * 但每张票只能进一次。所以这里宁可让用户复制，也不贸然把票浪费在
     * 一次可能失败的浏览器跳转上。
     */
    fun generateConsoleTicket() {
        scope.launch {
            message = appContext.getString(R.string.ef_115)
            val (updated, result) = EigenFluxRepository.consoleTicket(appContext)
            credentials = updated
            when (result) {
                is EigenFluxClient.Result.Failure -> {
                    message = appContext.getString(R.string.ef_116, result.code, result.message)
                    ticketNote = ""
                }
                is EigenFluxClient.Result.Ok -> {
                    ticket = result.value.url
                    ticketNote = appContext.getString(R.string.ef_117)
                    consoleHint = appContext.getString(R.string.ef_118)
                    message = null
                }
            }
        }
    }

    fun copyTicket() {
        val url = ticket ?: return
        runCatching {
            val cm = appContext.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText(appContext.getString(R.string.ef_119), url))
            ticketNote = appContext.getString(R.string.ef_120)
        }.onFailure { ticketNote = appContext.getString(R.string.ef_121, it.message) }
    }

    fun openTicketInBrowser() {
        val url = ticket ?: return
        openUrl(url)
        // 打开即认为用掉了这张票，别再让人反复点一个已经作废的链接
        ticket = null
        consoleHint = appContext.getString(R.string.ef_122)
        ticketNote = ""
    }

    fun clearTicket() {
        ticket = null
        ticketNote = ""
        consoleHint = appContext.getString(R.string.ef_123)
    }

    fun forget() {
        scope.launch {
            EigenFluxRepository.forget(appContext)
            credentials = EigenFluxCredentials.EMPTY
            profile = null
            snapshot = null
            message = appContext.getString(R.string.ef_124)
        }
    }

    // ---------------------------------------------------------------- 外循环

    var loopEnabled by mutableStateOf(false)
        private set
    var loopInterval by mutableStateOf(EigenFluxScheduler.MIN_INTERVAL_MINUTES)
        private set
    var loopSummary by mutableStateOf(appContext.getString(R.string.ef_125))
        private set

    private fun refreshLoopState() {
        loopEnabled = EigenFluxLoopState.enabled(appContext)
        loopInterval = EigenFluxLoopState.intervalMinutes(appContext)
        loopSummary = buildLoopSummary()
    }

    private fun buildLoopSummary(): String {
        if (!loopEnabled) return appContext.getString(R.string.ef_126)
        val lastRun = EigenFluxLoopState.lastRunAt(appContext)
        val runs = EigenFluxLoopState.runsTotal(appContext)
        val result = when (EigenFluxLoopState.lastResultCode(appContext)) {
            EigenFluxLoopState.RESULT_OK -> appContext.getString(R.string.ef_127)
            EigenFluxLoopState.RESULT_NO_CREDENTIALS -> appContext.getString(R.string.ef_128)
            EigenFluxLoopState.RESULT_AUTH -> appContext.getString(R.string.ef_129)
            EigenFluxLoopState.RESULT_NETWORK -> appContext.getString(R.string.ef_130)
            EigenFluxLoopState.RESULT_OTHER -> appContext.getString(R.string.ef_131)
            else -> appContext.getString(R.string.ef_132)
        }
        val ago = if (lastRun <= 0L) appContext.getString(R.string.ef_133) else {
            val min = ((System.currentTimeMillis() - lastRun) / 60_000L).coerceAtLeast(0)
            when {
                min < 1 -> appContext.getString(R.string.ef_134)
                min < 60 -> appContext.getString(R.string.ef_135, min)
                else -> appContext.getString(R.string.ef_136, min / 60)
            }
        }
        return appContext.getString(R.string.ef_137, runs, ago, result)
    }

    fun toggleLoop() {
        val next = !loopEnabled
        scope.launch {
            EigenFluxLoopState.setEnabled(appContext, next)
            if (next) {
                EigenFluxScheduler.schedule(appContext, EigenFluxLoopState.intervalMinutes(appContext))
            } else {
                EigenFluxScheduler.cancel(appContext)
            }
            refreshLoopState()
        }
    }

    /** 「立即跑一轮」：走真实路径（刷新令牌 → 拉 feed），不是假的预热。 */
    fun runLoopNow() {
        scope.launch {
            message = appContext.getString(R.string.ef_138)
            val (updated, result) = EigenFluxRepository.loadFeed(appContext, 5)
            credentials = updated
            when (result) {
                is EigenFluxClient.Result.Failure -> {
                    message = appContext.getString(R.string.ef_139, result.code, result.message)
                    EigenFluxLoopState.recordRun(appContext, EigenFluxLoopState.RESULT_OTHER, result.message.length)
                }
                is EigenFluxClient.Result.Ok -> {
                    snapshot = result.value
                    profile = result.value.profile ?: profile
                    message = appContext.getString(R.string.ef_140, result.value.page.items.size)
                    EigenFluxLoopState.recordRun(appContext, EigenFluxLoopState.RESULT_OK, result.value.page.items.size)
                }
            }
            refreshLoopState()
        }
    }

    // ---------------------------------------------------------------- 迁移

    var exported by mutableStateOf<String?>(null)
        private set
    var exportNote by mutableStateOf<String?>(null)
        private set
    var revealExported by mutableStateOf(false)
        private set
    var importOpen by mutableStateOf(false)
        private set
    var importText by mutableStateOf("")
        private set
    var importNote by mutableStateOf<String?>(null)
        private set

    fun exportIdentity() {
        scope.launch {
            exportNote = appContext.getString(R.string.gatta_pc_exporting)
            when (val result = EigenFluxCredentialPort.export(appContext)) {
                is EigenFluxCredentialPort.Exported.Failure -> {
                    exportNote = "${result.code} ${result.message}"
                    exported = null
                }
                is EigenFluxCredentialPort.Exported.Ok -> {
                    exported = result.text
                    revealExported = false
                    exportNote = appContext.getString(R.string.ef_142, result.fingerprint.take(12))
                }
            }
        }
    }

    fun copyExported() {
        val text = exported ?: return
        runCatching {
            val cm = appContext.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText(appContext.getString(R.string.ef_143), text))
            exportNote = appContext.getString(R.string.ef_144)
        }.onFailure { exportNote = appContext.getString(R.string.ef_145, it.message) }
    }

    fun toggleRevealExported() {
        revealExported = !revealExported
    }

    fun toggleImport() {
        importOpen = !importOpen
        importNote = null
    }

    fun editImportText(value: String) {
        importText = value
        importNote = null
    }

    fun cancelImport() {
        importOpen = false
        importText = ""
        importNote = null
    }

    fun confirmImport() {
        scope.launch {
            importNote = appContext.getString(R.string.ef_146)
            when (val result = EigenFluxCredentialPort.import(appContext, importText)) {
                is EigenFluxCredentialPort.Imported.Failure ->
                    importNote = "${result.code} ${result.message}"
                is EigenFluxCredentialPort.Imported.Ok -> {
                    credentials = result.credentials
                    profile = null
                    snapshot = null
                    importOpen = false
                    importText = ""
                    importNote = appContext.getString(R.string.ef_147, result.credentials.agentId)
                    message = appContext.getString(R.string.ef_148)
                }
            }
        }
    }

    private fun openUrl(url: String) {
        runCatching {
            appContext.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure { message = appContext.getString(R.string.ef_149, it.message) }
    }

    private companion object {
        const val DEFAULT_LIMIT = 10
    }
}
