package io.gatta.core.easteregg.cli

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.easteregg.effect.GlitchText
import io.gatta.core.easteregg.effect.buildGlitchedAnnotatedString
import io.gatta.core.easteregg.effect.screenGlitchOverlay
import io.gatta.core.easteregg.persona.OmenParser
import io.gatta.core.easteregg.persona.TextSegment
import io.gatta.core.easteregg.state.LocalInfectionParams
import kotlin.random.Random
import kotlinx.coroutines.delay

val CliBlack = Color(0xFF000000)
val CliRedPrimary = Color(0xFFFF2A2A)
val CliRedSecondary = Color(0xFF8B0000)

@Immutable
data class CliChatEntry(
    val id: String,
    val timestampText: String,
    val isUser: Boolean,
    val content: String,
    val isStreaming: Boolean = false,
)

@Immutable
data class CliToolItem(
    val name: String,
    val tier: String,
    val enabled: Boolean,
)

/** 宿主桥接接口：将 CLI 上层外壳与现有 AgentAppState / 92 工具 / 记忆 / 模型解耦对接 */
data class CliHostBridge(
    val versionName: String,
    val messages: List<CliChatEntry>,
    val inputText: String,
    val isAgentRunning: Boolean,
    val tools: List<CliToolItem> = emptyList(),
    val memorySummary: String = "",
    val activeModelName: String = "",
    val onInputChange: (String) -> Unit,
    val onSend: () -> Unit,
    val onStop: () -> Unit,
    val onToggleTool: (String) -> Unit = {},
    val onRunTool: (String) -> Unit = {},
    val onToggleReducedMotion: () -> Unit = {},
)

private data class CliFault(
    val tear: Boolean = false,
    val droppedIndex: Int? = null,
    val inputMisalign: Boolean = false,
    val inputSeed: Long = 0L,
)

@Composable
fun CliTerminalScreen(
    bridge: CliHostBridge,
    onVersionTapped: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val params = LocalInfectionParams.current
    val listState = rememberLazyListState()
    var fault by remember { mutableStateOf(CliFault()) }
    var activeTui by remember { mutableStateOf<String?>(null) } // null | "TOOLS" | "MEM" | "HUB"

    LaunchedEffect(bridge.messages.size, bridge.messages.lastOrNull()?.content?.length) {
        if (bridge.messages.isNotEmpty()) listState.animateScrollToItem(bridge.messages.lastIndex)
    }

    LaunchedEffect(bridge.messages.size, params.reducedMotion) {
        if (params.reducedMotion) { fault = CliFault(); return@LaunchedEffect }
        val rng = Random(System.nanoTime())
        while (true) {
            delay(rng.nextLong(6_000L, 13_000L))
            when (rng.nextInt(3)) {
                0 -> { fault = fault.copy(tear = true); delay(160L); fault = fault.copy(tear = false) }
                1 -> {
                    val vis = listState.layoutInfo.visibleItemsInfo
                    if (vis.isNotEmpty()) {
                        fault = fault.copy(droppedIndex = vis[rng.nextInt(vis.size)].index)
                        delay(260L)
                        fault = fault.copy(droppedIndex = null)
                    }
                }
                else -> {
                    fault = fault.copy(inputMisalign = true, inputSeed = rng.nextLong())
                    delay(150L)
                    fault = fault.copy(inputMisalign = false)
                }
            }
        }
    }

    var cursorVisible by remember { mutableStateOf(true) }
    LaunchedEffect(params.reducedMotion) {
        if (params.reducedMotion) { cursorVisible = true; return@LaunchedEffect }
        while (true) { delay(530L); cursorVisible = !cursorVisible }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(CliBlack)
            .screenGlitchOverlay(
                overrideTearIntensity = if (fault.tear) 0.72f else 0f,
                overrideScanlineAlpha = if (params.reducedMotion) 0.06f else 0.14f,
                overrideRedTint = 0f,
            )
            .systemBarsPadding()
            .imePadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 顶部栏 + 退出锚点（版本号）
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlitchText(
                    text = "[TTY0 // RAW_SESSION]",
                    overrideGlitchRatio = 0.14f, overrideRefreshMs = 240L,
                    style = TextStyle(color = CliRedPrimary.copy(alpha = 0.85f), fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                )
                Box(
                    modifier = Modifier.clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                        onClick = onVersionTapped,
                    ).padding(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    GlitchText(
                        text = "[VER:${bridge.versionName}]",
                        overrideGlitchRatio = 0.12f, overrideRefreshMs = 280L,
                        style = TextStyle(color = CliRedSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                    )
                }
            }

            // ASCII 快捷能力入口（零 Material 组件）
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CliActionTag("[HUB]") { activeTui = "HUB" }
                CliActionTag("[TOOLS:${bridge.tools.count { it.enabled }}]") { activeTui = "TOOLS" }
                CliActionTag("[MEM]") { activeTui = "MEM" }
                CliActionTag(if (params.reducedMotion) "[MOT:OFF]" else "[MOT:ON]", dim = true) {
                    bridge.onToggleReducedMotion()
                }
            }

            BasicText(
                text = "────────────────────────────────────────────────────────", maxLines = 1,
                style = TextStyle(color = CliRedSecondary.copy(alpha = 0.55f), fontSize = 10.sp, fontFamily = FontFamily.Monospace),
            )

            // 终端日志式对话流
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(bridge.messages, key = { _, item -> item.id }) { idx, entry ->
                    CliMessageRow(
                        entry = entry,
                        isDropped = fault.droppedIndex == idx,
                        enableTypewriter = !entry.isUser && idx == bridge.messages.lastIndex,
                        cursorVisible = cursorVisible,
                        reducedMotion = params.reducedMotion,
                    )
                }
            }

            BasicText(
                text = "────────────────────────────────────────────────────────", maxLines = 1,
                style = TextStyle(color = CliRedSecondary.copy(alpha = 0.55f), fontSize = 10.sp, fontFamily = FontFamily.Monospace),
            )

            // 字符画输入框（支持 /tools /hub /mem /run <tool> 命令）
            CliInputBar(
                value = bridge.inputText,
                isRunning = bridge.isAgentRunning,
                misalignActive = fault.inputMisalign,
                misalignSeed = fault.inputSeed,
                cursorVisible = cursorVisible,
                onValueChange = bridge.onInputChange,
                onSend = {
                    val trimmed = bridge.inputText.trim()
                    when {
                        trimmed == "/tools" -> { activeTui = "TOOLS"; bridge.onInputChange("") }
                        trimmed == "/hub" -> { activeTui = "HUB"; bridge.onInputChange("") }
                        trimmed == "/mem" -> { activeTui = "MEM"; bridge.onInputChange("") }
                        trimmed.startsWith("/run ") -> {
                            bridge.onRunTool(trimmed.removePrefix("/run ").trim())
                            bridge.onInputChange("")
                        }
                        else -> bridge.onSend()
                    }
                },
                onStop = bridge.onStop,
            )
        }

        // 纯 ASCII TUI 弹层（查看/开关 92 工具与记忆）
        if (activeTui != null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(vertical = 42.dp, horizontal = 4.dp)
                    .background(CliBlack)
                    .border(1.dp, CliRedPrimary)
                    .padding(10.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    BasicText("┌─[RAW_TUI::$activeTui]─┐", style = TextStyle(color = CliRedPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace))
                    CliActionTag("[CLOSE]") { activeTui = null }
                }
                Spacer(Modifier.height(8.dp))
                when (activeTui) {
                    "TOOLS" -> LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        itemsIndexed(bridge.tools) { _, t ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                BasicText(
                                    "${if (t.enabled) "[x]" else "[ ]"} ${t.name} (${t.tier})",
                                    style = TextStyle(color = CliRedPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    CliActionTag("[TOG]") { bridge.onToggleTool(t.name) }
                                    CliActionTag("[RUN]") { activeTui = null; bridge.onRunTool(t.name) }
                                }
                            }
                        }
                    }
                    "MEM" -> BasicText(
                        bridge.memorySummary.ifBlank { "MEMORY.md (EMPTY)" },
                        style = TextStyle(color = CliRedPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                    )
                    else -> BasicText(
                        "MODEL: ${bridge.activeModelName}\nCOMMANDS: /tools /mem /hub /run <tool_name>",
                        style = TextStyle(color = CliRedPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                    )
                }
            }
        }
    }
}

@Composable
private fun CliActionTag(label: String, dim: Boolean = false, onClick: () -> Unit) {
    BasicText(
        text = label,
        modifier = Modifier.clickable(
            indication = null,
            interactionSource = remember { MutableInteractionSource() },
            onClick = onClick,
        ),
        style = TextStyle(
            color = if (dim) CliRedSecondary else CliRedPrimary,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        ),
    )
}

@Composable
private fun CliMessageRow(
    entry: CliChatEntry,
    isDropped: Boolean,
    enableTypewriter: Boolean,
    cursorVisible: Boolean,
    reducedMotion: Boolean,
) {
    if (isDropped) {
        BasicText(
            "── [ERR: LINE_DROPPED_0x0F // RETRYING_BUFFER] ──",
            style = TextStyle(color = CliRedSecondary.copy(alpha = 0.75f), fontSize = 12.sp, fontFamily = FontFamily.Monospace),
        )
        return
    }
    var revealed by remember(entry.id) { mutableIntStateOf(if (enableTypewriter && !reducedMotion) 0 else entry.content.length) }
    LaunchedEffect(entry.id, entry.content.length, enableTypewriter, reducedMotion) {
        if (!enableTypewriter || reducedMotion) { revealed = entry.content.length; return@LaunchedEffect }
        while (revealed < entry.content.length) {
            val step = if (entry.content.length - revealed > 40) 4 else 1
            revealed = (revealed + step).coerceAtMost(entry.content.length)
            delay(18L)
        }
    }
    var briefGlitch by remember(entry.id) { mutableStateOf(false) }
    LaunchedEffect(entry.id, reducedMotion) {
        if (reducedMotion) return@LaunchedEffect
        val rng = Random(entry.id.hashCode())
        while (true) { delay(rng.nextLong(4_500L, 11_000L)); briefGlitch = true; delay(130L); briefGlitch = false }
    }

    val segments = remember(entry.content.take(revealed)) { OmenParser.parse(entry.content.take(revealed)) }
    Column(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlitchText("[${entry.timestampText}]", overrideGlitchRatio = 0.16f, overrideRefreshMs = 210L,
                style = TextStyle(color = CliRedSecondary.copy(alpha = 0.82f), fontSize = 11.sp, fontFamily = FontFamily.Monospace))
            GlitchText(if (entry.isUser) "<USR>" else "<SYS>", overrideGlitchRatio = 0.14f, overrideRefreshMs = 250L,
                style = TextStyle(color = CliRedPrimary.copy(alpha = if (entry.isUser) 0.65f else 0.95f), fontSize = 11.sp, fontFamily = FontFamily.Monospace))
        }
        Spacer(Modifier.height(3.dp))
        segments.forEachIndexed { i, seg ->
            val showCur = i == segments.lastIndex && (entry.isStreaming || revealed < entry.content.length) && cursorVisible
            when (seg) {
                is TextSegment.Normal -> GlitchText(
                    text = if (showCur) "${seg.text}█" else seg.text,
                    overrideGlitchRatio = if (briefGlitch) 0.03f else 0f, overrideRefreshMs = 120L,
                    style = TextStyle(color = CliRedPrimary.copy(alpha = if (entry.isUser) 0.78f else 0.96f), fontSize = 14.sp, lineHeight = 20.sp, fontFamily = FontFamily.Monospace),
                )
                is TextSegment.ContaminatedAside -> Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    GlitchText("  // 0x?? SIG_LEAK :: ▓▓░▒▒", overrideGlitchRatio = if (reducedMotion) 0.10f else 0.35f, overrideRefreshMs = 130L,
                        style = TextStyle(color = CliRedSecondary.copy(alpha = 0.85f), fontSize = 11.sp, fontFamily = FontFamily.Monospace))
                    GlitchText("  > ${if (showCur) "${seg.text}█" else seg.text}", overrideGlitchRatio = if (reducedMotion) 0.02f else 0.06f, overrideRefreshMs = 190L,
                        style = TextStyle(color = CliRedPrimary.copy(alpha = 0.90f), fontSize = 13.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace))
                }
            }
        }
    }
}

@Composable
private fun CliInputBar(
    value: String,
    isRunning: Boolean,
    misalignActive: Boolean,
    misalignSeed: Long,
    cursorVisible: Boolean,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    val vt = remember(misalignActive, misalignSeed) {
        if (!misalignActive) VisualTransformation.None
        else VisualTransformation { orig ->
            TransformedText(buildGlitchedAnnotatedString(orig.text, 0.08f, misalignSeed, CliRedSecondary), OffsetMapping.Identity)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).graphicsLayer { if (misalignActive) translationY = 2.5f },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BasicText(">", style = TextStyle(color = CliRedPrimary, fontSize = 15.sp, fontFamily = FontFamily.Monospace))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                BasicText(if (cursorVisible) "INPUT_CMD █" else "INPUT_CMD  ",
                    style = TextStyle(color = CliRedSecondary.copy(alpha = 0.65f), fontSize = 14.sp, fontFamily = FontFamily.Monospace))
            }
            BasicTextField(
                value = value, onValueChange = onValueChange,
                textStyle = TextStyle(color = CliRedPrimary, fontSize = 14.sp, lineHeight = 20.sp, fontFamily = FontFamily.Monospace),
                cursorBrush = SolidColor(CliRedPrimary), visualTransformation = vt, modifier = Modifier.fillMaxWidth(),
            )
        }
        CliActionTag(if (isRunning) "[STOP]" else "[SEND]", dim = !isRunning && value.isBlank()) {
            if (isRunning) onStop() else if (value.isNotBlank()) onSend()
        }
    }
}
