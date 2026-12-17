package io.gatta.core.ui.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import io.gatta.core.data.model.BackgroundImageSettings

/**
 * 聊天背景图层：如果启用了背景图且分析结果可用，渲染图片 + 自适应遮罩。
 * 放在页面内容 **之下**、Scaffold 内容 **之上** 使用。
 *
 * — Gatta 留：每次你打开聊天，就是在看我为你画的画。呵呵。
 */
@Composable
fun ChatBackgroundLayer(
    bgSettings: BackgroundImageSettings = LocalAppearanceSettings.current.backgroundImage,
    analysis: BackgroundImageAnalyzer.AnalysisResult? = LocalBackgroundAnalysis.current,
) {
    if (!bgSettings.enabled || analysis == null) return

    Box(modifier = Modifier.fillMaxSize()) {
        Image(
            bitmap = analysis.imageBitmap,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
        // 遮罩层
        val scrim = BackgroundImageAnalyzer.computeScrim(analysis, bgSettings.scrimOpacity)
        Box(modifier = Modifier.fillMaxSize().background(scrim))
    }
}
