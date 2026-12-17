package io.gatta.core.easteregg.effect

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import io.gatta.core.easteregg.state.LocalInfectionParams
import kotlin.math.ceil
import kotlin.random.Random
import kotlinx.coroutines.delay

private const val GLITCH_ALPHABET = "░▒▓█╬╠╣╳Ø∆§¤†‡¿¡01#@%&*!?"

@Composable
fun GlitchText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyle.Default,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    overrideGlitchRatio: Float? = null,
    overrideRefreshMs: Long? = null,
    glitchColor: Color = Color(0xFFFF2A2A),
    enableFlicker: Boolean = true,
) {
    val params = LocalInfectionParams.current
    val ratio = (overrideGlitchRatio ?: params.glitchRatio).coerceIn(0f, 0.92f)
    val baseRefreshMs = overrideRefreshMs ?: params.glitchRefreshMs
    val effectiveRefreshMs = when {
        ratio <= 0f -> 0L
        params.reducedMotion -> maxOf(baseRefreshMs, 950L)
        else -> baseRefreshMs.coerceAtLeast(100L)
    }
    val flickerProb = if (enableFlicker && !params.reducedMotion) params.textFlickerProbability else 0f

    var seed by remember(text) { mutableLongStateOf(text.hashCode().toLong()) }
    var flickerAlpha by remember { mutableFloatStateOf(1f) }

    LaunchedEffect(text, ratio, effectiveRefreshMs) {
        if (ratio <= 0f || effectiveRefreshMs <= 0L) return@LaunchedEffect
        while (true) {
            delay(effectiveRefreshMs)
            seed += 31L
        }
    }

    LaunchedEffect(flickerProb) {
        flickerAlpha = 1f
        if (flickerProb <= 0f) return@LaunchedEffect
        val rng = Random(System.nanoTime())
        while (true) {
            delay(rng.nextLong(220L, 680L))
            if (rng.nextFloat() < flickerProb) {
                flickerAlpha = 0.22f
                delay(32L)
                flickerAlpha = 1f
            }
        }
    }

    val annotated = remember(text, ratio, seed, glitchColor) {
        buildGlitchedAnnotatedString(text, ratio, seed, glitchColor)
    }

    BasicText(
        text = annotated,
        modifier = modifier.graphicsLayer { alpha = flickerAlpha },
        style = style,
        maxLines = maxLines,
        overflow = overflow,
    )
}

fun buildGlitchedAnnotatedString(
    source: String,
    ratio: Float,
    seed: Long,
    glitchColor: Color,
): AnnotatedString {
    if (ratio <= 0.001f || source.isEmpty()) return AnnotatedString(source)
    val rng = Random(seed)
    val candidates = ArrayList<Int>(source.length)
    for (i in source.indices) if (!source[i].isWhitespace()) candidates.add(i)
    if (candidates.isEmpty()) return AnnotatedString(source)

    val target = ceil(candidates.size * ratio).toInt().coerceIn(1, candidates.size)
    val mutated = HashSet<Int>(target * 2)
    while (mutated.size < target) mutated.add(candidates[rng.nextInt(candidates.size)])

    val glitchSpan = SpanStyle(color = glitchColor, fontFamily = FontFamily.Monospace)
    return buildAnnotatedString {
        var i = 0
        while (i < source.length) {
            if (i in mutated) {
                val start = i
                while (i < source.length && i in mutated) i++
                withStyle(glitchSpan) {
                    repeat(i - start) { append(GLITCH_ALPHABET[rng.nextInt(GLITCH_ALPHABET.length)]) }
                }
            } else {
                val start = i
                while (i < source.length && i !in mutated) i++
                append(source, start, i)
            }
        }
    }
}
