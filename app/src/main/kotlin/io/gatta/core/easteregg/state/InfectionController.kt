package io.gatta.core.easteregg.state

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class InfectionController(
    private val scope: CoroutineScope,
    private val haptics: InfectionHaptics,
    initialReducedMotion: Boolean = false,
) {
    private val _state = MutableStateFlow(InfectionState(reducedMotion = initialReducedMotion))
    val state: StateFlow<InfectionState> = _state.asStateFlow()

    private var lastTapElapsedMs: Long = 0L
    private var timeoutJob: Job? = null
    private var transitionJob: Job? = null

    fun onVersionTapped() {
        val current = _state.value
        if (current.mode == InfectionMode.Transition) return

        val now = SystemClock.elapsedRealtime()
        val withinWindow = (now - lastTapElapsedMs) in 0L until INFECTION_TAP_TIMEOUT_MS
        lastTapElapsedMs = now

        when (current.mode) {
            InfectionMode.Normal -> handleNormalTap(withinWindow)
            InfectionMode.Cli -> handleCliExitTap(withinWindow)
            InfectionMode.Transition -> Unit
        }
    }

    fun setReducedMotion(enabled: Boolean) {
        _state.update { it.copy(reducedMotion = enabled) }
    }

    fun syncSystemReducedMotion(context: Context) {
        val scale = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        if (scale == 0f) setReducedMotion(true)
    }

    private fun handleNormalTap(withinWindow: Boolean) {
        val prevLevel = if (withinWindow) _state.value.infectionLevel else 0
        val nextLevel = (prevLevel + 1).coerceAtMost(INFECTION_TRIGGER_TAPS)
        if (nextLevel >= INFECTION_TRIGGER_TAPS) {
            timeoutJob?.cancel()
            startCollapseTransition()
            return
        }
        _state.update { it.copy(infectionLevel = nextLevel) }
        if (nextLevel >= 3) haptics.pulseEscalation(nextLevel, _state.value.reducedMotion)
        scheduleTimeoutReset()
    }

    private fun handleCliExitTap(withinWindow: Boolean) {
        val prevCount = if (withinWindow) _state.value.exitTapCount else 0
        val nextCount = (prevCount + 1).coerceAtMost(INFECTION_TRIGGER_TAPS)
        if (nextCount >= INFECTION_TRIGGER_TAPS) {
            timeoutJob?.cancel()
            startRecoveryTransition()
            return
        }
        _state.update { it.copy(exitTapCount = nextCount) }
        if (nextCount >= 4) haptics.pulseSubtleTap(_state.value.reducedMotion)
        scheduleTimeoutReset()
    }

    private fun scheduleTimeoutReset() {
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(INFECTION_TAP_TIMEOUT_MS)
            _state.update { current ->
                when (current.mode) {
                    InfectionMode.Normal -> current.copy(infectionLevel = 0)
                    InfectionMode.Cli -> current.copy(exitTapCount = 0)
                    InfectionMode.Transition -> current
                }
            }
        }
    }

    private fun startCollapseTransition() {
        transitionJob?.cancel()
        transitionJob = scope.launch {
            val reduced = _state.value.reducedMotion
            val corrodeMs = if (reduced) 1_100L else 2_100L
            val blackoutMs = if (reduced) 1_500L else 2_000L

            _state.update {
                it.copy(
                    mode = InfectionMode.Transition,
                    infectionLevel = INFECTION_TRIGGER_TAPS,
                    transitionDirection = TransitionDirection.ToCli,
                    transitionPhase = TransitionPhase.Corroding,
                    phaseProgress = 0f,
                )
            }
            haptics.pulseCollapseStart(reduced)
            animateProgress(corrodeMs, if (reduced) 48L else 24L) { p ->
                _state.update { it.copy(phaseProgress = p) }
            }

            _state.update { it.copy(transitionPhase = TransitionPhase.BlackoutLog, phaseProgress = 0f) }
            haptics.pulseBlackoutHit(reduced)
            animateProgress(blackoutMs, 40L) { p ->
                _state.update { it.copy(phaseProgress = p) }
            }

            _state.update {
                it.copy(
                    mode = InfectionMode.Cli,
                    infectionLevel = INFECTION_TRIGGER_TAPS,
                    exitTapCount = 0,
                    transitionDirection = null,
                    transitionPhase = TransitionPhase.None,
                    phaseProgress = 0f,
                )
            }
        }
    }

    private fun startRecoveryTransition() {
        transitionJob?.cancel()
        transitionJob = scope.launch {
            val reduced = _state.value.reducedMotion
            val logMs = if (reduced) 700L else 950L
            val rebuildMs = if (reduced) 1_200L else 2_150L

            _state.update {
                it.copy(
                    mode = InfectionMode.Transition,
                    exitTapCount = INFECTION_TRIGGER_TAPS,
                    transitionDirection = TransitionDirection.ToNormal,
                    transitionPhase = TransitionPhase.BlackoutLog,
                    phaseProgress = 0f,
                )
            }
            haptics.pulseSubtleTap(reduced)
            animateProgress(logMs, 40L) { p -> _state.update { it.copy(phaseProgress = p) } }

            _state.update { it.copy(transitionPhase = TransitionPhase.Rebuilding, phaseProgress = 0f) }
            animateProgress(rebuildMs, if (reduced) 48L else 24L) { p ->
                _state.update { it.copy(phaseProgress = p) }
            }

            _state.update {
                it.copy(
                    mode = InfectionMode.Normal,
                    infectionLevel = 0,
                    exitTapCount = 0,
                    transitionDirection = null,
                    transitionPhase = TransitionPhase.None,
                    phaseProgress = 0f,
                )
            }
            haptics.pulseSubtleTap(reduced)
        }
    }

    private suspend fun animateProgress(durationMs: Long, stepMs: Long, onProgress: (Float) -> Unit) {
        val start = SystemClock.elapsedRealtime()
        while (true) {
            val p = ((SystemClock.elapsedRealtime() - start).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            onProgress(p)
            if (p >= 1f) break
            delay(stepMs)
        }
    }
}

class InfectionHaptics(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    fun pulseEscalation(level: Int, reducedMotion: Boolean) {
        if (reducedMotion || vibrator?.hasVibrator() != true) return
        val timings = when (level) {
            3 -> longArrayOf(0, 12)
            4 -> longArrayOf(0, 18)
            5 -> longArrayOf(0, 18, 32, 18)
            else -> longArrayOf(0, 16, 26, 22, 26, 28)
        }
        val amps = when (level) {
            3 -> intArrayOf(0, 50)
            4 -> intArrayOf(0, 80)
            5 -> intArrayOf(0, 95, 0, 115)
            else -> intArrayOf(0, 110, 0, 130, 0, 165)
        }
        vibrateWaveform(timings, amps)
    }

    fun pulseCollapseStart(reducedMotion: Boolean) {
        if (vibrator?.hasVibrator() != true) return
        if (reducedMotion) { pulseSubtleTap(false); return }
        vibrateWaveform(longArrayOf(0, 28, 45, 22, 35, 40, 50, 25), intArrayOf(0, 130, 0, 155, 0, 185, 0, 120))
    }

    fun pulseBlackoutHit(reducedMotion: Boolean) {
        if (reducedMotion || vibrator?.hasVibrator() != true) return
        vibrateOneShot(38L, 200)
    }

    fun pulseSubtleTap(reducedMotion: Boolean) {
        if (vibrator?.hasVibrator() != true) return
        vibrateOneShot(if (reducedMotion) 10L else 14L, 65)
    }

    private fun vibrateOneShot(durationMs: Long, amplitude: Int) = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator?.vibrate(VibrationEffect.createOneShot(durationMs, amplitude))
        } else {
            @Suppress("DEPRECATION") vibrator?.vibrate(durationMs)
        }
    }

    private fun vibrateWaveform(timings: LongArray, amplitudes: IntArray) = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator?.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
        } else {
            @Suppress("DEPRECATION") vibrator?.vibrate(timings, -1)
        }
    }
}
