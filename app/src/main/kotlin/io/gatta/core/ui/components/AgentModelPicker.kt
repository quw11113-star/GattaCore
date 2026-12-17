package io.gatta.core.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.ui.model.AgentModelPickerUiState
import io.gatta.core.ui.model.formatCompactTokenCount
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

/**
 * 对话输入坞内的模型切换胶囊：遵循 LocalInstrumentPalette，点击拉起可搜索仪器抽屉。
 */
@Composable
internal fun AgentModelPickerButton(
    state: AgentModelPickerUiState,
    isStreaming: Boolean,
    onModelSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
    onManageProviders: () -> Unit = {},
) {
    val palette = LocalInstrumentPalette.current
    var showSheet by remember { mutableStateOf(false) }
    val selectedModel = state.selectedModel
    val enabled = !isStreaming && !state.isChanging && state.providerGroups.isNotEmpty()
    LaunchedEffect(enabled) { if (!enabled) showSheet = false }

    val currentModel = selectedModel?.displayName ?: stringResource(R.string.model_not_selected)
    val description = stringResource(R.string.model_switch_current, currentModel)

    Row(
        modifier = modifier
            .heightIn(min = 34.dp)
            .clip(CircleShape)
            .background(palette.surface)
            .border(0.75.dp, palette.lineSubtle, CircleShape)
            .clickable(enabled = enabled, role = Role.Button) { showSheet = true }
            .semantics { contentDescription = description }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(if (selectedModel != null) palette.ok else palette.textMuted),
        )
        Text(
            text = currentModel,
            style = InstrumentType.monoBody,
            color = if (enabled) palette.textPrimary else palette.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 128.dp).weight(1f, fill = false),
        )
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = palette.textMuted,
        )
    }

    val sheetModels = remember(state.providerGroups, selectedModel?.id) {
        state.providerGroups.flatMap { group ->
            group.models.map { model ->
                InstrumentModelOption(
                    id = model.id,
                    displayName = model.displayName,
                    providerName = group.providerName,
                    metaLine = model.contextWindow?.let { "CTX ${formatCompactTokenCount(it)}" }.orEmpty(),
                    isSelected = model.id == selectedModel?.id,
                )
            }
        }
    }

    InstrumentModelPickerSheet(
        visible = showSheet,
        models = sheetModels,
        onSelect = { modelId ->
            showSheet = false
            if (enabled && modelId != selectedModel?.id) onModelSelected(modelId)
        },
        onManageProviders = {
            showSheet = false
            onManageProviders()
        },
        onDismiss = { showSheet = false },
    )
}

@Composable
internal fun ModelBrandMark(
    modelId: String?,
    sourceType: String?,
    size: Dp,
) {
    val palette = LocalInstrumentPalette.current
    val logo = modelOrProviderBrandLogoRes(modelId, sourceType)
    if (logo != null) {
        Image(
            painter = painterResource(logo),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .size(size)
                .clip(CircleShape),
        )
    } else {
        Box(
            modifier = Modifier
                .size(size)
                .background(palette.accentSoft, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Dns,
                contentDescription = null,
                modifier = Modifier.size(size * 0.56f),
                tint = palette.accent,
            )
        }
    }
}
