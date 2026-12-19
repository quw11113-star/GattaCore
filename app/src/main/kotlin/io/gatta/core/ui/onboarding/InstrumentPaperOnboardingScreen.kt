package io.gatta.core.ui.onboarding

import io.gatta.core.R
import androidx.compose.ui.res.stringResource
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import io.gatta.core.ui.components.InstrumentMotion
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

/**
 * 引导完成后的配置回传结果。
 */
data class OnboardingResult(
    val providerKey: String,
    val baseUrl: String,
    val apiKey: String,
    val modelId: String,
    val runtimeMode: String,
    val distro: String,
    val enabledTools: Set<String>,
    val darkSurface: Boolean = false,
)

private data class PaperPalette(
    val bg: Color,
    val surface: Color,
    val elevated: Color,
    val recessed: Color,
    val ink: Color,
    val inkSec: Color,
    val inkMuted: Color,
    val accent: Color,
    val accentSoft: Color,
    val brass: Color,
    val ok: Color,
    val hairline: Color,
    val hairlineStrong: Color,
    val catF1: Color,
    val catF2: Color,
    val catF3: Color,
    val catStroke: Color,
)

private val PaperLightPalette = PaperPalette(
    bg = Color(0xFFF5F3EE),
    surface = Color(0xFFECE9E1),
    elevated = Color(0xFFFFFFFF),
    recessed = Color(0xFFE5E1D8),
    ink = Color(0xFF151618),
    inkSec = Color(0xFF5A5D64),
    inkMuted = Color(0xFF93969E),
    accent = Color(0xFFE03E1A),
    accentSoft = Color(0x17E03E1A),
    brass = Color(0xFFB8A37A),
    ok = Color(0xFF159957),
    hairline = Color(0x1A151618),
    hairlineStrong = Color(0x2E151618),
    catF1 = Color(0xFFFFFFFF),
    catF2 = Color(0xFFF8F5EE),
    catF3 = Color(0xFFECE7DC),
    catStroke = Color(0xFF584D3D),
)

private val InkDarkPalette = PaperPalette(
    bg = Color(0xFF0C0D0F),
    surface = Color(0xFF14161A),
    elevated = Color(0xFF1A1D23),
    recessed = Color(0xFF101216),
    ink = Color(0xFFF2F3F5),
    inkSec = Color(0xFF9BA0AA),
    inkMuted = Color(0xFF636873),
    accent = Color(0xFFFF4D2D),
    accentSoft = Color(0x21FF4D2D),
    brass = Color(0xFF8F7E5D),
    ok = Color(0xFF2EC27E),
    hairline = Color(0x17FFFFFF),
    hairlineStrong = Color(0x2BFFFFFF),
    catF1 = Color(0xFF232730),
    catF2 = Color(0xFF1D2028),
    catF3 = Color(0xFF171A21),
    catStroke = Color(0xFFD6D0C4),
)

private fun Modifier.paperRaisedCard(
    p: PaperPalette,
    shape: Shape,
    borderColor: Color = p.hairline,
    borderWidth: androidx.compose.ui.unit.Dp = 0.75.dp,
): Modifier {
    val isDark = p === InkDarkPalette
    val shadowColor = if (isDark) Color.Black else Color(0xFF3B2F20)
    val shadowAlpha = if (isDark) 0.55f else 0.10f
    val highlightColor = if (isDark) Color(0x1AFFFFFF) else Color(0xD9FFFFFF)
    return this
        .dropShadow(
            shape,
            Shadow(radius = 2.dp, color = shadowColor, offset = DpOffset(0.dp, 1.dp), alpha = shadowAlpha * 0.5f),
        )
        .dropShadow(
            shape,
            Shadow(radius = 16.dp, color = shadowColor, offset = DpOffset(0.dp, 4.dp), alpha = shadowAlpha * 0.6f),
        )
        .clip(shape)
        .background(p.elevated)
        .border(borderWidth, Brush.verticalGradient(listOf(highlightColor, borderColor)), shape)
}

private data class ProviderPreset(
    val key: String,
    @StringRes val nameRes: Int,
    @StringRes val subRes: Int,
    val url: String,
    val model: String,
)

private val PROVIDER_PRESETS = listOf(
    ProviderPreset("deepseek", R.string.onb_provider_name_deepseek, R.string.onb_provider_openai_compat, "https://api.deepseek.com/v1", "deepseek-chat"),
    ProviderPreset("openai", R.string.onb_provider_name_openai, R.string.onb_provider_custom_base, "https://api.openai.com/v1", "gpt-5.2"),
    ProviderPreset("anthropic", R.string.onb_provider_name_anthropic, R.string.onb_provider_gatta_native, "https://api.anthropic.com/v1", "claude-sonnet-4-5"),
    ProviderPreset("local", R.string.onb_provider_name_local, R.string.onb_provider_local_sub, "http://127.0.0.1:8000/v1", "qwen3-14b"),
)

/**
 * Gatta Core 素纸极简启动引导页（默认 PAPER 暖白棉纸美学，完整合规 GNU GPL-3.0）。
 */
@Composable
fun InstrumentPaperOnboardingScreen(
    onFinish: (OnboardingResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val gplErrorText = stringResource(R.string.onb_err_license_unchecked)

    var isDark by remember { mutableStateOf(false) }
    val p = if (isDark) InkDarkPalette else PaperLightPalette

    var step by remember { mutableIntStateOf(1) } // 1..6
    var gplChecked by remember { mutableStateOf(false) }
    var gplErrorHint by remember { mutableStateOf("") }
    var showGplDialog by remember { mutableStateOf(false) }
    val shakeOffset = remember { Animatable(0f) }

    // Step 3: API 配置
    var selectedProvider by remember { mutableStateOf(PROVIDER_PRESETS.first()) }
    var baseUrl by remember { mutableStateOf(PROVIDER_PRESETS.first().url) }
    var apiKey by remember { mutableStateOf("") }
    var modelId by remember { mutableStateOf(PROVIDER_PRESETS.first().model) }
    var showKey by remember { mutableStateOf(false) }

    // Step 4: 运行模式
    var runtimeMode by remember { mutableStateOf("proot") } // native | proot | chroot
    var distro by remember { mutableStateOf("debian") }     // debian | alpine
    var runtimeTouched by remember { mutableStateOf(false) }
    // 进引导时就探测一次 Root：有则推荐 Chroot，没有则推荐 PRoot / Native。
    val rootProbe = androidx.compose.runtime.produceState<Boolean?>(initialValue = null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { io.gatta.core.agent.device.rootChannelAvailable() }.getOrDefault(false)
        }
    }
    androidx.compose.runtime.LaunchedEffect(rootProbe.value, runtimeTouched) {
        if (!runtimeTouched && rootProbe.value == true) {
            runtimeMode = "chroot"
        }
    }

    // Step 5 已改为「权限配置」，不再有工具能力开关状态。

    val progressFraction by animateFloatAsState(
        targetValue = (step.coerceAtMost(5) / 5f),
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "onboarding_progress",
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(p.bg)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 1. 极简顶栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(p.accent),
                    )
                    Text(
                        text = if (step <= 5) "0$step / 05" else "READY",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        color = p.inkSec,
                        maxLines = 1,
                        softWrap = false,
                    )
                }

                if (step <= 5) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 20.dp)
                            .height(2.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(p.hairline),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progressFraction)
                                .height(2.dp)
                                .background(p.accent),
                        )
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(p.elevated)
                        .border(1.dp, p.hairline, RoundedCornerShape(99.dp))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            isDark = !isDark
                        }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (isDark) stringResource(R.string.onb_surface_ink_short) else stringResource(R.string.onb_surface_paper_short),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = p.inkSec,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(p.hairline),
            )

            // 2. 主舞台内容（带方向性滑动转场）
            AnimatedContent(
                targetState = step,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                transitionSpec = {
                    val dir = if (targetState >= initialState) 1 else -1
                    (fadeIn(tween(210, delayMillis = 90, easing = InstrumentMotion.EmphasizedDecelerate)) +
                        slideInHorizontally(tween(320, easing = InstrumentMotion.Emphasized)) {
                            (it * 0.08f * dir).toInt()
                        }) togetherWith
                        (fadeOut(tween(90, easing = InstrumentMotion.EmphasizedAccelerate)) +
                            slideOutHorizontally(tween(320, easing = InstrumentMotion.Emphasized)) {
                                (-it * 0.08f * dir).toInt()
                            }) using SizeTransform(clip = false)
                },
                label = "onboarding_step_transition",
            ) { currentStep ->
                when (currentStep) {
                    1 -> Step1Cover(p = p)
                    2 -> Step2EtaAndGpl(
                        p = p,
                        checked = gplChecked,
                        errorHint = gplErrorHint,
                        shakeX = shakeOffset.value,
                        onToggleCheck = {
                            gplChecked = !gplChecked
                            gplErrorHint = ""
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                        onOpenGplSheet = { showGplDialog = true },
                    )
                    3 -> Step3ModelConfig(
                        p = p,
                        selected = selectedProvider,
                        baseUrl = baseUrl,
                        apiKey = apiKey,
                        modelId = modelId,
                        showKey = showKey,
                        onSelectProvider = { preset ->
                            selectedProvider = preset
                            baseUrl = preset.url
                            modelId = preset.model
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                        onBaseUrlChange = { baseUrl = it },
                        onApiKeyChange = { apiKey = it },
                        onModelIdChange = { modelId = it },
                        onToggleShowKey = { showKey = !showKey },
                    )
                    4 -> Step4RuntimeMode(
                        p = p,
                        selectedMode = runtimeMode,
                        selectedDistro = distro,
                        rootAvailable = rootProbe.value,
                        onSelectMode = {
                            runtimeTouched = true
                            runtimeMode = it
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                        onSelectDistro = {
                            distro = it
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                    )
                    5 -> Step5Permissions(
                        p = p,
                        rootAvailable = rootProbe.value,
                    )
                    else -> Step6Receipt(
                        p = p,
                        providerName = stringResource(selectedProvider.nameRes),
                        runtimeMode = runtimeMode,
                        distro = distro,
                        privilegeNote = when (rootProbe.value) {
                            null -> stringResource(R.string.onb_perm_header_checking)
                            true -> stringResource(R.string.onb_perm_header_root)
                            false -> stringResource(R.string.onb_perm_header_adb)
                        },
                        onEnterApp = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onFinish(
                                OnboardingResult(
                                    providerKey = selectedProvider.key,
                                    baseUrl = baseUrl.trim(),
                                    apiKey = apiKey.trim(),
                                    modelId = modelId.trim(),
                                    runtimeMode = runtimeMode,
                                    distro = distro,
                                    enabledTools = emptySet(),
                                    darkSurface = isDark,
                                ),
                            )
                        },
                    )
                }
            }

            // 3. 固定底栏（Step 1..5）
            if (step <= 5) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(p.hairline),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (step > 1) {
                        Box(
                            modifier = Modifier
                                .height(42.dp)
                                .clip(RoundedCornerShape(99.dp))
                                .background(p.elevated)
                                .border(1.dp, p.hairlineStrong, RoundedCornerShape(99.dp))
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    step -= 1
                                }
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(stringResource(R.string.action_back), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = p.inkSec)
                        }
                    }

                    if (step == 3) {
                        Box(
                            modifier = Modifier
                                .height(42.dp)
                                .clip(RoundedCornerShape(99.dp))
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    step = 4
                                }
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(stringResource(R.string.gatta_common_later), fontSize = 12.5.sp, color = p.inkMuted)
                        }
                    }

                    val primaryDimmed = (step == 2 && !gplChecked)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(p.ink.copy(alpha = if (primaryDimmed) 0.42f else 1f))
                            .clickable {
                                if (step == 2 && !gplChecked) {
                                    gplErrorHint = gplErrorText
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    scope.launch {
                                        shakeOffset.snapTo(0f)
                                        shakeOffset.animateTo(-10f, tween(55))
                                        shakeOffset.animateTo(10f, tween(65))
                                        shakeOffset.animateTo(-6f, tween(55))
                                        shakeOffset.animateTo(0f, tween(55))
                                    }
                                    return@clickable
                                }
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                step += 1
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        val label = when (step) {
                            1 -> stringResource(R.string.onb_action_start)
                            5 -> stringResource(R.string.onb_action_receipt)
                            else -> stringResource(R.string.onb_action_next)
                        }
                        Text(label, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = p.bg)
                    }
                }
            }
        }

        // GPL-3.0 条款与第三方致谢覆盖层
        if (showGplDialog) {
            GplLicenseOverlay(
                p = p,
                onDismiss = { showGplDialog = false },
            )
        }
    }
}

@Composable
private fun Step1Cover(p: PaperPalette) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val headTilt = remember { Animatable(0f) }

    val transition = rememberInfiniteTransition(label = "origami_float")
    val floatY by transition.animateFloat(
        initialValue = 0f,
        targetValue = -6f,
        animationSpec = infiniteRepeatable(tween(2_400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "float_y",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(210.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    scope.launch {
                        headTilt.snapTo(0f)
                        headTilt.animateTo(-7f, tween(110))
                        headTilt.animateTo(5f, tween(130))
                        headTilt.animateTo(-2f, tween(100))
                        headTilt.animateTo(0f, tween(100))
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = floatY
                        rotationZ = headTilt.value
                    },
            ) {
                val sx = size.width / 200f
                val sy = size.height / 200f
                fun pt(x: Float, y: Float) = Offset(x * sx, y * sy)

                // 建筑辅助标尺线与朱红坐标点
                drawLine(p.brass.copy(alpha = 0.55f), pt(24f, 168f), pt(176f, 168f), strokeWidth = 1.dp.toPx())
                drawLine(p.brass.copy(alpha = 0.45f), pt(34f, 36f), pt(34f, 168f), strokeWidth = 0.8.dp.toPx())
                drawCircle(p.accent, radius = 2.6.dp.toPx(), center = pt(34f, 102f))
                drawCircle(p.accent, radius = 2.2.dp.toPx(), center = pt(168f, 48f))

                // 折纸白猫主体轮廓
                val body = Path().apply {
                    moveTo(64f * sx, 114f * sy)
                    lineTo(100f * sx, 128f * sy)
                    lineTo(136f * sx, 114f * sy)
                    lineTo(148f * sx, 166f * sy)
                    lineTo(56f * sx, 166f * sy)
                    close()
                }
                drawPath(body, color = p.catF2)
                drawPath(body, color = p.catStroke, style = Stroke(1.3.dp.toPx(), join = StrokeJoin.Round))

                // 朱红胸口折痕
                val collar = Path().apply {
                    moveTo(86f * sx, 122f * sy)
                    lineTo(102f * sx, 130f * sy)
                    lineTo(96f * sx, 148f * sy)
                    close()
                }
                drawPath(collar, color = p.accent.copy(alpha = 0.9f))

                // 左耳 & 右耳
                val leftEar = Path().apply {
                    moveTo(62f * sx, 74f * sy)
                    lineTo(60f * sx, 38f * sy)
                    lineTo(88f * sx, 60f * sy)
                    close()
                }
                val rightEar = Path().apply {
                    moveTo(112f * sx, 60f * sy)
                    lineTo(138f * sx, 40f * sy)
                    lineTo(136f * sx, 76f * sy)
                    close()
                }
                drawPath(leftEar, color = p.catF1)
                drawPath(rightEar, color = p.catF2)
                drawPath(leftEar, color = p.catStroke, style = Stroke(1.4.dp.toPx(), join = StrokeJoin.Round))
                drawPath(rightEar, color = p.catStroke, style = Stroke(1.4.dp.toPx(), join = StrokeJoin.Round))

                // 脸部多面体
                val face = Path().apply {
                    moveTo(62f * sx, 74f * sy)
                    lineTo(88f * sx, 60f * sy)
                    lineTo(112f * sx, 60f * sy)
                    lineTo(136f * sx, 76f * sy)
                    lineTo(128f * sx, 112f * sy)
                    lineTo(100f * sx, 124f * sy)
                    lineTo(70f * sx, 112f * sy)
                    close()
                }
                drawPath(face, color = p.catF1)
                drawPath(face, color = p.catStroke, style = Stroke(1.5.dp.toPx(), join = StrokeJoin.Round))

                // 折纸分面线
                drawLine(p.brass.copy(alpha = 0.7f), pt(88f, 60f), pt(100f, 92f), strokeWidth = 0.9.dp.toPx())
                drawLine(p.brass.copy(alpha = 0.7f), pt(112f, 60f), pt(100f, 92f), strokeWidth = 0.9.dp.toPx())

                // 宁静弯弯笑眼 & 朱红鼻尖
                val eyeL = Path().apply {
                    moveTo(76f * sx, 88f * sy)
                    quadraticTo(83f * sx, 82f * sy, 90f * sx, 88f * sy)
                }
                val eyeR = Path().apply {
                    moveTo(110f * sx, 88f * sy)
                    quadraticTo(117f * sx, 82f * sy, 124f * sx, 88f * sy)
                }
                drawPath(eyeL, color = p.catStroke, style = Stroke(1.7.dp.toPx(), cap = StrokeCap.Round))
                drawPath(eyeR, color = p.catStroke, style = Stroke(1.7.dp.toPx(), cap = StrokeCap.Round))
                drawCircle(p.accent, radius = 2.4.dp.toPx(), center = pt(100f, 99f))
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            text = "Gatta Core",
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Serif,
            color = p.ink,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.onb_hero_tagline),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = p.inkSec,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.onb_hero_desc),
            fontSize = 12.5.sp,
            lineHeight = 20.sp,
            color = p.inkMuted,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun Step2EtaAndGpl(
    p: PaperPalette,
    checked: Boolean,
    errorHint: String,
    shakeX: Float,
    onToggleCheck: () -> Unit,
    onOpenGplSheet: () -> Unit,
) {
    var expandedLayer by remember { mutableIntStateOf(0) }
    val layers = listOf(
        Triple("01", stringResource(R.string.onb_layer_interaction_title), stringResource(R.string.onb_layer_interaction_desc)),
        Triple("02", stringResource(R.string.onb_layer_linux_title), stringResource(R.string.onb_layer_linux_desc)),
        Triple("03", stringResource(R.string.onb_layer_sandbox_title), stringResource(R.string.onb_layer_sandbox_desc)),
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text("ARCHITECTURE · GNU GPL-3.0", fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = p.accent)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.onb_built_on_eta), fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif, color = p.ink)
        Spacer(Modifier.height(12.dp))

        layers.forEachIndexed { idx, (num, title, body) ->
            val isExp = expandedLayer == idx
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .paperRaisedCard(
                        p = p,
                        shape = RoundedCornerShape(12.dp),
                        borderColor = if (isExp) p.accent.copy(alpha = 0.45f) else p.hairline,
                        borderWidth = 0.75.dp,
                    )
                    .clickable { expandedLayer = idx }
                    .padding(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(num, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = p.accent)
                    Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = p.ink, modifier = Modifier.weight(1f))
                    Text(if (isExp) "▾" else "▸", fontSize = 11.sp, color = if (isExp) p.accent else p.inkMuted)
                }
                if (isExp) {
                    Spacer(Modifier.height(6.dp))
                    Text(body, fontSize = 11.5.sp, lineHeight = 17.sp, color = p.inkSec)
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        // GNU GPL-3.0 合规声明卡
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .paperRaisedCard(
                    p = p,
                    shape = RoundedCornerShape(13.dp),
                    borderColor = p.hairlineStrong,
                    borderWidth = 0.75.dp,
                )
                .padding(13.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(p.accentSoft)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text("GNU GPL-3.0", fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = p.accent)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(p.surface)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text("Mangi-11/Eta", fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = p.inkSec)
                }
            }

            Text(
                text = stringResource(R.string.onb_license_notice_body),
                fontSize = 11.5.sp,
                lineHeight = 18.sp,
                color = p.inkSec,
            )

            Text(
                text = stringResource(R.string.onb_license_link),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = p.accent,
                modifier = Modifier.clickable { onOpenGplSheet() },
            )
        }

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { translationX = shakeX }
                .clip(RoundedCornerShape(11.dp))
                .background(if (checked) p.accentSoft else p.elevated)
                .border(1.dp, if (checked) p.accent.copy(alpha = 0.5f) else p.hairlineStrong, RoundedCornerShape(11.dp))
                .clickable { onToggleCheck() }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (checked) p.accent else p.bg)
                    .border(1.5.dp, if (checked) p.accent else p.hairlineStrong, RoundedCornerShape(5.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = Color.White,
                    )
                }
            }
            Text(
                text = stringResource(R.string.onb_license_ack),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = p.ink,
            )
        }

        if (errorHint.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(errorHint, fontSize = 11.sp, color = p.accent)
        }
    }
}

@Composable
private fun Step3ModelConfig(
    p: PaperPalette,
    selected: ProviderPreset,
    baseUrl: String,
    apiKey: String,
    modelId: String,
    showKey: Boolean,
    onSelectProvider: (ProviderPreset) -> Unit,
    onBaseUrlChange: (String) -> Unit,
    onApiKeyChange: (String) -> Unit,
    onModelIdChange: (String) -> Unit,
    onToggleShowKey: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text("STEP 03 · INFERENCE ENGINE", fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = p.accent)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.onb_engine_title), fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif, color = p.ink)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.onb_engine_desc), fontSize = 12.5.sp, color = p.inkSec)
        Spacer(Modifier.height(14.dp))

        // 2x2 预设网格
        PROVIDER_PRESETS.chunked(2).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { preset ->
                    val on = preset.key == selected.key
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (on) p.accentSoft else p.elevated)
                            .border(1.dp, if (on) p.accent else p.hairline, RoundedCornerShape(11.dp))
                            .clickable { onSelectProvider(preset) }
                            .padding(10.dp),
                    ) {
                        Text(stringResource(preset.nameRes), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(2.dp))
                        Text(stringResource(preset.subRes), fontSize = 10.5.sp, color = p.inkSec, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        PaperInputField(p = p, label = stringResource(R.string.onb_engine_base_url), value = baseUrl, onValueChange = onBaseUrlChange, placeholder = "https://api.deepseek.com/v1")
        Spacer(Modifier.height(10.dp))
        PaperInputField(
            p = p,
            label = stringResource(R.string.onb_engine_api_key),
            value = apiKey,
            onValueChange = onApiKeyChange,
            placeholder = "sk-...",
            isPassword = !showKey,
            trailingLabel = if (showKey) stringResource(R.string.page_hide_bb0e7e) else stringResource(R.string.page_show_71b677),
            onTrailingClick = onToggleShowKey,
        )
        Spacer(Modifier.height(10.dp))
        PaperInputField(p = p, label = stringResource(R.string.onb_engine_model_id), value = modelId, onValueChange = onModelIdChange, placeholder = "deepseek-chat")
    }
}

@Composable
private fun PaperInputField(
    p: PaperPalette,
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    isPassword: Boolean = false,
    trailingLabel: String? = null,
    onTrailingClick: (() -> Unit)? = null,
) {
    Column {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = p.inkSec)
        Spacer(Modifier.height(5.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(p.elevated)
                .border(1.dp, p.hairlineStrong, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                if (value.isEmpty()) {
                    Text(placeholder, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace, color = p.inkMuted)
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = p.ink,
                        fontSize = 12.5.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                    cursorBrush = SolidColor(p.accent),
                    visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (trailingLabel != null && onTrailingClick != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = trailingLabel,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = p.accent,
                    modifier = Modifier.clickable { onTrailingClick() },
                )
            }
        }
    }
}

@Composable
private fun Step4RuntimeMode(
    p: PaperPalette,
    selectedMode: String,
    selectedDistro: String,
    rootAvailable: Boolean?,
    onSelectMode: (String) -> Unit,
    onSelectDistro: (String) -> Unit,
) {
    data class ModeCard(
        val key: String,
        val title: String,
        val desc: String,
        val badge: String,
        val badgeOk: Boolean,
    )

    val modes = listOf(
        ModeCard(
            key = "native",
            title = stringResource(R.string.onb_mode_native_title),
            desc = stringResource(R.string.onb_mode_native_desc),
            badge = stringResource(R.string.onb_mode_native_badge),
            badgeOk = true,
        ),
        ModeCard(
            key = "proot",
            title = stringResource(R.string.onb_mode_proot_title),
            desc = stringResource(R.string.onb_mode_proot_desc),
            badge = if (rootAvailable == false) stringResource(R.string.onb_mode_proot_badge) else stringResource(R.string.onb_mode_proot_badge_short),
            badgeOk = rootAvailable != true,
        ),
        ModeCard(
            key = "chroot",
            title = stringResource(R.string.onb_mode_chroot_title),
            desc = stringResource(R.string.onb_mode_chroot_desc),
            badge = when (rootAvailable) {
                true -> stringResource(R.string.onb_mode_chroot_badge)
                false -> stringResource(R.string.onb_mode_chroot_unavailable)
                else -> stringResource(R.string.onb_mode_root_checking)
            },
            badgeOk = rootAvailable == true,
        ),
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text("STEP 04 · RUNTIME MODE", fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = p.accent)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.onb_mode_title), fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif, color = p.ink)
        Spacer(Modifier.height(6.dp))
        Text(
            text = when (rootAvailable) {
                true -> stringResource(R.string.onb_mode_hint_root)
                false -> stringResource(R.string.onb_mode_hint_noroot)
                else -> stringResource(R.string.onb_mode_hint_checking)
            },
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            color = p.inkSec,
        )
        Spacer(Modifier.height(14.dp))

        modes.forEach { card ->
            val on = selectedMode == card.key
            val dimmed = card.key == "chroot" && rootAvailable == false
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 9.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (on) p.accentSoft else p.elevated)
                    .border(1.dp, if (on) p.accent else p.hairline, RoundedCornerShape(12.dp))
                    .clickable { onSelectMode(card.key) }
                    .padding(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = card.title,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (dimmed) p.inkMuted else p.ink,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(if (on) p.accent else Color.Transparent)
                            .border(1.5.dp, if (on) p.accent else p.hairlineStrong, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (on) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                modifier = Modifier.size(11.dp),
                                tint = Color.White,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(card.desc, fontSize = 12.sp, lineHeight = 18.sp, color = p.inkSec)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = card.badge,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = if (card.badgeOk) p.ok else p.inkMuted,
                )
            }
        }

        if (selectedMode != "native") {
            Spacer(Modifier.height(4.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(p.elevated)
                    .border(1.dp, p.hairline, RoundedCornerShape(12.dp))
                    .padding(12.dp),
            ) {
                Text(stringResource(R.string.onb_rootfs_title), fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = p.inkMuted)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("debian" to stringResource(R.string.onb_rootfs_debian), "alpine" to stringResource(R.string.onb_rootfs_alpine)).forEach { (k, label) ->
                        val on = selectedDistro == k
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (on) p.accentSoft else p.surface)
                                .border(1.dp, if (on) p.accent else p.hairline, RoundedCornerShape(8.dp))
                                .clickable { onSelectDistro(k) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(label, fontSize = 11.5.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = if (on) p.accent else p.inkSec)
                        }
                    }
                }
            }
        }
    }
}

private data class Step5PermItem(
    val title: String,
    val sub: String,
    val granted: Boolean,
    val actionLabel: String,
    val onClick: () -> Unit,
)

@Composable
private fun Step5PermRow(p: PaperPalette, item: Step5PermItem) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(item.title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                Spacer(Modifier.size(6.dp))
                Text(
                    text = if (item.granted) stringResource(R.string.onb_perm_on) else stringResource(R.string.settings_deck_perm_not_enabled),
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = if (item.granted) p.ok else p.inkMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(p.recessed)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(item.sub, fontSize = 11.sp, lineHeight = 16.sp, color = p.inkSec)
        }
        if (!item.granted) {
            Spacer(Modifier.size(8.dp))
            Box(
                modifier = Modifier
                    .height(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(p.surface)
                    .border(1.dp, p.hairlineStrong, RoundedCornerShape(8.dp))
                    .clickable { item.onClick() }
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(item.actionLabel, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = p.accent)
            }
        }
    }
    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(p.hairline))
}

@Composable
private fun Step5Permissions(
    p: PaperPalette,
    rootAvailable: Boolean?,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }

    // 用户从系统设置页回来（ON_RESUME）时重算所有授权状态，保证勾选是实时的。
    val activity = remember(context) {
        fun find(a: android.content.Context): androidx.activity.ComponentActivity? = when (a) {
            is androidx.activity.ComponentActivity -> a
            is android.content.ContextWrapper -> find(a.baseContext)
            else -> null
        }
        find(context)
    }
    androidx.compose.runtime.DisposableEffect(activity) {
        val observer = object : androidx.lifecycle.LifecycleEventObserver {
            override fun onStateChanged(
                source: androidx.lifecycle.LifecycleOwner,
                event: androidx.lifecycle.Lifecycle.Event,
            ) {
                if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refreshTick++
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }

    val permLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
    ) { refreshTick++ }

    fun launch(intent: android.content.Intent) {
        runCatching {
            context.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    val openAppDetails: () -> Unit = {
        launch(
            android.content.Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:${context.packageName}"),
            ),
        )
    }
    val runtimeGranted: (String) -> Boolean = { perm ->
        androidx.core.content.ContextCompat.checkSelfPermission(context, perm) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    val notifOn = remember(refreshTick) {
        androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    val storageOn = remember(refreshTick) { android.os.Environment.isExternalStorageManager() }
    val accessibilityOn = remember(refreshTick) {
        android.provider.Settings.Secure.getString(
            context.contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        )?.contains(context.packageName) == true
    }
    val overlayOn = remember(refreshTick) { android.provider.Settings.canDrawOverlays(context) }
    val micOn = remember(refreshTick) { runtimeGranted(android.Manifest.permission.RECORD_AUDIO) }
    val locationOn = remember(refreshTick) { runtimeGranted(android.Manifest.permission.ACCESS_FINE_LOCATION) }
    val calendarOn = remember(refreshTick) { runtimeGranted(android.Manifest.permission.READ_CALENDAR) }
    val notifListenerOn = remember(refreshTick) {
        android.provider.Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners",
        )?.contains(context.packageName) == true
    }
    val usageStatsOn = remember(refreshTick) {
        val appOps = context.getSystemService(android.app.AppOpsManager::class.java)
        appOps.checkOpNoThrow(
            android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
            android.os.Process.myUid(),
            context.packageName,
        ) == android.app.AppOpsManager.MODE_ALLOWED
    }
    val dndOn = remember(refreshTick) {
        context.getSystemService(android.app.NotificationManager::class.java)
            .isNotificationPolicyAccessGranted
    }
    val batteryOn = remember(refreshTick) {
        context.getSystemService(android.os.PowerManager::class.java)
            .isIgnoringBatteryOptimizations(context.packageName)
    }
    val shizukuInstalled = remember {
        runCatching {
            context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0) != null
        }.getOrDefault(false)
    }

    val recommended = listOf(
        Step5PermItem(
            title = stringResource(R.string.onb_perm_notifications),
            sub = stringResource(R.string.onb_perm_notifications_desc),
            granted = notifOn,
            actionLabel = stringResource(R.string.state_ui_to_open_13ec17),
            onClick = {
                permLauncher.launch(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS))
            },
        ),
        Step5PermItem(
            title = stringResource(R.string.onb_perm_storage),
            sub = stringResource(R.string.onb_perm_storage_desc),
            granted = storageOn,
            actionLabel = stringResource(R.string.state_ui_to_open_13ec17),
            onClick = {
                launch(android.content.Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            },
        ),
        Step5PermItem(
            title = stringResource(R.string.onb_perm_accessibility),
            sub = stringResource(R.string.onb_perm_accessibility_desc),
            granted = accessibilityOn,
            actionLabel = stringResource(R.string.state_ui_to_open_13ec17),
            onClick = {
                launch(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
        ),
        Step5PermItem(
            title = stringResource(R.string.settings_deck_perm_overlay),
            sub = stringResource(R.string.onb_perm_overlay_desc),
            granted = overlayOn,
            actionLabel = stringResource(R.string.state_ui_to_open_13ec17),
            onClick = {
                launch(
                    android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:${context.packageName}"),
                    ),
                )
            },
        ),
    )

    val optional = listOf(
        Step5PermItem(
            title = stringResource(R.string.onb_perm_mic),
            sub = stringResource(R.string.onb_perm_mic_desc),
            granted = micOn,
            actionLabel = stringResource(R.string.state_ui_to_authorize_762ec4),
            onClick = { permLauncher.launch(arrayOf(android.Manifest.permission.RECORD_AUDIO)) },
        ),
        Step5PermItem(
            title = stringResource(R.string.onb_perm_location),
            sub = stringResource(R.string.onb_perm_location_desc),
            granted = locationOn,
            actionLabel = stringResource(R.string.state_ui_to_authorize_762ec4),
            onClick = {
                permLauncher.launch(
                    arrayOf(
                        android.Manifest.permission.ACCESS_COARSE_LOCATION,
                        android.Manifest.permission.ACCESS_FINE_LOCATION,
                    ),
                )
            },
        ),
        Step5PermItem(
            title = stringResource(R.string.onb_perm_calendar),
            sub = stringResource(R.string.onb_perm_calendar_desc),
            granted = calendarOn,
            actionLabel = stringResource(R.string.state_ui_to_authorize_762ec4),
            onClick = {
                permLauncher.launch(
                    arrayOf(
                        android.Manifest.permission.READ_CALENDAR,
                        android.Manifest.permission.WRITE_CALENDAR,
                    ),
                )
            },
        ),
        Step5PermItem(
            title = stringResource(R.string.state_notice_of_use_rights_1ae29a),
            sub = stringResource(R.string.onb_perm_notif_access_desc),
            granted = notifListenerOn,
            actionLabel = stringResource(R.string.state_ui_to_open_13ec17),
            onClick = {
                launch(android.content.Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
            },
        ),
        Step5PermItem(
            title = stringResource(R.string.state_usage_access_20f1f8),
            sub = stringResource(R.string.onb_perm_usage_desc),
            granted = usageStatsOn,
            actionLabel = stringResource(R.string.state_ui_to_open_13ec17),
            onClick = {
                launch(android.content.Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS))
            },
        ),
        Step5PermItem(
            title = stringResource(R.string.onb_perm_dnd),
            sub = stringResource(R.string.onb_perm_dnd_desc),
            granted = dndOn,
            actionLabel = stringResource(R.string.state_ui_to_open_13ec17),
            onClick = {
                launch(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            },
        ),
        Step5PermItem(
            title = stringResource(R.string.onb_perm_battery),
            sub = stringResource(R.string.onb_perm_battery_desc),
            granted = batteryOn,
            actionLabel = stringResource(R.string.state_ui_to_open_13ec17),
            onClick = {
                launch(
                    android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                )
            },
        ),
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text("STEP 05 · PERMISSIONS", fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = p.accent)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.onb_perm_title), fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif, color = p.ink)
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.onb_perm_intro),
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            color = p.inkSec,
        )
        Spacer(Modifier.height(14.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(p.elevated)
                .border(1.dp, p.hairline, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.onb_perm_group_recommended), fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = p.accent, modifier = Modifier.weight(1f))
                Text("${recommended.count { it.granted }} / ${recommended.size}", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = p.ok)
            }
            Spacer(Modifier.height(6.dp))
            recommended.forEach { Step5PermRow(p, it) }
        }

        Spacer(Modifier.height(10.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(p.elevated)
                .border(1.dp, p.hairline, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.onb_perm_group_optional), fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = p.inkMuted, modifier = Modifier.weight(1f))
                Text("${optional.count { it.granted }} / ${optional.size}", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = p.inkMuted)
            }
            Spacer(Modifier.height(6.dp))
            optional.forEach { Step5PermRow(p, it) }
        }

        Spacer(Modifier.height(10.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(p.elevated)
                .border(1.dp, p.hairline, RoundedCornerShape(12.dp))
                .padding(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.onb_perm_group_adb), fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = p.inkMuted, modifier = Modifier.weight(1f))
                Text(
                    text = if (shizukuInstalled) stringResource(R.string.page_installed_eb88ff) else stringResource(R.string.onb_perm_not_installed),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = if (shizukuInstalled) p.ok else p.inkMuted,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.onb_perm_shizuku_desc),
                fontSize = 11.5.sp,
                lineHeight = 18.sp,
                color = p.inkSec,
            )
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .height(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(p.surface)
                    .border(1.dp, p.hairlineStrong, RoundedCornerShape(8.dp))
                    .clickable {
                        val launched = runCatching {
                            context.packageManager
                                .getLaunchIntentForPackage("moe.shizuku.privileged.api")?.let {
                                    launch(it)
                                    true
                                } ?: false
                        }.getOrDefault(false)
                        if (!launched) openAppDetails()
                    }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (shizukuInstalled) stringResource(R.string.onb_perm_shizuku_open) else stringResource(R.string.onb_perm_shizuku_install),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = p.accent,
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(p.elevated)
                .border(1.dp, p.hairline, RoundedCornerShape(12.dp))
                .padding(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.onb_perm_group_root), fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = p.inkMuted, modifier = Modifier.weight(1f))
                Text(
                    text = when (rootAvailable) {
                        true -> stringResource(R.string.onb_perm_detected)
                        false -> stringResource(R.string.onb_perm_not_detected)
                        else -> stringResource(R.string.onb_perm_detecting)
                    },
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = if (rootAvailable == true) p.ok else p.inkMuted,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = when (rootAvailable) {
                    true -> stringResource(R.string.onb_perm_root_desc)
                    false -> stringResource(R.string.onb_perm_noroot_desc)
                    else -> stringResource(R.string.onb_perm_loading)
                },
                fontSize = 11.5.sp,
                lineHeight = 18.sp,
                color = p.inkSec,
            )
        }

        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun Step6Receipt(
    p: PaperPalette,
    providerName: String,
    runtimeMode: String,
    distro: String,
    privilegeNote: String,
    onEnterApp: () -> Unit,
) {
    val runtimeText = when (runtimeMode) {
        "native" -> stringResource(R.string.onb_mode_native_title)
        "chroot" -> "Chroot · ${if (distro == "debian") "Debian" else "Alpine"}"
        else -> "PRoot · ${if (distro == "debian") "Debian" else "Alpine"}"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .paperRaisedCard(
                    p = p,
                    shape = RoundedCornerShape(16.dp),
                    borderColor = p.hairlineStrong,
                    borderWidth = 0.75.dp,
                )
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Column {
                    Text("ASSEMBLY RECEIPT", fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = p.accent)
                    Spacer(Modifier.height(2.dp))
                    Text(stringResource(R.string.onb_receipt_title), fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif, color = p.ink)
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .graphicsLayer { rotationZ = -10f }
                        .clip(RoundedCornerShape(9.dp))
                        .border(BorderStroke(1.6.dp, p.accent), RoundedCornerShape(9.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(R.string.onb_receipt_seal), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = p.accent)
                }
            }

            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(p.hairlineStrong))

            ReceiptRow(p, stringResource(R.string.onb_receipt_engine), providerName)
            ReceiptRow(p, stringResource(R.string.onb_receipt_mode), runtimeText)
            ReceiptRow(p, stringResource(R.string.onb_receipt_permissions), privilegeNote)
            ReceiptRow(p, stringResource(R.string.onb_receipt_license), "GNU GPL-3.0 ✓", valueColor = p.ok)

            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(p.hairlineStrong))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(p.ink)
                    .clickable { onEnterApp() },
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.onb_action_enter), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = p.bg)
            }
        }
    }
}

@Composable
private fun ReceiptRow(p: PaperPalette, key: String, value: String, valueColor: Color = p.ink) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(key, fontSize = 12.5.sp, color = p.inkMuted)
        Text(value, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, color = valueColor)
    }
}

@Composable
private fun GplLicenseOverlay(p: PaperPalette, onDismiss: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable { onDismiss() },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(p.elevated)
                .clickable(enabled = false) {}
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.onb_license_dialog_title), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = p.ink)
                Text(stringResource(R.string.action_close), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = p.accent, modifier = Modifier.clickable { onDismiss() })
            }
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(p.hairline))
            Text(
                text = stringResource(R.string.onb_license_dialog_para1) +
                    stringResource(R.string.onb_license_dialog_para2) +
                    stringResource(R.string.onb_license_dialog_body),
                fontSize = 12.sp,
                lineHeight = 19.sp,
                color = p.inkSec,
            )
            Spacer(Modifier.height(6.dp))
        }
    }
}
