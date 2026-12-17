package io.gatta.core.easteregg.state

import androidx.compose.ui.util.lerp

object InfectionStageSpec {

    fun resolve(state: InfectionState): InfectionVisualParams {
        val raw = when (state.mode) {
            InfectionMode.Normal -> resolveNormal(state.infectionLevel)
            InfectionMode.Transition -> resolveTransition(
                direction = state.transitionDirection ?: TransitionDirection.ToCli,
                phase = state.transitionPhase,
                progress = state.phaseProgress.coerceIn(0f, 1f),
            )
            InfectionMode.Cli -> {
                val cool = state.exitTapCount.toFloat() / INFECTION_TRIGGER_TAPS.toFloat()
                InfectionVisualParams(
                    glitchRatio = 0.16f * (1f - cool * 0.7f),
                    glitchRefreshMs = 220L,
                    textFlickerProbability = 0.02f,
                    redTintStrength = 1f,
                    cornerScale = 0f,
                    elevationScale = 0f,
                    scanlineAlpha = 0.14f * (1f - cool * 0.5f),
                )
            }
        }
        return if (state.reducedMotion) applyReducedMotion(raw) else raw
    }

    private fun resolveNormal(level: Int): InfectionVisualParams = when (level.coerceIn(0, 6)) {
        0 -> InfectionVisualParams()
        1 -> InfectionVisualParams(textFlickerProbability = 0.04f, jitterDp = 1.0f)
        2 -> InfectionVisualParams(textFlickerProbability = 0.08f, jitterDp = 1.8f)
        3 -> InfectionVisualParams(
            glitchRatio = 0.05f, glitchRefreshMs = 260L, textFlickerProbability = 0.10f,
            jitterDp = 2.0f, redGhostOffsetDp = 1.2f, redGhostAlpha = 0.28f,
            redTintStrength = 0.06f, cornerScale = 0.90f, elevationScale = 0.85f, scanlineAlpha = 0.04f,
        )
        4 -> InfectionVisualParams(
            glitchRatio = 0.10f, glitchRefreshMs = 210L, textFlickerProbability = 0.12f,
            jitterDp = 2.4f, redGhostOffsetDp = 2.0f, redGhostAlpha = 0.42f,
            redTintStrength = 0.14f, cornerScale = 0.70f, elevationScale = 0.60f,
            horizontalTearIntensity = 0.10f, scanlineAlpha = 0.08f,
        )
        5 -> InfectionVisualParams(
            glitchRatio = 0.15f, glitchRefreshMs = 170L, textFlickerProbability = 0.15f,
            jitterDp = 2.8f, redGhostOffsetDp = 2.6f, redGhostAlpha = 0.55f,
            redTintStrength = 0.32f, cornerScale = 0.25f, elevationScale = 0.20f,
            horizontalTearIntensity = 0.35f, scanlineAlpha = 0.14f, showStatusBarLog = true,
        )
        else -> InfectionVisualParams(
            glitchRatio = 0.20f, glitchRefreshMs = 140L, textFlickerProbability = 0.18f,
            jitterDp = 3.2f, redGhostOffsetDp = 3.2f, redGhostAlpha = 0.68f,
            redTintStrength = 0.55f, cornerScale = 0f, elevationScale = 0f,
            horizontalTearIntensity = 0.62f, scanlineAlpha = 0.20f, showStatusBarLog = true,
        )
    }

    private fun resolveTransition(
        direction: TransitionDirection,
        phase: TransitionPhase,
        progress: Float,
    ): InfectionVisualParams = when (direction) {
        TransitionDirection.ToCli -> when (phase) {
            TransitionPhase.Corroding -> InfectionVisualParams(
                glitchRatio = lerp(0.20f, 0.80f, progress), glitchRefreshMs = 110L,
                textFlickerProbability = 0.22f, jitterDp = lerp(3.2f, 4.5f, progress),
                redGhostOffsetDp = lerp(3.2f, 4.5f, progress), redGhostAlpha = lerp(0.68f, 0.85f, progress),
                redTintStrength = lerp(0.55f, 0.92f, progress), cornerScale = 0f, elevationScale = 0f,
                horizontalTearIntensity = lerp(0.65f, 0.95f, progress), scanlineAlpha = 0.26f,
                showStatusBarLog = true, corrosionProgress = progress,
            )
            else -> InfectionVisualParams(
                glitchRatio = 0.15f, glitchRefreshMs = 140L, redTintStrength = 1f,
                cornerScale = 0f, elevationScale = 0f, horizontalTearIntensity = 0.18f,
                scanlineAlpha = 0.18f, corrosionProgress = 1f,
            )
        }
        TransitionDirection.ToNormal -> when (phase) {
            TransitionPhase.BlackoutLog -> InfectionVisualParams(
                glitchRatio = 0.12f, glitchRefreshMs = 160L, redTintStrength = 1f,
                cornerScale = 0f, elevationScale = 0f, scanlineAlpha = 0.14f, corrosionProgress = 1f,
            )
            TransitionPhase.Rebuilding -> InfectionVisualParams(
                glitchRatio = lerp(0.65f, 0f, progress), glitchRefreshMs = 150L,
                textFlickerProbability = lerp(0.06f, 0f, progress), jitterDp = lerp(2.0f, 0f, progress),
                redGhostOffsetDp = lerp(2.4f, 0f, progress), redGhostAlpha = lerp(0.45f, 0f, progress),
                redTintStrength = lerp(0.75f, 0f, progress), cornerScale = progress, elevationScale = progress,
                horizontalTearIntensity = lerp(0.35f, 0f, progress), scanlineAlpha = lerp(0.18f, 0f, progress),
                corrosionProgress = 1f - progress,
            )
            else -> InfectionVisualParams()
        }
    }

    private fun applyReducedMotion(params: InfectionVisualParams): InfectionVisualParams =
        params.copy(
            glitchRefreshMs = if (params.glitchRefreshMs > 0L) maxOf(params.glitchRefreshMs, 900L) else 0L,
            textFlickerProbability = 0f,
            jitterDp = 0f,
            horizontalTearIntensity = 0f,
            scanlineAlpha = params.scanlineAlpha * 0.5f,
            reducedMotion = true,
        )
}
