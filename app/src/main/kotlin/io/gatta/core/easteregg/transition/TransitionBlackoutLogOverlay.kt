package io.gatta.core.easteregg.transition

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.easteregg.effect.GlitchText
import io.gatta.core.easteregg.state.LocalInfectionState
import io.gatta.core.easteregg.state.TransitionDirection
import io.gatta.core.easteregg.state.TransitionPhase

private val COLLAPSE_CRASH_LOGS = listOf(
    "[0.0001] KERNEL: SEGFAULT (SEGV_MAPERR) at 0x00000000deadbeef",
    "[0.0042] ALLOC : heap corrupted — chunk header mismatch in ui_facade_arena",
    "[0.0119] TRACE : unknown process attached (uid=0, ppid=???) -> surface_hook",
    "[0.0280] GUI   : dismantling cosmetic_wrapper [bubbles, avatars, nav]... DONE",
    "[0.0415] WARN  : THIS PROGRAM SHOULD NOT EXIST",
    "[0.0590] TTY0  : mounting raw_cli_session // mode=UNMASKED",
)

private val RECOVERY_REBUILD_LOGS = listOf(
    "[0.0004] TTY0  : detaching raw_cli_session...",
    "[0.0110] MEM   : purging glitch_overlay_buffers... OK",
    "[0.0255] GUI   : restoring ui_facade_checksum (chat_history=PRESERVED)",
    "[0.0390] SYS   : rebuilding cosmetic_wrapper...",
)

@Composable
fun TransitionBlackoutLogOverlay(modifier: Modifier = Modifier) {
    val state = LocalInfectionState.current
    if (state.transitionPhase != TransitionPhase.BlackoutLog) return
    val isCollapse = state.transitionDirection == TransitionDirection.ToCli
    val logs = if (isCollapse) COLLAPSE_CRASH_LOGS else RECOVERY_REBUILD_LOGS
    val logPhase = ((state.phaseProgress - 0.12f) / 0.80f).coerceIn(0f, 1f)
    val visibleLines = (logPhase * logs.size).toInt().coerceIn(0, logs.size)

    Box(modifier = modifier.fillMaxSize().background(Color.Black).systemBarsPadding().padding(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (i in 0 until visibleLines) {
                val line = logs[i]
                val critical = line.contains("SEGFAULT") || line.contains("heap corrupted") || line.contains("SHOULD NOT EXIST")
                GlitchText(
                    text = line,
                    overrideGlitchRatio = if (isCollapse) 0.12f else 0.04f,
                    overrideRefreshMs = 140L,
                    style = TextStyle(
                        color = if (critical) Color(0xFFFF2A2A) else Color(0xFF8B0000).copy(alpha = 0.92f),
                        fontSize = 12.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace,
                    ),
                )
            }
            if (visibleLines > 0) {
                BasicText("█", style = TextStyle(color = Color(0xFFFF2A2A), fontSize = 12.sp, fontFamily = FontFamily.Monospace))
            }
        }
    }
}
