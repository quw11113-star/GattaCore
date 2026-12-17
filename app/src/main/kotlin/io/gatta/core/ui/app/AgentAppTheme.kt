package io.gatta.core.ui.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import io.gatta.core.data.model.AppearanceAccentColor
import io.gatta.core.data.model.AppearancePaletteStyle
import io.gatta.core.data.model.AppearanceSettings
import io.gatta.core.data.model.ReadingSettings
import io.gatta.core.ui.components.InstrumentPalettes
import io.gatta.core.ui.components.InstrumentSurfaceMode
import io.gatta.core.ui.components.InstrumentSurfaceStore
import io.gatta.core.ui.components.LocalInstrumentPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle

@Composable
fun AgentAppTheme(
    appearance: AppearanceSettings,
    applyInterfaceScale: Boolean,
    onResolvedDarkModeChange: (Boolean) -> Unit = {},
    reading: ReadingSettings = ReadingSettings(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    // 首帧前同步初始化全局仪器表皮状态，确保状态栏明暗与根色板无闪烁。
    remember(context) {
        InstrumentSurfaceStore.init(context)
        Unit
    }
    val surfaceMode = InstrumentSurfaceStore.mode
    val palette = remember(surfaceMode) { InstrumentPalettes.forMode(surfaceMode) }
    val isDark = surfaceMode != InstrumentSurfaceMode.PAPER
    val colorSchemeMode = if (isDark) ColorSchemeMode.Dark else ColorSchemeMode.Light

    val controller = remember(colorSchemeMode, isDark) {
        ThemeController(
            colorSchemeMode = colorSchemeMode,
            keyColor = null,
            colorSpec = ThemeColorSpec.Spec2025,
            paletteStyle = ThemePaletteStyle.Neutral,
            isDark = isDark,
        )
    }
    val baseColors = controller.currentColors()
    // 将整个 MiuixTheme 根色板统一映射到极简仪器三态调色板，覆盖全部弹窗、输入框、滑块与 35+ 二级页。
    val themedColors = remember(baseColors, palette) {
        val solidBg = if (palette.mode == InstrumentSurfaceMode.VEIL) Color(0xFF0B0D12) else palette.canvas
        baseColors.copy(
            background = solidBg,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.code,
            surfaceContainer = palette.surface,
            surfaceContainerHigh = palette.elevated,
            surfaceContainerHighest = palette.code,
            onSurfaceVariantSummary = palette.textSecondary,
            onSurfaceVariantActions = palette.textSecondary,
            primary = palette.accent,
            onPrimary = Color.White,
            primaryContainer = palette.accentSoft,
            outline = palette.lineStrong,
            dividerLine = palette.lineSubtle,
        )
    }

    // 背景图分析（供 VEIL 壁纸轻纱表皮使用）
    val bgSettings = appearance.backgroundImage
    var bgAnalysis by remember { mutableStateOf<BackgroundImageAnalyzer.AnalysisResult?>(null) }
    LaunchedEffect(bgSettings.enabled, bgSettings.imagePath) {
        bgAnalysis = if (bgSettings.enabled && !bgSettings.imagePath.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                BackgroundImageAnalyzer.analyze(context, bgSettings.imagePath)
            }
        } else {
            null
        }
    }

    // 同步通知 Activity 更新状态栏与导航栏图标明暗（素纸模式自动切黑色状态栏图标）。
    LaunchedEffect(isDark) { onResolvedDarkModeChange(isDark) }

    MiuixTheme(colors = themedColors) {
        val platformDensity = LocalDensity.current
        val appDensity = remember(platformDensity, appearance.interfaceScale, applyInterfaceScale) {
            if (applyInterfaceScale) {
                Density(
                    density = platformDensity.density * appearance.interfaceScale,
                    fontScale = platformDensity.fontScale,
                )
            } else {
                platformDensity
            }
        }
        CompositionLocalProvider(
            LocalInstrumentPalette provides palette,
            LocalAppearanceSettings provides appearance,
            LocalReadingSettings provides reading,
            LocalBlurEnabled provides appearance.blurEnabled,
            LocalTopBarBlurStyle provides appearance.topBarBlurStyle,
            LocalPlatformDensity provides platformDensity,
            LocalDensity provides appDensity,
            LocalBackgroundAnalysis provides bgAnalysis,
        ) {
            content()
        }
    }
}

@Suppress("unused")
private fun AppearancePaletteStyle.toMiuixPaletteStyle(): ThemePaletteStyle = when (this) {
    AppearancePaletteStyle.TONAL_SPOT -> ThemePaletteStyle.TonalSpot
    AppearancePaletteStyle.NEUTRAL -> ThemePaletteStyle.Neutral
    AppearancePaletteStyle.VIBRANT -> ThemePaletteStyle.Vibrant
    AppearancePaletteStyle.EXPRESSIVE -> ThemePaletteStyle.Expressive
    AppearancePaletteStyle.RAINBOW -> ThemePaletteStyle.Rainbow
    AppearancePaletteStyle.FRUIT_SALAD -> ThemePaletteStyle.FruitSalad
    AppearancePaletteStyle.MONOCHROME -> ThemePaletteStyle.Monochrome
    AppearancePaletteStyle.FIDELITY -> ThemePaletteStyle.Fidelity
    AppearancePaletteStyle.CONTENT -> ThemePaletteStyle.Content
}

@Suppress("unused")
private fun AppearanceAccentColor.seedColor(): Color = when (this) {
    AppearanceAccentColor.SYSTEM, AppearanceAccentColor.BLUE -> Color(0xFF3482FF)
    AppearanceAccentColor.PURPLE -> Color(0xFF6750A4)
    AppearanceAccentColor.PINK -> Color(0xFFB0006D)
    AppearanceAccentColor.RED -> Color(0xFFBA1A1A)
    AppearanceAccentColor.ORANGE -> Color(0xFFB65D00)
    AppearanceAccentColor.YELLOW -> Color(0xFF7D5700)
    AppearanceAccentColor.GREEN -> Color(0xFF006D3B)
    AppearanceAccentColor.TEAL -> Color(0xFF006A6A)
}
