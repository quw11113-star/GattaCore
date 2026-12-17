package io.gatta.core.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.data.model.AppearanceSettings
import io.gatta.core.data.model.BackgroundImageSettings
import io.gatta.core.data.repository.AppearanceSettingsRepository
import io.gatta.core.ui.app.BackgroundImageAnalyzer
import io.gatta.core.ui.app.LocalAppearanceSettings
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaSwitchPreference
import io.gatta.core.ui.components.MiuixScaffoldPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

@Composable
internal fun BackgroundImageSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val appearance = LocalAppearanceSettings.current
    val coroutineScope = rememberCoroutineScope()
    val bgSettings = appearance.backgroundImage

    var analysis by remember { mutableStateOf<BackgroundImageAnalyzer.AnalysisResult?>(null) }
    var scrimDraft by remember(bgSettings.scrimOpacity) {
        mutableFloatStateOf(if (bgSettings.scrimOpacity < 0f) -1f else bgSettings.scrimOpacity * 100f)
    }

    // 分析当前背景图
    LaunchedEffect(bgSettings.imagePath) {
        analysis = if (!bgSettings.imagePath.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                BackgroundImageAnalyzer.analyze(context, bgSettings.imagePath)
            }
        } else null
    }

    fun update(transform: (AppearanceSettings) -> AppearanceSettings) {
        coroutineScope.launch { AppearanceSettingsRepository.update(transform) }
    }

    // 图片选择器
    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch(Dispatchers.IO) {
            val bgDir = File(context.filesDir, "background")
            bgDir.mkdirs()
            val oldFile = bgSettings.imagePath?.let { File(bgDir, it) }
            val fileName = "bg_${UUID.randomUUID()}.jpg"
            val dest = File(bgDir, fileName)
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
                if (!dest.exists() || dest.length() == 0L) return@launch
                AppearanceSettingsRepository.update { it.copy(backgroundImage = it.backgroundImage.copy(
                    enabled = true,
                    imagePath = fileName,
                )) }
                oldFile?.takeIf { it != dest }?.delete()
            } catch (_: Exception) {
                dest.delete()
            }
        }
    }

    MiuixScaffoldPage(
        title = stringResource(R.string.appearance_bg_title),
        onBack = onBack,
    ) {
        // ── 预览区 ──
        item(key = "bg_preview") {
            Box(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 16.dp)
                    .fillMaxWidth()
                    .aspectRatio(9f / 16f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                val currentAnalysis = analysis
                if (currentAnalysis != null) {
                    Image(
                        bitmap = currentAnalysis.imageBitmap,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                    // 遮罩
                    val scrimColor = BackgroundImageAnalyzer.computeScrim(
                        currentAnalysis,
                        if (scrimDraft < 0f) -1f else scrimDraft / 100f,
                    )
                    Box(modifier = Modifier.fillMaxSize().background(scrimColor))
                    // 示意文字
                    Column(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.Bottom,
                    ) {
                        Text(
                            text = stringResource(R.string.appearance_bg_preview_hint),
                            color = currentAnalysis.recommendedOnSurface,
                            fontSize = MiuixTheme.textStyles.title4.fontSize,
                        )
                    }
                } else {
                    Text(
                        text = stringResource(R.string.appearance_bg_empty),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        fontSize = MiuixTheme.textStyles.body2.fontSize,
                    )
                }
            }
        }

        // ── 设置组 ──
        item(key = "bg_settings_title") {
            GattaPreferenceGroupTitle(text = stringResource(R.string.appearance_bg_group_settings))
        }
        item(key = "bg_settings_card") {
            GattaPreferenceGroup(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                GattaSwitchPreference(
                    title = stringResource(R.string.appearance_bg_enabled),
                    summary = stringResource(R.string.appearance_bg_enabled_summary),
                    checked = bgSettings.enabled,
                    onCheckedChange = { enabled ->
                        update { it.copy(backgroundImage = it.backgroundImage.copy(enabled = enabled)) }
                    },
                )
                GattaPreferenceDivider(hasLeading = false)
                GattaArrowPreference(
                    title = stringResource(R.string.appearance_bg_select_image),
                    summary = if (bgSettings.imagePath != null)
                        stringResource(R.string.appearance_bg_image_set)
                    else
                        stringResource(R.string.appearance_bg_image_none),
                    onClick = { imagePicker.launch("image/*") },
                )
                if (bgSettings.imagePath != null) {
                    GattaPreferenceDivider(hasLeading = false)
                    GattaArrowPreference(
                        title = stringResource(R.string.appearance_bg_scrim),
                        summary = if (scrimDraft < 0f)
                            stringResource(R.string.appearance_bg_scrim_auto)
                        else
                            "${scrimDraft.roundToInt()}%",
                        endActions = {
                            Text(
                                text = if (scrimDraft < 0f) stringResource(R.string.appearance_bg_scrim_auto_short) else "${scrimDraft.roundToInt()}%",
                                fontSize = MiuixTheme.textStyles.body2.fontSize,
                                color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                            )
                        },
                        bottomAction = {
                            Slider(
                                value = if (scrimDraft < 0f) 50f else scrimDraft.coerceIn(0f, 100f),
                                onValueChange = { scrimDraft = it },
                                modifier = Modifier.fillMaxWidth(),
                                valueRange = 0f..100f,
                                onValueChangeFinished = {
                                    val opacity = scrimDraft / 100f
                                    update { it.copy(backgroundImage = it.backgroundImage.copy(scrimOpacity = opacity)) }
                                },
                            )
                        },
                        onClick = {
                            // 点击标题切换自动/手动
                            if (scrimDraft >= 0f) {
                                scrimDraft = -1f
                                update { it.copy(backgroundImage = it.backgroundImage.copy(scrimOpacity = -1f)) }
                            } else {
                                scrimDraft = 50f
                                update { it.copy(backgroundImage = it.backgroundImage.copy(scrimOpacity = 0.5f)) }
                            }
                        },
                    )
                    GattaPreferenceDivider(hasLeading = false)
                    GattaArrowPreference(
                        title = stringResource(R.string.appearance_bg_clear),
                        summary = stringResource(R.string.appearance_bg_clear_summary),
                        onClick = {
                            coroutineScope.launch(Dispatchers.IO) {
                                bgSettings.imagePath?.let { old ->
                                    File(context.filesDir, "background/$old").delete()
                                }
                            }
                            update { it.copy(backgroundImage = BackgroundImageSettings()) }
                            analysis = null
                        },
                    )
                }
            }
        }
    }
}
