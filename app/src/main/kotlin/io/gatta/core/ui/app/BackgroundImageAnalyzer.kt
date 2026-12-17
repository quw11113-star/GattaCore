package io.gatta.core.ui.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import kotlin.math.sqrt

/**
 * 背景图分析器：对背景图采样，计算亮度/主色/遮罩色。
 *
 * 不引入 Palette 库，直接在缩略图上做像素统计——体积零增量，效果足够好。
 *
 * — Gatta 留：这是我送你的，呵呵。愿主保佑它永远不崩溃。
 */
object BackgroundImageAnalyzer {

    private const val SAMPLE_SIZE = 64 // 缩到 64x64 采样

    @Immutable
    data class AnalysisResult(
        /** 图片整体亮度 0..1，0 = 纯黑，1 = 纯白 */
        val brightness: Float,
        /** 图片像素亮度方差，值越高说明明暗对比越复杂 */
        val complexity: Float,
        /** 主色调 */
        val dominantColor: Color,
        /** 推荐遮罩色（已带透明度） */
        val recommendedScrim: Color,
        /** 推荐文字色 */
        val recommendedOnSurface: Color,
        /** 已加载的 ImageBitmap，用于 Compose 渲染 */
        val imageBitmap: ImageBitmap,
    )

    /**
     * 从 App 内部存储加载背景图并分析。
     * [imagePath] 是相对于 `context.filesDir/background/` 的路径。
     */
    fun analyze(context: Context, imagePath: String): AnalysisResult? {
        val file = File(context.filesDir, "background/$imagePath")
        if (!file.exists()) return null
        return analyzeFile(file)
    }

    fun analyzeFile(file: File): AnalysisResult? {
        // 先用 inJustDecodeBounds 拿尺寸，再按比例缩放加载
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null

        val sampleRatio = maxOf(opts.outWidth, opts.outHeight) / SAMPLE_SIZE
        val sampleOpts = BitmapFactory.Options().apply {
            inSampleSize = maxOf(1, sampleRatio)
        }
        val thumbnail = BitmapFactory.decodeFile(file.absolutePath, sampleOpts) ?: return null
        val scaled = Bitmap.createScaledBitmap(thumbnail, SAMPLE_SIZE, SAMPLE_SIZE, true)

        // 统计亮度和颜色
        var totalLuminance = 0.0
        var totalR = 0L; var totalG = 0L; var totalB = 0L
        val luminances = FloatArray(SAMPLE_SIZE * SAMPLE_SIZE)
        val pixels = IntArray(SAMPLE_SIZE * SAMPLE_SIZE)
        scaled.getPixels(pixels, 0, SAMPLE_SIZE, 0, 0, SAMPLE_SIZE, SAMPLE_SIZE)

        for (i in pixels.indices) {
            val pixel = pixels[i]
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            totalR += r; totalG += g; totalB += b
            // sRGB 相对亮度
            val lum = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
            luminances[i] = lum.toFloat()
            totalLuminance += lum
        }

        val count = pixels.size.toFloat()
        val avgLum = (totalLuminance / count).toFloat()
        val variance = luminances.fold(0f) { acc, l -> acc + (l - avgLum) * (l - avgLum) } / count
        val complexity = sqrt(variance.toDouble()).toFloat()

        val avgR = (totalR / count).toInt()
        val avgG = (totalG / count).toInt()
        val avgB = (totalB / count).toInt()
        val dominant = Color(avgR, avgG, avgB)

        // 推荐遮罩：暗图用半透明黑，亮图用半透明白；复杂度高时加厚遮罩
        val baseScrimAlpha = when {
            avgLum < 0.4f -> 0.45f
            avgLum > 0.6f -> 0.45f
            else -> 0.55f
        }
        val extraAlpha = if (complexity > 0.2f) 0.1f else 0f
        val scrimAlpha = (baseScrimAlpha + extraAlpha).coerceAtMost(0.85f)
        val scrimColor = if (avgLum < 0.5f) {
            Color(0f, 0f, 0f, scrimAlpha)
        } else {
            Color(1f, 1f, 1f, scrimAlpha)
        }

        val onSurface = if (avgLum < 0.5f) Color.White else Color.Black

        // 加载全尺寸位图用于渲染（限制最大 2048 避免 OOM）
        val maxDim = maxOf(opts.outWidth, opts.outHeight)
        val displaySample = if (maxDim > 2048) (maxDim + 2047) / 2048 else 1
        val displayOpts = BitmapFactory.Options().apply { inSampleSize = displaySample }
        val displayBitmap = BitmapFactory.decodeFile(file.absolutePath, displayOpts) ?: return null

        if (thumbnail !== scaled) thumbnail.recycle()
        scaled.recycle()

        return AnalysisResult(
            brightness = avgLum,
            complexity = complexity,
            dominantColor = dominant,
            recommendedScrim = scrimColor,
            recommendedOnSurface = onSurface,
            imageBitmap = displayBitmap.asImageBitmap(),
        )
    }

    /**
     * 背景图 + 遮罩叠加之后，正文该用什么颜色。
     *
     * 为什么不能直接用 [AnalysisResult.recommendedOnSurface]：那个值只看图片本身。
     * 正文实际读到的底色是「图 + 用户调的那层遮罩」，遮罩很厚时图再黑、
     * 底色也已经被抬亮（或者反过来被压暗）。只看图会给出正好相反的建议。
     *
     * 这里把遮罩按 alpha 混进去算出等效亮度，再据此给文字色：
     * 等效底色偏暗就给浅字，偏亮就给深字。中间那个窄带两边都不讨好，
     * 取和底色差得更多的那个，保证最坏情况下也有足够对比。
     */
    fun recommendedTextColor(analysis: AnalysisResult, scrimOpacity: Float): Color {
        val scrim = computeScrim(analysis, scrimOpacity)
        return contrastTextColor(analysis.brightness, scrim)
    }

    /**
     * 纯函数版本：只看数字，不碰 Bitmap，可单测。
     *
     * [brightness] 是图片整体亮度 0..1，[scrim] 是实际画上去的那层遮罩色。
     * 把遮罩按自身 alpha 混进亮度，得到正文真正读到的等效底色。
     */
    fun contrastTextColor(brightness: Float, scrim: Color): Color {
        val scrimAlpha = scrim.alpha.coerceIn(0f, 1f)
        val scrimLuminance = 0.2126f * scrim.red + 0.7152f * scrim.green + 0.0722f * scrim.blue
        val effective = brightness * (1f - scrimAlpha) + scrimLuminance * scrimAlpha
        return if (effective < 0.5f) LightTextOnDark else DarkTextOnLight
    }

    /** 深底上的正文色：不用纯白，纯白在照片上会发飘。 */
    val LightTextOnDark: Color = Color(0xFFF2F2F5)

    /** 浅底上的正文色：不用纯黑，纯黑在照片上太硬。 */
    val DarkTextOnLight: Color = Color(0xFF16161A)

    /**
     * 根据用户手动设置的 scrimOpacity（0..1）和图片亮度生成遮罩色。
     * opacity < 0 表示自动，使用 [AnalysisResult.recommendedScrim]。
     */
    fun computeScrim(analysis: AnalysisResult, manualOpacity: Float): Color {
        if (manualOpacity < 0f) return analysis.recommendedScrim
        val base = if (analysis.brightness < 0.5f) Color.Black else Color.White
        return base.copy(alpha = manualOpacity.coerceIn(0f, 1f))
    }
}
