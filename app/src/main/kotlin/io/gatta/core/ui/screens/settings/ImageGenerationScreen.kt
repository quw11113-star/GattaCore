package io.gatta.core.ui.screens.settings

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.gatta.core.agent.tool.AgentImageGenerationTool
import io.gatta.core.data.datastore.SettingsDataStore
import io.gatta.core.data.model.ImageGenerationSettings
import io.gatta.core.ui.components.GattaPreference
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaWindowSpinnerPreference
import io.gatta.core.ui.components.MiuixScaffoldPage
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 生图模型设置。
 *
 * 为什么单独一栏、而不是复用「模型服务」：生图模型走 `/v1/images/generations`，
 * 不接受 `/v1/chat/completions`，所以它在对话服务商的模型目录里会被过滤掉——
 * 用户看到的现象就是「模型列表里根本没有生图模型」。
 * 这里给一条独立的地址 + 密钥，绕开那层过滤。
 */
@Composable
internal fun ImageGenerationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tool = remember { AgentImageGenerationTool(context) }

    var loaded by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf(ImageGenerationSettings.DEFAULT_SIZE) }
    var baseUrl by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var modelId by remember { mutableStateOf<String?>(null) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var keyVisible by remember { mutableStateOf(false) }
    var probing by remember { mutableStateOf(false) }
    var probeMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val saved = SettingsDataStore.imageGenerationSettings()
        baseUrl = saved.baseUrl
        apiKey = saved.apiKey
        size = saved.size
        modelId = saved.modelId
        models = saved.knownModels
        loaded = true
    }

    fun persist(
        nextBase: String = baseUrl,
        nextKey: String = apiKey,
        nextSize: String = size,
        nextModel: String? = modelId,
        nextModels: List<String> = models,
    ) {
        scope.launch {
            SettingsDataStore.setImageGenerationSettings(
                ImageGenerationSettings(
                    providerId = null,
                    modelId = nextModel,
                    size = nextSize,
                    baseUrl = nextBase,
                    apiKey = nextKey,
                    knownModels = nextModels,
                ),
            )
        }
    }

    fun probe() {
        if (probing) return
        probing = true
        probeMessage = null
        scope.launch {
            val result = tool.probeModels(baseUrl, apiKey)
            if (result.ok) {
                models = result.models
                val chosen = modelId?.takeIf { it in result.models } ?: result.models.firstOrNull()
                modelId = chosen
                probeMessage = AppStrings.get(R.string.igs_000, result.models.size)
                persist(nextModel = chosen, nextModels = result.models)
            } else {
                probeMessage = result.error ?: AppStrings.get(R.string.igs_001)
            }
            probing = false
        }
    }

    MiuixScaffoldPage(title = AppStrings.get(R.string.igs_002), onBack = onBack) {
        item(key = "intro") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Text(
                    AppStrings.get(R.string.igs_003) +
                        AppStrings.get(R.string.igs_004),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }

        item(key = "title-service") { GattaPreferenceGroupTitle(AppStrings.get(R.string.igs_005)) }
        item(key = "service") {
            GattaPreferenceGroup {
                Column(Modifier.padding(16.dp)) {
                    TextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = AppStrings.get(R.string.igs_006),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(12.dp))
                    TextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = AppStrings.get(R.string.igs_007),
                        singleLine = true,
                        visualTransformation =
                            if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { keyVisible = !keyVisible }) {
                                Icon(
                                    imageVector =
                                        if (keyVisible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                                    contentDescription = if (keyVisible) AppStrings.get(R.string.igs_008) else AppStrings.get(R.string.igs_009),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        item(key = "probe") {
            GattaPreferenceGroup {
                GattaPreference(
                    title = if (probing) AppStrings.get(R.string.igs_010) else AppStrings.get(R.string.igs_011),
                    summary = probeMessage ?: models.size.takeIf { it > 0 }?.let { AppStrings.get(R.string.igs_012, it) },
                    enabled = !probing && baseUrl.isNotBlank() && apiKey.isNotBlank(),
                    onClick = { probe() },
                )
            }
        }

        if (models.isNotEmpty()) {
            item(key = "title-model") { GattaPreferenceGroupTitle(AppStrings.get(R.string.igs_013)) }
            item(key = "model") {
                val spinnerIndex = models.indexOf(modelId).takeIf { it >= 0 } ?: 0
                GattaPreferenceGroup {
                    GattaWindowSpinnerPreference(
                        title = AppStrings.get(R.string.igs_014),
                        items = models.map { DropdownItem(text = it) },
                        selectedIndex = spinnerIndex,
                        summary = modelId ?: models.firstOrNull(),
                        onSelectedIndexChange = { index ->
                            val chosen = models.getOrNull(index)
                            if (chosen != null) {
                                modelId = chosen
                                persist(nextModel = chosen)
                            }
                        },
                    )
                }
            }
        }

        item(key = "title-size") { GattaPreferenceGroupTitle(AppStrings.get(R.string.igs_015)) }
        item(key = "size") {
            val sizeIndex = ImageGenerationSettings.SIZE_CHOICES.indexOf(size).takeIf { it >= 0 } ?: 0
            GattaPreferenceGroup {
                GattaWindowSpinnerPreference(
                    title = AppStrings.get(R.string.igs_016),
                    items = ImageGenerationSettings.SIZE_CHOICES.map { DropdownItem(text = it) },
                    selectedIndex = sizeIndex,
                    summary = size,
                    onSelectedIndexChange = { index ->
                        val chosen = ImageGenerationSettings.SIZE_CHOICES.getOrNull(index)
                        if (chosen != null) {
                            size = chosen
                            persist(nextSize = chosen)
                        }
                    },
                )
                GattaPreferenceDivider()
                GattaPreference(
                    title = AppStrings.get(R.string.igs_017),
                    summary = if (loaded) AppStrings.get(R.string.igs_018) else AppStrings.get(R.string.igs_019),
                    enabled = loaded,
                    onClick = { persist() },
                )
            }
        }

        item(key = "note") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Text(
                    AppStrings.get(R.string.igs_020) +
                        AppStrings.get(R.string.igs_021),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}
