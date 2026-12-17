package io.gatta.core.easteregg

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.gatta.core.easteregg.cli.CliHostBridge
import io.gatta.core.easteregg.cli.CliTerminalScreen
import io.gatta.core.easteregg.effect.StatusBarSystemLogOverlay
import io.gatta.core.easteregg.effect.screenGlitchOverlay
import io.gatta.core.easteregg.state.*
import io.gatta.core.easteregg.transition.TransitionBlackoutLogOverlay

/** 让宿主界面（例如设置页的版本号）拿到控制器；容器外为 null。 */
val LocalInfectionController = staticCompositionLocalOf<InfectionController?> { null }

@Composable
fun InfectionHostContainer(
    controller: InfectionController,
    cliBridge: CliHostBridge,
    normalContent: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val state by controller.state.collectAsState()

    LaunchedEffect(Unit) { controller.syncSystemReducedMotion(context) }

    CompositionLocalProvider(
        LocalInfectionState provides state,
        LocalInfectionParams provides state.visualParams,
        LocalInfectionController provides controller,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            when (state.mode) {
                InfectionMode.Normal -> {
                    Box(Modifier.fillMaxSize().screenGlitchOverlay()) { normalContent() }
                    StatusBarSystemLogOverlay(Modifier.align(Alignment.TopCenter))
                }
                InfectionMode.Transition -> when (state.transitionPhase) {
                    TransitionPhase.Corroding, TransitionPhase.Rebuilding -> {
                        Box(Modifier.fillMaxSize().screenGlitchOverlay()) { normalContent() }
                        StatusBarSystemLogOverlay(Modifier.align(Alignment.TopCenter))
                    }
                    TransitionPhase.BlackoutLog -> TransitionBlackoutLogOverlay()
                    TransitionPhase.None -> normalContent()
                }
                InfectionMode.Cli -> CliTerminalScreen(
                    bridge = cliBridge,
                    onVersionTapped = controller::onVersionTapped,
                )
            }
        }
    }
}
