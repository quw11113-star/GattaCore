package io.gatta.core.ui.components

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import io.gatta.core.R
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

// =============================================================================
// 1. 全局表皮持久化仓库（跨 5 大分区与重启持久生效）
// =============================================================================

internal object InstrumentSurfaceStore {
    private const val PREF_NAME = "instrument_surface_prefs"
    private const val KEY_MODE = "surface_mode"

    var mode by mutableStateOf(InstrumentSurfaceMode.INK)
        private set

    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val saved = context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MODE, null)
        mode = InstrumentSurfaceMode.entries.firstOrNull { it.name == saved }
            ?: InstrumentSurfaceMode.INK
    }

    fun set(context: Context, target: InstrumentSurfaceMode) {
        mode = target
        context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, target.name)
            .apply()
    }

    fun cycle(context: Context) {
        val next = when (mode) {
            InstrumentSurfaceMode.INK -> InstrumentSurfaceMode.PAPER
            InstrumentSurfaceMode.PAPER -> InstrumentSurfaceMode.VEIL
            InstrumentSurfaceMode.VEIL -> InstrumentSurfaceMode.INK
        }
        set(context, next)
    }

    @StringRes
    fun displayNameRes(target: InstrumentSurfaceMode): Int = when (target) {
        InstrumentSurfaceMode.INK -> R.string.instrument_surface_ink
        InstrumentSurfaceMode.PAPER -> R.string.instrument_surface_paper
        InstrumentSurfaceMode.VEIL -> R.string.instrument_surface_veil
    }

    fun displayName(context: Context, target: InstrumentSurfaceMode): String =
        context.getString(displayNameRes(target))
}

// =============================================================================
// 2. 全应用统一排版规范（等宽数字与发丝标尺）
// =============================================================================

internal object InstrumentType {
    val sectionHeader = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.3.sp,
    )
    val label = TextStyle(
        fontSize = 12.5.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.1.sp,
    )
    val caption = TextStyle(
        fontSize = 11.sp,
    )
    val monoBadge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 9.5.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp,
        fontFeatureSettings = "tnum",
    )
    val monoBody = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    )
    val monoCaption = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 10.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum",
    )
    val rowTitle = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
    )
    val cardTitle = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

// =============================================================================
// 3. 全局底部 5 分区精密仪器导航栏（替换 NextSkeletonApp 中的旧 BottomItem）
// =============================================================================

enum class InstrumentNavTab(@StringRes val labelRes: Int, val icon: ImageVector) {
    CHAT(R.string.instrument_nav_chat, Icons.Rounded.ChatBubbleOutline),
    WORK(R.string.instrument_nav_work, Icons.Rounded.Terminal),
    ABILITY(R.string.instrument_nav_ability, Icons.Rounded.Build),
    MEMORY(R.string.instrument_nav_memory, Icons.Rounded.Memory),
    SETTINGS(R.string.instrument_nav_settings, Icons.Rounded.Settings),
}

@Composable
internal fun InstrumentSectionBottomBar(
    selected: InstrumentNavTab,
    onSelect: (InstrumentNavTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.headerBg)
            .navigationBarsPadding(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(palette.lineSubtle),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            InstrumentNavTab.entries.forEach { tab ->
                val isSelected = tab == selected
                val tabLabel = stringResource(tab.labelRes)
                val tint by animateColorAsState(
                    targetValue = if (isSelected) palette.accent else palette.textMuted,
                    animationSpec = tween(160),
                    label = "nav_tab_tint",
                )
                val pillBg by animateColorAsState(
                    targetValue = if (isSelected) palette.accentSoft else Color.Transparent,
                    animationSpec = tween(160),
                    label = "nav_tab_bg",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 3.dp, vertical = 5.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(pillBg)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(tab)
                        }
                        .padding(vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tabLabel,
                        modifier = Modifier.size(18.dp),
                        tint = tint,
                    )
                    Text(
                        text = tabLabel,
                        style = InstrumentType.monoCaption.copy(
                            fontSize = 9.5.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = tint,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

// =============================================================================
// 4. 全应用二级页统一仪器顶栏（内置 statusBarsPadding 防重叠）
// =============================================================================

@Composable
internal fun InstrumentSubpageTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    elevated: Boolean = true,
    rightAction: (@Composable RowScope.() -> Unit)? = null,
) {
    val palette = LocalInstrumentPalette.current
    val backInteraction = remember { MutableInteractionSource() }
    val dividerAlpha by animateFloatAsState(
        targetValue = if (elevated) 1f else 0f,
        animationSpec = tween(180, easing = InstrumentMotion.Emphasized),
        label = "subpage_topbar_divider",
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(top = 2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.widthIn(min = 42.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .pressScale(backInteraction)
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = backInteraction,
                            indication = null,
                            onClick = onBack,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                        modifier = Modifier.size(19.dp),
                        tint = palette.textPrimary,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = title,
                    style = TextStyle(fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = InstrumentType.caption.copy(fontSize = 10.5.sp, lineHeight = 13.sp),
                        color = palette.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                modifier = Modifier.widthIn(min = 42.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (rightAction != null) {
                    rightAction()
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .graphicsLayer { alpha = dividerAlpha }
                .background(palette.lineSubtle),
        )
    }
}

// =============================================================================
// 5. 通用精密仪器基础原语（分组头 / 卡片 / 设置行 / 硬件开关 / 指标卡 / 分段切换）
// =============================================================================

@Composable
internal fun InstrumentSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailingText: String? = null,
    onTrailingClick: (() -> Unit)? = null,
) {
    val palette = LocalInstrumentPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = InstrumentType.sectionHeader,
            color = palette.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!trailingText.isNullOrBlank()) {
            Text(
                text = trailingText,
                style = InstrumentType.sectionHeader,
                color = if (onTrailingClick != null) palette.accent else palette.textSecondary,
                modifier = if (onTrailingClick != null) {
                    Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onTrailingClick)
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                } else {
                    Modifier
                },
            )
        }
    }
}

@Composable
internal fun InstrumentCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    cornerRadius: Dp = 18.dp,
    contentPadding: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    val shape = RoundedCornerShape(cornerRadius)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .instrumentSurface(
                shape = shape,
                elevation = InstrumentElevation.Raised,
                borderColor = if (highlighted) palette.accent.copy(alpha = 0.55f) else null,
            )
            .padding(contentPadding),
        content = content,
    )
}

@Composable
internal fun InstrumentGroupedList(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .instrumentSurface(
                shape = shape,
                elevation = InstrumentElevation.Raised,
            ),
        content = content,
    )
}

@Composable
internal fun InstrumentHairlineDivider(
    modifier: Modifier = Modifier,
    horizontalInset: Dp = 14.dp,
) {
    val palette = LocalInstrumentPalette.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalInset)
            .height(0.5.dp)
            .background(palette.lineSubtle),
    )
}

@Composable
internal fun InstrumentSettingRow(
    title: String,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    statusDotColor: Color? = null,
    trailingText: String? = null,
    showChevron: Boolean = onClick != null,
    trailingContent: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (statusDotColor != null) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(statusDotColor),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = InstrumentType.rowTitle,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = InstrumentType.caption,
                    color = palette.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailingContent != null) {
            trailingContent()
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (!trailingText.isNullOrBlank()) {
                    Text(
                        text = trailingText,
                        style = InstrumentType.caption,
                        color = palette.textSecondary,
                        maxLines = 1,
                    )
                }
                if (showChevron) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = palette.textMuted,
                    )
                }
            }
        }
    }
}

/**
 * 精密硬件拨动开关（朱红激活态 + 弹簧位移 + 触觉反馈）
 */
@Composable
internal fun InstrumentToggleSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val palette = LocalInstrumentPalette.current
    val haptic = LocalHapticFeedback.current
    val trackColor by animateColorAsState(
        targetValue = if (checked) palette.accentSoft else palette.code,
        animationSpec = tween(180, easing = InstrumentMotion.Emphasized),
        label = "switch_track",
    )
    val borderColor by animateColorAsState(
        targetValue = if (checked) palette.accent else palette.lineStrong,
        animationSpec = tween(180, easing = InstrumentMotion.Emphasized),
        label = "switch_border",
    )
    val knobColor by animateColorAsState(
        targetValue = if (checked) palette.accent else palette.textSecondary,
        animationSpec = tween(180, easing = InstrumentMotion.Emphasized),
        label = "switch_knob",
    )
    val knobOffset by animateDpAsState(
        targetValue = if (checked) 17.dp else 0.dp,
        animationSpec = InstrumentMotion.soft(),
        label = "switch_offset",
    )

    Box(
        modifier = modifier
            .width(40.dp)
            .height(22.dp)
            .clip(CircleShape)
            .background(trackColor)
            .border(1.dp, borderColor, CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = knobOffset)
                .size(16.dp)
                .clip(CircleShape)
                .background(knobColor),
        )
    }
}

@Composable
internal fun InstrumentStatusBadge(
    text: String,
    accent: Boolean = false,
    ok: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    val bg = when {
        accent -> palette.accentSoft
        ok -> palette.ok.copy(alpha = 0.14f)
        else -> palette.code
    }
    val fg = when {
        accent -> palette.accent
        ok -> palette.ok
        else -> palette.textSecondary
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(0.5.dp, fg.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(
            text = text.uppercase(),
            style = InstrumentType.monoBadge,
            color = fg,
            maxLines = 1,
        )
    }
}

@Composable
internal fun InstrumentMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    valueColor: Color? = null,
    onClick: (() -> Unit)? = null,
) {
    val palette = LocalInstrumentPalette.current
    Column(
        modifier = modifier
            .instrumentSurface(
                shape = RoundedCornerShape(16.dp),
                elevation = InstrumentElevation.Raised,
            )
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = InstrumentType.sectionHeader.copy(fontSize = 11.sp),
            color = palette.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            style = InstrumentType.monoBody.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold),
            color = valueColor ?: palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!caption.isNullOrBlank()) {
            Text(
                text = caption,
                style = InstrumentType.caption,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun InstrumentSegmentedTabs(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(palette.code)
            .border(0.75.dp, palette.lineSubtle, CircleShape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEachIndexed { index, title ->
            val active = index == selectedIndex
            val bg by animateColorAsState(
                targetValue = if (active) palette.elevated else Color.Transparent,
                animationSpec = InstrumentMotion.soft(),
                label = "seg_tab_bg",
            )
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(bg)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect(index)
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = title,
                    style = InstrumentType.label.copy(
                        fontSize = 11.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (active) palette.textPrimary else palette.textSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 等宽圆角分段切换条（用于页面顶部双标签/多标签切换，如 Provider 详情的「连接 / 模型」与工具页视图）。
 *
 * 替代 Miuix TabRow：Miuix TabRow 外层底板是直角 RectangleShape，在当前页面配色下未选中一侧
 * 会露出两个尖角；这里统一用圆角外槽 + 圆角滑块胶囊，兼容 INK / PAPER / VEIL 三种表皮。
 */
@Composable
internal fun GattaSegmentedTabRow(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    val haptic = LocalHapticFeedback.current
    val outerShape = RoundedCornerShape(14.dp)
    val itemShape = RoundedCornerShape(11.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(outerShape)
            .background(palette.code)
            .border(0.75.dp, palette.lineSubtle, outerShape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEachIndexed { index, title ->
            val active = index == selectedIndex
            val bg by animateColorAsState(
                targetValue = if (active) palette.elevated else Color.Transparent,
                animationSpec = InstrumentMotion.soft(),
                label = "seg_tab_row_bg",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(itemShape)
                    .background(bg)
                    .then(
                        if (active) {
                            Modifier.border(0.5.dp, palette.lineSubtle, itemShape)
                        } else {
                            Modifier
                        },
                    )
                    .clickable {
                        if (!active) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(index)
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = title,
                    style = InstrumentType.label.copy(
                        fontSize = 13.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (active) palette.textPrimary else palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun InstrumentTextFieldBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    singleLine: Boolean = true,
) {
    val palette = LocalInstrumentPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(palette.code)
            .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = palette.textMuted,
            )
        }
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = InstrumentType.label.copy(fontSize = 13.sp, fontWeight = FontWeight.Normal),
                    color = palette.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                textStyle = InstrumentType.label.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal,
                    color = palette.textPrimary,
                ),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.instrument_action_clear),
                modifier = Modifier
                    .size(15.dp)
                    .clickable { onValueChange("") },
                tint = palette.textMuted,
            )
        }
    }
}

@Composable
internal fun InstrumentPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val palette = LocalInstrumentPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val fill = if (enabled) {
        Brush.verticalGradient(
            listOf(lerp(palette.accent, Color.White, 0.14f), palette.accent),
        )
    } else {
        SolidColor(palette.surface)
    }
    Box(
        modifier = modifier
            .pressScale(interactionSource)
            .clip(RoundedCornerShape(12.dp))
            .background(fill)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = InstrumentType.label.copy(fontWeight = FontWeight.SemiBold),
            color = if (enabled) Color.White else palette.textMuted,
        )
    }
}

@Composable
internal fun InstrumentSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentText: Boolean = false,
) {
    val palette = LocalInstrumentPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .pressScale(interactionSource)
            .instrumentSurface(
                shape = RoundedCornerShape(12.dp),
                elevation = InstrumentElevation.Raised,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = InstrumentType.label.copy(fontWeight = FontWeight.Medium),
            color = if (accentText) palette.accent else palette.textPrimary,
        )
    }
}

// =============================================================================
// 6. 外观页三态表皮选择器（直接嵌入 AppearanceSettingsScreen）
// =============================================================================

@Composable
internal fun InstrumentSurfaceModePicker(
    currentMode: InstrumentSurfaceMode,
    onSelect: (InstrumentSurfaceMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    val haptic = LocalHapticFeedback.current
    val specs = listOf(
        Triple(
            InstrumentSurfaceMode.INK,
            stringResource(R.string.instrument_surface_ink),
            stringResource(R.string.instrument_surface_ink_desc_deep),
        ),
        Triple(
            InstrumentSurfaceMode.PAPER,
            stringResource(R.string.instrument_surface_paper),
            stringResource(R.string.instrument_surface_paper_desc),
        ),
        Triple(
            InstrumentSurfaceMode.VEIL,
            stringResource(R.string.instrument_surface_veil),
            stringResource(R.string.instrument_surface_veil_desc),
        ),
    )
    Column(modifier = modifier.fillMaxWidth()) {
        InstrumentSectionHeader(title = stringResource(R.string.instrument_surface_section_title))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            specs.forEach { (mode, title, desc) ->
                val selected = mode == currentMode
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) palette.accentSoft else palette.surface)
                        .border(
                            width = if (selected) 1.dp else 0.75.dp,
                            color = if (selected) palette.accent else palette.lineSubtle,
                            shape = RoundedCornerShape(14.dp),
                        )
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(mode)
                        }
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = title,
                        style = InstrumentType.monoBody.copy(fontWeight = FontWeight.Bold),
                        color = if (selected) palette.accent else palette.textPrimary,
                        maxLines = 1,
                    )
                    Text(
                        text = desc,
                        style = InstrumentType.monoCaption,
                        color = palette.textMuted,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

// =============================================================================
// 7. 快捷模型切换弹窗（可搜索、支持直达 API 服务商配置页，零 Material3 依赖）
// =============================================================================

@Immutable
data class InstrumentModelOption(
    val id: String,
    val displayName: String,
    val providerName: String,
    val metaLine: String = "",
    val isSelected: Boolean = false,
)

@Composable
internal fun InstrumentModelPickerSheet(
    visible: Boolean,
    models: List<InstrumentModelOption>,
    onSelect: (String) -> Unit,
    onManageProviders: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val palette = LocalInstrumentPalette.current
    val haptic = LocalHapticFeedback.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(models, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) models
        else models.filter {
            it.displayName.lowercase().contains(q) || it.providerName.lowercase().contains(q)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.52f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .padding(horizontal = 12.dp, vertical = 14.dp)
                .navigationBarsPadding(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(palette.elevated)
                    .border(1.dp, palette.lineStrong, RoundedCornerShape(24.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "MODEL SELECTOR",
                            style = InstrumentType.sectionHeader,
                            color = palette.textMuted,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.instrument_model_selector_title),
                            style = InstrumentType.cardTitle,
                            color = palette.textPrimary,
                        )
                    }
                    InstrumentSecondaryButton(
                        text = stringResource(R.string.instrument_model_selector_manage_api),
                        accentText = true,
                        onClick = {
                            onDismiss()
                            onManageProviders()
                        },
                    )
                }

                InstrumentTextFieldBox(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = stringResource(R.string.instrument_model_selector_placeholder),
                    leadingIcon = Icons.Rounded.Search,
                )

                if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.instrument_model_selector_empty),
                            style = InstrumentType.monoBody,
                            color = palette.textMuted,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(filtered, key = { it.id }) { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (item.isSelected) palette.accentSoft else palette.surface)
                                    .border(
                                        width = if (item.isSelected) 1.dp else 0.75.dp,
                                        color = if (item.isSelected) palette.accent else palette.lineSubtle,
                                        shape = RoundedCornerShape(14.dp),
                                    )
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                        onSelect(item.id)
                                        onDismiss()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.displayName,
                                        style = InstrumentType.monoBody.copy(
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = if (item.isSelected) palette.accent else palette.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = buildString {
                                            append(item.providerName)
                                            if (item.metaLine.isNotBlank()) {
                                                append(" · ")
                                                append(item.metaLine)
                                            }
                                        },
                                        style = InstrumentType.monoCaption,
                                        color = palette.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (item.isSelected) {
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clip(CircleShape)
                                            .background(palette.accent),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = stringResource(R.string.instrument_action_selected),
                                            modifier = Modifier.size(13.dp),
                                            tint = Color.White,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// =============================================================================
// 8. 后台子代理任务磁带卡（直接用于 SubagentTaskCenterScreen）
// =============================================================================

@Composable
internal fun InstrumentTaskProgressCard(
    title: String,
    subtitle: String,
    statusLabel: String,
    isRunning: Boolean,
    isSuccess: Boolean,
    logPreview: String,
    onClick: () -> Unit,
    onStop: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.surface)
            .border(
                width = if (isRunning) 1.dp else 0.75.dp,
                color = if (isRunning) palette.accent else palette.lineSubtle,
                shape = shape,
            )
            .clickable(onClick = onClick),
    ) {
        InstrumentHairlineSweep(active = isRunning)
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = InstrumentType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = InstrumentType.monoCaption,
                        color = palette.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                InstrumentStatusBadge(
                    text = statusLabel,
                    accent = isRunning,
                    ok = isSuccess && !isRunning,
                )
            }
            if (logPreview.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.code)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = logPreview,
                        style = InstrumentType.monoCaption,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (isRunning && onStop != null) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.instrument_action_stop_task),
                            style = InstrumentType.monoCaption.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onStop)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

// =============================================================================
// 9. 极简仪器风左侧会话抽屉骨架（可用于升级 ChatHomeDrawer）
// =============================================================================

@Composable
internal fun InstrumentDrawerScrimContainer(
    visible: Boolean,
    onDismiss: () -> Unit,
    drawerWidth: Dp = 286.dp,
    headerTitle: String = "SESSIONS · THREADS",
    onNewConversation: () -> Unit,
    footerContent: @Composable ColumnScope.() -> Unit,
    listContent: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(150)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.54f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
    }

    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally(tween(240)) { -it },
        exit = slideOutHorizontally(tween(200)) { -it },
    ) {
        Column(
            modifier = Modifier
                .width(drawerWidth)
                .fillMaxHeight()
                .background(palette.elevated)
                .border(0.75.dp, palette.lineStrong)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = headerTitle,
                        style = InstrumentType.sectionHeader,
                        color = palette.textMuted,
                    )
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_close),
                        modifier = Modifier
                            .size(18.dp)
                            .clickable(onClick = onDismiss),
                        tint = palette.textSecondary,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.accent)
                        .clickable(onClick = onNewConversation)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = Color.White,
                        )
                        Text(
                            text = stringResource(R.string.instrument_action_new_conversation),
                            style = InstrumentType.monoBody.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }
                    Text(
                        text = "NEW",
                        style = InstrumentType.monoBadge,
                        color = Color.White.copy(alpha = 0.85f),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    content = listContent,
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                InstrumentHairlineDivider(horizontalInset = 0.dp)
                Spacer(Modifier.height(2.dp))
                footerContent()
            }
        }
    }
}
