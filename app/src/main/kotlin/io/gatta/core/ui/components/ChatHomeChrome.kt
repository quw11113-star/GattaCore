package io.gatta.core.ui.components

import io.gatta.core.AppStrings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.R
import io.gatta.core.ui.model.AgentChatMessageUi
import io.gatta.core.ui.model.AgentMessageUi
import io.gatta.core.ui.model.ConversationSummaryUi
import io.gatta.core.ui.model.TokenUsageUi
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 侧栏分区入口（保持既有枚举签名不变）。 */
internal enum class ChatDrawerNav(val labelRes: Int, val iconRes: Int, val keywords: String) {
    CHAT(R.string.nav_drawer_title, R.drawable.ic_chat, AppStrings.get(R.string.chc_000)),
    WORK(R.string.route_terminal, R.drawable.ic_terminal, AppStrings.get(R.string.chc_001)),
    ABILITY(R.string.route_tools, R.drawable.ic_tools, AppStrings.get(R.string.chc_002)),
    MEMORY(R.string.nav_characters, R.drawable.ic_memory, AppStrings.get(R.string.chc_003)),
    ME(R.string.nav_settings, R.drawable.ic_settings, AppStrings.get(R.string.chc_004)),
}

private val ChatHeaderActionSize = 38.dp

internal fun latestUsage(messages: List<AgentChatMessageUi>): TokenUsageUi? =
    messages.asReversed()
        .filterIsInstance<AgentMessageUi>()
        .firstOrNull { it.usage != null && !it.usage.isEmpty }
        ?.usage

@Composable
internal fun ChatMinimalHeader(
    conversationTitle: String,
    modelName: String,
    usage: TokenUsageUi? = null,
    subagentRunning: Int = 0,
    subagentUnread: Int = 0,
    onOpenSubagentTasks: () -> Unit = {},
    onOpenDrawer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.headerBg)
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onOpenDrawer,
            minWidth = ChatHeaderActionSize,
            minHeight = ChatHeaderActionSize,
        ) {
            Icon(
                imageVector = Icons.Rounded.Menu,
                contentDescription = stringResource(R.string.chat_drawer_open),
                modifier = Modifier.size(20.dp),
                tint = palette.textPrimary,
            )
        }
        Spacer(Modifier.width(6.dp))
        ApiQuotaChip(compact = true)
        usage?.let {
            Spacer(Modifier.width(6.dp))
            ChatUsageChip(usage = it, compact = true)
        }
        Spacer(Modifier.width(8.dp))
        Column(
            modifier = Modifier
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = conversationTitle,
                style = MiuixTheme.textStyles.body2,
                color = palette.textPrimary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = modelName,
                style = InstrumentType.monoCaption,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (subagentRunning > 0 || subagentUnread > 0) {
            Spacer(Modifier.width(6.dp))
            ChatSubagentCapsule(
                running = subagentRunning,
                unread = subagentUnread,
                onClick = onOpenSubagentTasks,
            )
        }
    }
}

/**
 * 极简仪器风会话侧栏（无底部导航栏版）：
 * 将 5 大分区（对话 / 工作终端 / 能力中枢 / 角色记忆 / 系统设置）常驻排布在抽屉顶部，
 * 点开抽屉即可一步直达，无需二级展开。
 */
@Composable
internal fun ChatHomeDrawer(
    visible: Boolean,
    conversations: List<ConversationSummaryUi>,
    selectedConversationId: String?,
    modelName: String,
    currentNav: ChatDrawerNav,
    onDismiss: () -> Unit,
    onNewConversation: () -> Unit,
    onSelectConversation: (String) -> Unit,
    onRenameConversation: (ConversationSummaryUi) -> Unit,
    onDeleteConversation: (ConversationSummaryUi) -> Unit,
    onNavigate: (ChatDrawerNav) -> Unit,
    onOpenModelProviders: () -> Unit,
    onOpenTaskCenter: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    val drawerContext = LocalContext.current
    LaunchedEffect(drawerContext, visible) {
        io.gatta.core.agent.subagent.AgentCollabStore.init(drawerContext)
    }
    val slideDirection = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1 else 1
    BackHandler(enabled = visible, onBack = onDismiss)

    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible,
            enter = fadeIn(tween(240, easing = InstrumentMotion.Emphasized)),
            exit = fadeOut(tween(180, easing = InstrumentMotion.EmphasizedAccelerate)),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.42f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }

        AnimatedVisibility(
            visible = visible,
            enter = slideInHorizontally(tween(320, easing = InstrumentMotion.Emphasized)) { slideDirection * it },
            exit = slideOutHorizontally(tween(220, easing = InstrumentMotion.EmphasizedAccelerate)) { slideDirection * it },
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            BoxWithConstraints {
                val panelWidth = minOf(maxWidth * 0.86f, 340.dp)
                var query by remember(visible) { mutableStateOf("") }
                val searching = query.isNotBlank()
                val visibleConversations = remember(conversations, query) {
                    if (!searching) conversations else conversations.filter {
                        navigationSearchMatches(query, it.title, it.preview, it.characterName.orEmpty())
                    }
                }

                val drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp)
                val wallpaperBackdrop = LocalWallpaperBackdrop.current
                val drawerBgModifier = if (wallpaperBackdrop != null) {
                    Modifier
                        .textureBlur(
                            backdrop = wallpaperBackdrop,
                            shape = drawerShape,
                            blurRadius = 28f,
                            colors = BlurColors(
                                blendColors = listOf(BlendColorEntry(palette.elevated)),
                            ),
                        )
                        .border(0.75.dp, palette.lineStrong, drawerShape)
                } else {
                    Modifier.instrumentSurface(
                        shape = drawerShape,
                        elevation = InstrumentElevation.Overlay,
                    )
                }
                Column(
                    modifier = Modifier
                        .width(panelWidth)
                        .fillMaxHeight()
                        .then(drawerBgModifier)
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    // 顶标尺
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text(
                                text = "WORKSPACE · NAVIGATION",
                                style = InstrumentType.sectionHeader,
                                color = palette.textMuted,
                            )
                            Text(
                                text = "GATTA CORE",
                                style = InstrumentType.cardTitle.copy(letterSpacing = 0.6.sp),
                                color = palette.textPrimary,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.surface)
                                .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(10.dp))
                                .clickable(onClick = onDismiss),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.action_close),
                                modifier = Modifier.size(16.dp),
                                tint = palette.textSecondary,
                            )
                        }
                    }

                    // 朱红新建对话（老框架） + 新建群聊（新框架） + 设置
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1.15f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.accent)
                                .clickable(role = Role.Button) {
                                    io.gatta.core.agent.subagent.AgentCollabStore.clearPendingGroup(drawerContext)
                                    onNewConversation()
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                Icons.Rounded.Add,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = Color.White,
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.action_new_conversation),
                                style = InstrumentType.monoBody.copy(
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = Color.White,
                                maxLines = 1,
                            )
                        }

                        Row(
                            modifier = Modifier
                                .weight(1.15f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.accentSoft)
                                .border(0.9.dp, palette.accent, RoundedCornerShape(12.dp))
                                .clickable(role = Role.Button) {
                                    io.gatta.core.agent.subagent.AgentCollabStore
                                        .markNextConversationAsGroup(drawerContext)
                                    onNewConversation()
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                Icons.Rounded.Add,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = palette.accent,
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.chat_drawer_new_group),
                                style = InstrumentType.monoBody.copy(
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = palette.accent,
                                maxLines = 1,
                            )
                        }

                        Box(
                            modifier = Modifier
                                .weight(0.7f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (currentNav == ChatDrawerNav.ME) palette.accentSoft else palette.surface)
                                .border(
                                    width = if (currentNav == ChatDrawerNav.ME) 1.dp else 0.75.dp,
                                    color = if (currentNav == ChatDrawerNav.ME) palette.accent else palette.lineStrong,
                                    shape = RoundedCornerShape(12.dp),
                                )
                                .clickable(role = Role.Button, onClick = onOpenSettings)
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.nav_settings),
                                style = InstrumentType.monoBody.copy(fontSize = 11.5.sp),
                                color = if (currentNav == ChatDrawerNav.ME) palette.accent else palette.textPrimary,
                                maxLines = 1,
                            )
                        }
                    }

                    // 搜索框
                    InstrumentTextFieldBox(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = stringResource(R.string.nav_drawer_search),
                        leadingIcon = Icons.Rounded.Search,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )

                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (!searching) {
                            // 常驻 4 大核心分区网格（取代已移除的底部导航栏，一步直达）
                            item(key = "sections_heading") {
                                InstrumentSectionHeader(title = stringResource(R.string.chat_drawer_sections_header))
                            }
                            item(key = "sections_grid") {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        DrawerSectionTile(
                                            nav = ChatDrawerNav.CHAT,
                                            selected = currentNav == ChatDrawerNav.CHAT,
                                            onClick = { onNavigate(ChatDrawerNav.CHAT) },
                                            modifier = Modifier.weight(1f),
                                        )
                                        DrawerSectionTile(
                                            nav = ChatDrawerNav.WORK,
                                            selected = currentNav == ChatDrawerNav.WORK,
                                            onClick = { onNavigate(ChatDrawerNav.WORK) },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        DrawerSectionTile(
                                            nav = ChatDrawerNav.ABILITY,
                                            selected = currentNav == ChatDrawerNav.ABILITY,
                                            onClick = { onNavigate(ChatDrawerNav.ABILITY) },
                                            modifier = Modifier.weight(1f),
                                        )
                                        DrawerSectionTile(
                                            nav = ChatDrawerNav.MEMORY,
                                            selected = currentNav == ChatDrawerNav.MEMORY,
                                            onClick = { onNavigate(ChatDrawerNav.MEMORY) },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        DrawerPillButton(
                                            label = stringResource(R.string.nav_models),
                                            onClick = onOpenModelProviders,
                                            modifier = Modifier.weight(1f),
                                        )
                                        DrawerPillButton(
                                            label = stringResource(R.string.nav_drawer_tasks),
                                            onClick = onOpenTaskCenter,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }

                        val groups = if (searching) {
                            listOf("MATCHES" to visibleConversations)
                        } else {
                            val (pinned, recent) = visibleConversations.partition { it.isPinned }
                            listOf("PINNED" to pinned, "RECENT THREADS" to recent)
                        }

                        groups.forEach { (heading, group) ->
                            if (group.isNotEmpty()) {
                                item(key = "heading-$heading") {
                                    InstrumentSectionHeader(
                                        title = heading,
                                        trailingText = "${group.size}",
                                        modifier = Modifier.padding(top = 6.dp),
                                    )
                                }
                                items(group, key = { "conv-${it.id}" }) { conversation ->
                                    InstrumentDrawerConversationRow(
                                        conversation = conversation,
                                        selected = conversation.id == selectedConversationId,
                                        onOpen = { onSelectConversation(conversation.id) },
                                        onRename = { onRenameConversation(conversation) },
                                        onDelete = { onDeleteConversation(conversation) },
                                    )
                                }
                            }
                        }

                        if (visibleConversations.isEmpty()) {
                            item(key = "empty") {
                                Text(
                                    text = stringResource(
                                        if (searching) R.string.nav_drawer_no_matches else R.string.conversation_empty,
                                    ),
                                    style = InstrumentType.monoBody,
                                    color = palette.textMuted,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 20.dp),
                                )
                            }
                        }
                    }

                    // 底部当前模型引擎 & 额度遥测
                    Spacer(Modifier.height(8.dp))
                    InstrumentHairlineDivider(horizontalInset = 0.dp)
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.surface)
                            .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenModelProviders)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "ACTIVE ENGINE",
                                style = InstrumentType.monoBadge,
                                color = palette.textMuted,
                            )
                            Text(
                                text = modelName,
                                style = InstrumentType.monoBody,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        ApiQuotaChip(compact = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerSectionTile(
    nav: ChatDrawerNav,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    val shape = RoundedCornerShape(11.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(if (selected) palette.accentSoft else palette.surface)
            .border(
                width = if (selected) 0.9.dp else 0.75.dp,
                color = if (selected) palette.accent else palette.lineSubtle,
                shape = shape,
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Icon(
            painter = painterResource(nav.iconRes),
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = if (selected) palette.accent else palette.textSecondary,
        )
        Text(
            text = stringResource(nav.labelRes),
            style = InstrumentType.monoBody.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) palette.accent else palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DrawerPillButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: String? = null,
) {
    val palette = LocalInstrumentPalette.current
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(11.dp))
            .background(palette.surface)
            .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(11.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = InstrumentType.monoBody,
            color = palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (trailing != null) {
            Text(text = trailing, style = InstrumentType.monoBody, color = palette.textMuted)
        }
    }
}

@Composable
private fun InstrumentDrawerConversationRow(
    conversation: ConversationSummaryUi,
    selected: Boolean,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    val shape = RoundedCornerShape(14.dp)
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(interactionSource, pressedScale = 0.98f)
            .clip(shape)
            .background(if (selected) palette.elevated else palette.surface.copy(alpha = 0.50f))
            .border(
                width = if (selected) 0.75.dp else 0.5.dp,
                color = if (selected) palette.lineStrong else palette.lineSubtle,
                shape = shape,
            )
            .drawBehind {
                if (selected) {
                    val w = 2.5.dp.toPx()
                    drawLine(
                        color = palette.accent,
                        start = Offset(w / 2f, 10.dp.toPx()),
                        end = Offset(w / 2f, size.height - 10.dp.toPx()),
                        strokeWidth = w,
                    )
                }
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onOpen,
                )
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (io.gatta.core.agent.subagent.AgentCollabStore.isGroupConversation(conversation.id)) {
                    Text(
                        text = stringResource(R.string.chat_drawer_group_badge),
                        style = InstrumentType.monoBadge.copy(fontSize = 9.sp),
                        color = palette.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(palette.accentSoft)
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
                Text(
                    text = conversation.title.ifBlank { conversation.preview },
                    style = InstrumentType.rowTitle.copy(
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (selected) palette.accent else palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            val sub = conversation.preview.takeIf { it.isNotBlank() && conversation.title.isNotBlank() }
                ?: conversation.characterName
            if (!sub.isNullOrBlank()) {
                Text(
                    text = sub,
                    style = InstrumentType.monoCaption,
                    color = palette.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 10.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.action_rename),
                    style = InstrumentType.monoCaption.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.textSecondary,
                    modifier = Modifier.clickable(onClick = onRename).padding(vertical = 2.dp),
                )
                Text(
                    text = stringResource(R.string.action_delete),
                    style = InstrumentType.monoCaption.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.accent,
                    modifier = Modifier.clickable(onClick = onDelete).padding(vertical = 2.dp),
                )
            }
        }
    }
}
