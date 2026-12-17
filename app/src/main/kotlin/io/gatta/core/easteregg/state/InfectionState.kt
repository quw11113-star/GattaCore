package io.gatta.core.easteregg.state

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf

const val INFECTION_TRIGGER_TAPS = 7
const val INFECTION_TAP_TIMEOUT_MS = 1_500L

enum class InfectionMode {
    Normal,
    Transition,
    Cli,
}

enum class TransitionDirection {
    ToCli,
    ToNormal,
}

enum class TransitionPhase {
    None,
    Corroding,
    BlackoutLog,
    Rebuilding,
}

enum class CorrosionSlot(val collapseStart: Float, val collapseEnd: Float) {
    TopBar(0.05f, 0.35f),
    Avatar(0.18f, 0.48f),
    ActionButton(0.32f, 0.62f),
    MessageBubble(0.45f, 0.80f),
    InputBar(0.55f, 0.88f),
}

@Immutable
data class InfectionState(
    val mode: InfectionMode = InfectionMode.Normal,
    val infectionLevel: Int = 0,
    val exitTapCount: Int = 0,
    val transitionDirection: TransitionDirection? = null,
    val transitionPhase: TransitionPhase = TransitionPhase.None,
    val phaseProgress: Float = 0f,
    val reducedMotion: Boolean = false,
) {
    val visualParams: InfectionVisualParams
        get() = InfectionStageSpec.resolve(this)
}

@Immutable
data class InfectionVisualParams(
    val glitchRatio: Float = 0f,
    val glitchRefreshMs: Long = 0L,
    val textFlickerProbability: Float = 0f,
    val jitterDp: Float = 0f,
    val redGhostOffsetDp: Float = 0f,
    val redGhostAlpha: Float = 0f,
    val redTintStrength: Float = 0f,
    val cornerScale: Float = 1f,
    val elevationScale: Float = 1f,
    val horizontalTearIntensity: Float = 0f,
    val scanlineAlpha: Float = 0f,
    val showStatusBarLog: Boolean = false,
    val corrosionProgress: Float = 0f,
    val reducedMotion: Boolean = false,
)

val LocalInfectionState = staticCompositionLocalOf { InfectionState() }
val LocalInfectionParams = staticCompositionLocalOf { InfectionVisualParams() }
