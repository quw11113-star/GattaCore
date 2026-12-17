package io.gatta.core.ui.app

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.Density
import io.gatta.core.data.model.AppearanceSettings
import io.gatta.core.data.model.AppearanceTopBarBlurStyle

internal val LocalAppearanceSettings = staticCompositionLocalOf { AppearanceSettings() }
/** 当前阅读设置。聊天正文按它渲染字号、行高与最大宽度。 */
internal val LocalReadingSettings = staticCompositionLocalOf { io.gatta.core.data.model.ReadingSettings() }
internal val LocalBlurEnabled = staticCompositionLocalOf { true }
internal val LocalTopBarBlurStyle = staticCompositionLocalOf { AppearanceTopBarBlurStyle.GAUSSIAN }
internal val LocalPlatformDensity = staticCompositionLocalOf<Density?> { null }

/** 当前已加载的背景图分析结果，null 表示无背景图。 */
internal val LocalBackgroundAnalysis = staticCompositionLocalOf<BackgroundImageAnalyzer.AnalysisResult?> { null }
