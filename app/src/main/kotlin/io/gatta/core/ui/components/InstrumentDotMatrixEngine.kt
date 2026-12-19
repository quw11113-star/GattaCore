package io.gatta.core.ui.components

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.UploadFile
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.gatta.core.R
import io.gatta.core.ui.model.AgentChatMessageUi
import io.gatta.core.ui.model.SystemNoticeCode
import io.gatta.core.ui.model.SystemNoticeMessageUi
import io.gatta.core.ui.model.ThinkingMessageUi
import io.gatta.core.ui.model.ToolActivityMessageUi
import io.gatta.core.ui.model.ToolActivityStatusUi
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text

// =============================================================================
// 1. 高精实时语义点阵状态（覆盖思考纠偏 / 灵光一现 / 工具细分 / 报错抢修）
// =============================================================================

enum class DotMatrixState(
    val tag: String,
    @StringRes val titleRes: Int,
    @StringRes val subtitleRes: Int,
) {
    IDLE("IDLE", R.string.dot_state_idle_title, R.string.dot_state_idle_sub),
    THINKING("THINK", R.string.dot_state_thinking_title, R.string.dot_state_thinking_sub),
    BACKTRACK("WAIT", R.string.dot_state_backtrack_title, R.string.dot_state_backtrack_sub),
    EUREKA("EUREKA", R.string.dot_state_eureka_title, R.string.dot_state_eureka_sub),
    TOOL_SEARCH("SEARCH", R.string.dot_state_search_title, R.string.dot_state_search_sub),
    TOOL_ROOT("ROOT", R.string.dot_state_root_title, R.string.dot_state_root_sub),
    TOOL_RUN("TOOL", R.string.dot_state_run_title, R.string.dot_state_run_sub),
    TOOL_PANIC("PANIC", R.string.dot_state_panic_title, R.string.dot_state_panic_sub),
    RUNNING("EXEC", R.string.dot_state_exec_title, R.string.dot_state_exec_sub),
    SUCCESS("DONE", R.string.dot_state_success_title, R.string.dot_state_success_sub),
    ERROR("ERR", R.string.dot_state_error_title, R.string.dot_state_error_sub),
    PAUSED("HOLD", R.string.dot_state_paused_title, R.string.dot_state_paused_sub),
}

enum class DotMatrixResolution(val size: Int, val label: String) {
    LOW_12(12, "12×12"),
    STD_16(16, "16×16"),
    HIGH_20(20, "20×20"),
    ULTRA_24(24, "24×24"),
}

enum class DotMatrixColorMode(@StringRes val labelRes: Int) {
    INSTRUMENT_MONO(R.string.dot_color_mono),
    RGB_LED(R.string.dot_color_rgb),
    PHOSPHOR_GREEN(R.string.dot_color_green),
}

@Immutable
internal data class DotMatrixDecision(
    val state: DotMatrixState,
    val caption: String,
)

@Immutable
internal data class DotMatrixRawFrame(
    val size: Int,
    val argb: IntArray,
    val delayMs: Long,
)

@Immutable
internal data class CustomDotMatrixAnimation(
    val name: String,
    val frames: List<DotMatrixRawFrame>,
)

// =============================================================================
// 2. 全局点阵屏状态与持久化仓库（支持按状态或全局绑定本地 GIF）
// =============================================================================

internal object DotMatrixStore {
    const val SLOT_GLOBAL = "GLOBAL"
    private const val FILE_NAME = "dot_matrix_studio_v2.json"

    var liveState by mutableStateOf(DotMatrixState.IDLE)
        private set
    var liveCaption by mutableStateOf("")
        private set
    var resolution by mutableStateOf(DotMatrixResolution.STD_16)
        private set
    var colorMode by mutableStateOf(DotMatrixColorMode.INSTRUMENT_MONO)
        private set
    var ditherEnabled by mutableStateOf(true)
        private set
    var contrast by mutableFloatStateOf(1.15f)
        private set
    var idleUseDoge by mutableStateOf(false)
        private set

    val customAnimations = mutableStateMapOf<String, CustomDotMatrixAnimation>()

    private var initialized = false
    private val PERSIST_LOCK = Any()

    fun updateLiveState(state: DotMatrixState, caption: String = "") {
        if (liveState != state) liveState = state
        if (liveCaption != caption) liveCaption = caption
    }

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        runCatching {
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            if (!file.exists()) return
            val root = JSONObject(file.readText(Charsets.UTF_8))
            resolution = DotMatrixResolution.entries.firstOrNull {
                it.name == root.optString("resolution")
            } ?: DotMatrixResolution.STD_16
            colorMode = DotMatrixColorMode.entries.firstOrNull {
                it.name == root.optString("colorMode")
            } ?: DotMatrixColorMode.INSTRUMENT_MONO
            ditherEnabled = root.optBoolean("ditherEnabled", true)
            contrast = root.optDouble("contrast", 1.15).toFloat().coerceIn(0.6f, 1.8f)
            idleUseDoge = root.optBoolean("idleUseDoge", false)

            val animsObj = root.optJSONObject("customAnimations") ?: return
            val keys = animsObj.keys()
            while (keys.hasNext()) {
                val slot = keys.next()
                val animJson = animsObj.optJSONObject(slot) ?: continue
                val name = animJson.optString("name", "custom.gif")
                val framesArr = animJson.optJSONArray("frames") ?: continue
                val decodedFrames = buildList {
                    for (i in 0 until framesArr.length()) {
                        val fObj = framesArr.optJSONObject(i) ?: continue
                        val sz = fObj.optInt("size", 24)
                        val delayMs = fObj.optLong("delayMs", 100L).coerceIn(40L, 2000L)
                        val bytes = Base64.decode(fObj.optString("argbB64"), Base64.NO_WRAP)
                        if (bytes.size == sz * sz * 4) {
                            val ints = IntArray(sz * sz)
                            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(ints)
                            add(DotMatrixRawFrame(size = sz, argb = ints, delayMs = delayMs))
                        }
                    }
                }
                if (decodedFrames.isNotEmpty()) {
                    customAnimations[slot] = CustomDotMatrixAnimation(name = name, frames = decodedFrames)
                }
            }
        }
    }

    fun updateConfig(
        context: Context,
        newResolution: DotMatrixResolution = resolution,
        newColorMode: DotMatrixColorMode = colorMode,
        newDither: Boolean = ditherEnabled,
        newContrast: Float = contrast,
        newIdleUseDoge: Boolean = idleUseDoge,
    ) {
        resolution = newResolution
        colorMode = newColorMode
        ditherEnabled = newDither
        contrast = newContrast.coerceIn(0.6f, 1.8f)
        idleUseDoge = newIdleUseDoge
        persistAsync(context)
    }

    fun setCustomAnimation(context: Context, slot: String, animation: CustomDotMatrixAnimation) {
        customAnimations[slot] = animation
        persistAsync(context)
    }

    fun clearCustomAnimation(context: Context, slot: String) {
        customAnimations.remove(slot)
        persistAsync(context)
    }

    fun resolveCustomFor(state: DotMatrixState): CustomDotMatrixAnimation? =
        customAnimations[state.name] ?: customAnimations[SLOT_GLOBAL]

    private fun persistAsync(context: Context) {
        val appCtx = context.applicationContext
        val snapshot = JSONObject().apply {
            put("resolution", resolution.name)
            put("colorMode", colorMode.name)
            put("ditherEnabled", ditherEnabled)
            put("contrast", contrast.toDouble())
            put("idleUseDoge", idleUseDoge)
            val animsObj = JSONObject()
            customAnimations.forEach { (slot, anim) ->
                val aObj = JSONObject().apply {
                    put("name", anim.name)
                    val arr = JSONArray()
                    anim.frames.forEach { frame ->
                        val bb = ByteBuffer.allocate(frame.argb.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                        bb.asIntBuffer().put(frame.argb)
                        arr.put(
                            JSONObject().apply {
                                put("size", frame.size)
                                put("delayMs", frame.delayMs)
                                put("argbB64", Base64.encodeToString(bb.array(), Base64.NO_WRAP))
                            },
                        )
                    }
                    put("frames", arr)
                }
                animsObj.put(slot, aObj)
            }
            put("customAnimations", animsObj)
        }.toString()

        Thread {
            synchronized(PERSIST_LOCK) {
                runCatching {
                    val file = File(appCtx.filesDir, FILE_NAME)
                    val tmp = File(appCtx.filesDir, "$FILE_NAME.tmp")
                    tmp.writeText(snapshot, Charsets.UTF_8)
                    if (!tmp.renameTo(file)) {
                        file.writeText(snapshot, Charsets.UTF_8)
                        tmp.delete()
                    }
                }
            }
        }.start()
    }
}

// =============================================================================
// 3. 实时语义情绪雷达（监听思考流自纠偏 / 顿悟 / 工具细分 / 中途翻车）
// =============================================================================

private val BACKTRACK_KEYWORDS = listOf(
    "等等", "不对", "搞错了", "看漏了", "漏了", "想岔了", "写错了", "刚才错了",
    "卧槽", "重新", "修正一下", "差点", "wait", "actually", "oops", "wrong", "mistake",
)
private val EUREKA_KEYWORDS = listOf(
    "破案了", "明白了", "原来如此", "找到原因", "定位到了", "懂了", "恍然大悟",
    "bingo", "aha", "got it", "found the root cause", "figured out",
)
private val PANIC_KEYWORDS = listOf(
    "报错", "编译失败", "崩溃", "异常", "exit code 1", "not found", "permission denied", "failed",
)

internal fun deriveDotMatrixDecision(
    context: Context,
    messages: List<AgentChatMessageUi>,
    isStreaming: Boolean,
    isCompacting: Boolean,
): DotMatrixDecision {
    if (isCompacting) {
        return DotMatrixDecision(DotMatrixState.THINKING, context.getString(R.string.dot_caption_compacting))
    }
    if (isStreaming) {
        // 1. 优先检测正在运行的工具，并按工具语义细分梗图
        val runningTool = messages.lastOrNull {
            it is ToolActivityMessageUi && it.status == ToolActivityStatusUi.Running
        } as? ToolActivityMessageUi
        if (runningTool != null) {
            val name = runningTool.toolName.lowercase()
            val cmd = (runningTool.command.orEmpty() + " " + runningTool.argumentsSummary).lowercase()
            return when {
                name.contains("pc_") || name.contains("root") || name.contains("privilege") ||
                    name.contains("su") || cmd.contains("su -c") || cmd.contains("pc_act") ->
                    DotMatrixDecision(DotMatrixState.TOOL_ROOT, context.getString(R.string.dot_caption_tool_root, runningTool.toolName))
                name.contains("read") || name.contains("search") || name.contains("grep") ||
                    name.contains("find") || name.contains("list") || name.contains("browser") ||
                    name.contains("web") || name.contains("fetch") ->
                    DotMatrixDecision(DotMatrixState.TOOL_SEARCH, context.getString(R.string.dot_caption_tool_search, runningTool.toolName))
                else ->
                    DotMatrixDecision(DotMatrixState.TOOL_RUN, context.getString(R.string.dot_caption_tool_run, runningTool.toolName))
            }
        }

        // 2. 检测流式思考尾部语义：捕捉「想岔了 / 破案了 / 发现报错」
        val activeThinking = messages.lastOrNull {
            it is ThinkingMessageUi && it.isStreaming
        } as? ThinkingMessageUi
        if (activeThinking != null) {
            val tail = activeThinking.content.takeLast(140).lowercase()
            val lastBacktrack = BACKTRACK_KEYWORDS.maxOfOrNull { tail.lastIndexOf(it) } ?: -1
            val lastEureka = EUREKA_KEYWORDS.maxOfOrNull { tail.lastIndexOf(it) } ?: -1
            val lastPanic = PANIC_KEYWORDS.maxOfOrNull { tail.lastIndexOf(it) } ?: -1
            val best = maxOf(lastBacktrack, lastEureka, lastPanic)
            if (best >= 0) {
                return when (best) {
                    lastBacktrack -> DotMatrixDecision(DotMatrixState.BACKTRACK, context.getString(R.string.dot_caption_backtrack))
                    lastEureka -> DotMatrixDecision(DotMatrixState.EUREKA, context.getString(R.string.dot_caption_eureka))
                    else -> DotMatrixDecision(DotMatrixState.TOOL_PANIC, context.getString(R.string.dot_caption_panic_scan))
                }
            }
            return DotMatrixDecision(DotMatrixState.THINKING, context.getString(R.string.dot_caption_thinking_overload))
        }

        // 3. 若本轮刚结束的最后一个工具调用失败且模型仍在流式续推 -> 切「汗流浃背抢修」
        val recentTool = messages.takeLast(3).lastOrNull { it is ToolActivityMessageUi } as? ToolActivityMessageUi
        if (recentTool != null && recentTool.status == ToolActivityStatusUi.Failed) {
            return DotMatrixDecision(DotMatrixState.TOOL_PANIC, context.getString(R.string.dot_caption_tool_panic))
        }

        return DotMatrixDecision(DotMatrixState.RUNNING, context.getString(R.string.dot_caption_generating))
    }

    val tail = messages.lastOrNull()
    if (tail is SystemNoticeMessageUi) {
        return when (tail.code) {
            SystemNoticeCode.RuntimeFailed, SystemNoticeCode.Interrupted ->
                DotMatrixDecision(DotMatrixState.ERROR, context.getString(R.string.dot_caption_interrupted))
            SystemNoticeCode.Stopped ->
                DotMatrixDecision(DotMatrixState.PAUSED, context.getString(R.string.dot_caption_paused))
            else -> DotMatrixDecision(DotMatrixState.IDLE, "")
        }
    }
    if (tail is ToolActivityMessageUi && tail.status == ToolActivityStatusUi.Failed) {
        return DotMatrixDecision(DotMatrixState.ERROR, context.getString(R.string.dot_caption_tool_failed))
    }
    return DotMatrixDecision(DotMatrixState.IDLE, "")
}

// =============================================================================
// 4. 高精 LED 点阵屏组件（直接替换原 LiveDotMatrixCore，兼容原有参数）
// =============================================================================

@Composable
internal fun LiveDotMatrixCore(
    state: DotMatrixState,
    modifier: Modifier = Modifier,
    dotSize: Dp = 3.2.dp,
    gap: Dp = 2.6.dp,
    canvasSize: Dp = 38.dp,
    onPulseClick: () -> Unit = {},
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var pulseProgress by remember { mutableFloatStateOf(-1f) }

    val boxCorner = if (canvasSize <= 30.dp) 9.dp else 10.dp
    val innerPad = if (canvasSize <= 30.dp) 2.5.dp else 3.dp

    Box(
        modifier = modifier
            .size(canvasSize + 6.dp)
            .clip(RoundedCornerShape(boxCorner))
            .background(Color(0xFF07080A))
            .border(0.75.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(boxCorner))
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onPulseClick()
                scope.launch {
                    for (step in 0..8) {
                        pulseProgress = step / 8f
                        delay(42L)
                    }
                    pulseProgress = -1f
                }
            }
            .padding(innerPad),
        contentAlignment = Alignment.Center,
    ) {
        HighResDotMatrixCanvas(
            state = state,
            resolution = DotMatrixStore.resolution,
            colorMode = DotMatrixStore.colorMode,
            ditherEnabled = DotMatrixStore.ditherEnabled,
            contrast = DotMatrixStore.contrast,
            customAnimation = DotMatrixStore.resolveCustomFor(state),
            idleUseDoge = DotMatrixStore.idleUseDoge,
            pulseProgress = pulseProgress,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
internal fun HighResDotMatrixCanvas(
    state: DotMatrixState,
    resolution: DotMatrixResolution,
    colorMode: DotMatrixColorMode,
    ditherEnabled: Boolean,
    contrast: Float,
    customAnimation: CustomDotMatrixAnimation?,
    idleUseDoge: Boolean,
    pulseProgress: Float = -1f,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    val n = resolution.size
    var frameIndex by remember(state, customAnimation) { mutableIntStateOf(0) }

    val frameCount = customAnimation?.frames?.size
        ?: BuiltinMemeMatrixLibrary.framesFor(state, idleUseDoge).size

    LaunchedEffect(state, customAnimation, idleUseDoge) {
        frameIndex = 0
        if (frameCount <= 1) return@LaunchedEffect
        while (true) {
            val delayMs = if (customAnimation != null && customAnimation.frames.isNotEmpty()) {
                customAnimation.frames[frameIndex % customAnimation.frames.size].delayMs
            } else {
                BuiltinMemeMatrixLibrary.intervalFor(state)
            }
            delay(delayMs.coerceIn(45L, 2000L))
            frameIndex = (frameIndex + 1) % frameCount
        }
    }

    val pixelColors = remember(
        state,
        frameIndex,
        n,
        colorMode,
        ditherEnabled,
        contrast,
        customAnimation,
        idleUseDoge,
        palette.accent,
    ) {
        if (customAnimation != null && customAnimation.frames.isNotEmpty()) {
            val rawFrame = customAnimation.frames[frameIndex % customAnimation.frames.size]
            quantizeFrameToLedColors(
                frame = rawFrame,
                targetN = n,
                colorMode = colorMode,
                dither = ditherEnabled,
                contrast = contrast,
                accentColor = palette.accent,
            )
        } else {
            val frames = BuiltinMemeMatrixLibrary.framesFor(state, idleUseDoge)
            val ascii = frames[frameIndex % frames.size]
            renderBuiltinMemeToLedColors(
                ascii16 = ascii,
                targetN = n,
                colorMode = colorMode,
                accentColor = palette.accent,
            )
        }
    }

    Canvas(modifier = modifier) {
        drawRoundRect(
            color = Color(0xFF07080A),
            size = size,
            cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
        )
        val pad = size.minDimension * 0.04f
        val usable = size.minDimension - pad * 2f
        val cell = usable / n
        val gap = (cell * 0.22f).coerceAtLeast(0.8f)
        val dot = (cell - gap).coerceAtLeast(1f)
        val corner = CornerRadius(dot * 0.34f, dot * 0.34f)
        val offColor = Color.White.copy(alpha = 0.068f)
        val cx = (n - 1) / 2f
        val cy = (n - 1) / 2f
        val pulseRadius = if (pulseProgress >= 0f) pulseProgress * (n * 0.85f) else -10f

        for (y in 0 until n) {
            val py = pad + y * cell + gap / 2f
            for (x in 0 until n) {
                val px = pad + x * cell + gap / 2f
                val idx = y * n + x
                val cInt = pixelColors[idx]
                val finalColor = when {
                    pulseProgress >= 0f && abs(hypot(x - cx, y - cy) - pulseRadius) < 1.15f -> palette.accent
                    cInt == 0 -> offColor
                    else -> Color(cInt)
                }
                drawRoundRect(
                    color = finalColor,
                    topLeft = Offset(px, py),
                    size = Size(dot, dot),
                    cornerRadius = corner,
                )
            }
        }
    }
}

// =============================================================================
// 5. 应用内「点阵屏工坊」弹窗（选状态梗图 / 上传 GIF 自动转点阵 / 调像素与色彩）
// =============================================================================

@Composable
internal fun DotMatrixStudioDialog(
    visible: Boolean,
    currentState: DotMatrixState,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val context = LocalContext.current
    val palette = LocalInstrumentPalette.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    var previewState by remember(visible) { mutableStateOf(currentState) }
    var bindGlobally by remember(visible) { mutableStateOf(false) }
    var statusTip by remember(visible) { mutableStateOf<String?>(null) }
    var decoding by remember { mutableStateOf(false) }

    val targetSlot = if (bindGlobally) DotMatrixStore.SLOT_GLOBAL else previewState.name
    val activeCustom = DotMatrixStore.customAnimations[targetSlot]
        ?: DotMatrixStore.resolveCustomFor(previewState)

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        decoding = true
        statusTip = context.getString(R.string.dot_studio_decoding)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                decodeUriToDotMatrixAnimation(context, uri)
            }
            decoding = false
            result.onSuccess { anim ->
                DotMatrixStore.setCustomAnimation(context, targetSlot, anim)
                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                val slotLabel = if (bindGlobally) context.getString(R.string.dot_studio_global_slot) else previewState.tag
                statusTip = context.getString(R.string.dot_studio_bound_ok, anim.frames.size, slotLabel)
            }.onFailure { err ->
                statusTip = context.getString(
                    R.string.dot_studio_decode_failed,
                    err.message ?: context.getString(R.string.dot_studio_unsupported_img),
                )
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.62f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .padding(horizontal = 14.dp, vertical = 18.dp)
                .navigationBarsPadding(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 650.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(palette.elevated)
                    .border(1.dp, palette.lineStrong, RoundedCornerShape(24.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .verticalScroll(rememberScrollState())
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
                            text = stringResource(R.string.dot_studio_header),
                            style = InstrumentType.sectionHeader,
                            color = palette.accent,
                        )
                        Text(
                            text = "${DotMatrixStore.resolution.label} · ${stringResource(DotMatrixStore.colorMode.labelRes)}",
                            style = InstrumentType.cardTitle,
                            color = palette.textPrimary,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.surface)
                            .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(10.dp))
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.Close,
                            stringResource(R.string.action_close),
                            modifier = Modifier.size(16.dp),
                            tint = palette.textSecondary,
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(palette.surface)
                        .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(18.dp))
                        .padding(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(152.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF07080A))
                            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
                            .padding(8.dp),
                    ) {
                        HighResDotMatrixCanvas(
                            state = previewState,
                            resolution = DotMatrixStore.resolution,
                            colorMode = DotMatrixStore.colorMode,
                            ditherEnabled = DotMatrixStore.ditherEnabled,
                            contrast = DotMatrixStore.contrast,
                            customAnimation = activeCustom,
                            idleUseDoge = DotMatrixStore.idleUseDoge,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Text(
                        text = activeCustom?.let {
                            stringResource(R.string.dot_studio_custom_preview, it.name, it.frames.size)
                        } ?: (
                            stringResource(previewState.titleRes) + " · " +
                                stringResource(previewState.subtitleRes)
                            ),
                        style = InstrumentType.label,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                InstrumentSectionHeader(title = stringResource(R.string.dot_studio_sec_states))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    DotMatrixState.entries.forEach { st ->
                        val selected = !bindGlobally && st == previewState
                        val hasCustom = DotMatrixStore.customAnimations.containsKey(st.name)
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) palette.accentSoft else palette.surface)
                                .border(
                                    width = if (selected) 1.dp else 0.75.dp,
                                    color = if (selected) palette.accent else palette.lineSubtle,
                                    shape = RoundedCornerShape(12.dp),
                                )
                                .clickable {
                                    bindGlobally = false
                                    previewState = st
                                }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = if (hasCustom) "${st.tag} · GIF" else st.tag,
                                style = InstrumentType.monoBadge,
                                color = if (selected) palette.accent else palette.textMuted,
                            )
                            Text(
                                text = stringResource(st.titleRes),
                                style = InstrumentType.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.textPrimary,
                            )
                        }
                    }
                }

                if (previewState == DotMatrixState.IDLE && !bindGlobally && activeCustom == null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .instrumentSurface(
                                shape = RoundedCornerShape(14.dp),
                                elevation = InstrumentElevation.Raised,
                            )
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.dot_studio_idle_doge),
                            style = InstrumentType.label,
                            color = palette.textPrimary,
                        )
                        InstrumentToggleSwitch(
                            checked = DotMatrixStore.idleUseDoge,
                            onCheckedChange = { DotMatrixStore.updateConfig(context, newIdleUseDoge = it) },
                        )
                    }
                }

                InstrumentSectionHeader(title = stringResource(R.string.dot_studio_sec_upload))
                InstrumentSegmentedTabs(
                    tabs = listOf(stringResource(R.string.dot_studio_scope_state, previewState.tag), stringResource(R.string.dot_studio_scope_global)),
                    selectedIndex = if (bindGlobally) 1 else 0,
                    onSelect = { bindGlobally = it == 1 },
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.accent)
                            .clickable(enabled = !decoding) { mediaPicker.launch("image/*") }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.UploadFile, null, modifier = Modifier.size(16.dp), tint = Color.White)
                        Spacer(Modifier.size(6.dp))
                        Text(
                            text = if (decoding) stringResource(R.string.dot_studio_upload_busy) else stringResource(R.string.dot_studio_upload_btn),
                            style = InstrumentType.label.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }

                    if (DotMatrixStore.customAnimations.containsKey(targetSlot)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.surface)
                                .border(0.75.dp, palette.lineStrong, RoundedCornerShape(12.dp))
                                .clickable {
                                    DotMatrixStore.clearCustomAnimation(context, targetSlot)
                                    statusTip = context.getString(R.string.dot_studio_restored_builtin)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.dot_studio_clear_custom), modifier = Modifier.size(18.dp), tint = palette.accent)
                        }
                    }
                }

                statusTip?.let { tip ->
                    Text(text = tip, style = InstrumentType.caption, color = palette.accent)
                }

                InstrumentSectionHeader(title = stringResource(R.string.dot_studio_sec_hardware))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.dot_studio_resolution),
                        style = InstrumentType.label,
                        color = palette.textSecondary,
                    )
                    InstrumentSegmentedTabs(
                        tabs = DotMatrixResolution.entries.map { it.size.toString() },
                        selectedIndex = DotMatrixResolution.entries.indexOf(DotMatrixStore.resolution),
                        onSelect = { idx ->
                            DotMatrixStore.updateConfig(context, newResolution = DotMatrixResolution.entries[idx])
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.dot_studio_led_color),
                        style = InstrumentType.label,
                        color = palette.textSecondary,
                    )
                    InstrumentSegmentedTabs(
                        tabs = DotMatrixColorMode.entries.map { stringResource(it.labelRes) },
                        selectedIndex = DotMatrixColorMode.entries.indexOf(DotMatrixStore.colorMode),
                        onSelect = { idx ->
                            DotMatrixStore.updateConfig(context, newColorMode = DotMatrixColorMode.entries[idx])
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.dot_studio_dither), style = InstrumentType.label, color = palette.textSecondary)
                    InstrumentToggleSwitch(
                        checked = DotMatrixStore.ditherEnabled,
                        onCheckedChange = { DotMatrixStore.updateConfig(context, newDither = it) },
                    )
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(stringResource(R.string.dot_studio_contrast), style = InstrumentType.caption, color = palette.textSecondary)
                        Text(
                            text = "%.2f".format(DotMatrixStore.contrast),
                            style = InstrumentType.monoCaption,
                            color = palette.accent,
                        )
                    }
                    Slider(
                        value = DotMatrixStore.contrast,
                        onValueChange = { DotMatrixStore.updateConfig(context, newContrast = it) },
                        valueRange = 0.65f..1.75f,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

// =============================================================================
// 6. 像素量化与 Floyd-Steinberg 抖动转换管线
// =============================================================================

private fun quantizeFrameToLedColors(
    frame: DotMatrixRawFrame,
    targetN: Int,
    colorMode: DotMatrixColorMode,
    dither: Boolean,
    contrast: Float,
    accentColor: Color,
): IntArray {
    val srcArgb = if (frame.size == targetN) {
        frame.argb
    } else {
        downsampleArgbSquare(frame.argb, frame.size, frame.size, targetN)
    }
    val out = IntArray(targetN * targetN)
    val accentInt = packColorInt(accentColor)

    if (colorMode == DotMatrixColorMode.RGB_LED) {
        for (i in srcArgb.indices) {
            val c = srcArgb[i]
            val a = (c ushr 24) and 0xFF
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val lum = (0.299f * r + 0.587f * g + 0.114f * b) * contrast
            if (a < 40 || lum < 24f) {
                out[i] = 0
            } else {
                val boost = contrast.coerceAtMost(1.3f)
                val nr = (r * boost).toInt().coerceIn(0, 255)
                val ng = (g * boost).toInt().coerceIn(0, 255)
                val nb = (b * boost).toInt().coerceIn(0, 255)
                out[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
        }
        return out
    }

    val lumBuf = FloatArray(targetN * targetN)
    val hotMask = BooleanArray(targetN * targetN)
    for (i in srcArgb.indices) {
        val c = srcArgb[i]
        val a = (c ushr 24) and 0xFF
        val r = (c ushr 16) and 0xFF
        val g = (c ushr 8) and 0xFF
        val b = c and 0xFF
        val l = if (a < 40) 0f else ((0.299f * r + 0.587f * g + 0.114f * b) / 255f) * contrast
        lumBuf[i] = l.coerceIn(0f, 1f)
        if (a > 80 && r > 155 && r - max(g, b) > 55) hotMask[i] = true
    }

    val primaryLit = if (colorMode == DotMatrixColorMode.PHOSPHOR_GREEN) 0xFF34D399.toInt() else 0xFFF4F5F7.toInt()
    val hotLit = if (colorMode == DotMatrixColorMode.PHOSPHOR_GREEN) 0xFFA7F3D0.toInt() else accentInt

    for (y in 0 until targetN) {
        for (x in 0 until targetN) {
            val idx = y * targetN + x
            val oldVal = lumBuf[idx]
            val newVal = if (oldVal > 0.48f) 1f else 0f
            if (dither) {
                val err = oldVal - newVal
                if (x + 1 < targetN) lumBuf[idx + 1] += err * (7f / 16f)
                if (y + 1 < targetN) {
                    if (x > 0) lumBuf[idx + targetN - 1] += err * (3f / 16f)
                    lumBuf[idx + targetN] += err * (5f / 16f)
                    if (x + 1 < targetN) lumBuf[idx + targetN + 1] += err * (1f / 16f)
                }
            }
            out[idx] = when {
                newVal == 0f && !hotMask[idx] -> 0
                hotMask[idx] -> hotLit
                else -> primaryLit
            }
        }
    }
    return out
}

private fun renderBuiltinMemeToLedColors(
    ascii16: List<String>,
    targetN: Int,
    colorMode: DotMatrixColorMode,
    accentColor: Color,
): IntArray {
    val out = IntArray(targetN * targetN)
    val accentInt = packColorInt(accentColor)
    for (y in 0 until targetN) {
        val sy = min(15, (y * 16) / targetN)
        val row = ascii16[sy]
        for (x in 0 until targetN) {
            val sx = min(15, (x * 16) / targetN)
            val ch = row.getOrElse(sx) { '.' }
            out[y * targetN + x] = when {
                ch == '.' -> 0
                colorMode == DotMatrixColorMode.PHOSPHOR_GREEN ->
                    if (ch == '!') 0xFFA7F3D0.toInt() else 0xFF34D399.toInt()
                else -> when (ch) {
                    '#' -> 0xFFF4F5F7.toInt()
                    '!' -> accentInt
                    '+' -> 0xFF28C878.toInt()
                    '~' -> 0xFFF5A524.toInt()
                    '*' -> 0xFF38BDF8.toInt()
                    else -> 0xFFF4F5F7.toInt()
                }
            }
        }
    }
    return out
}

private fun packColorInt(color: Color): Int {
    val a = (color.alpha * 255f).toInt().coerceIn(0, 255)
    val r = (color.red * 255f).toInt().coerceIn(0, 255)
    val g = (color.green * 255f).toInt().coerceIn(0, 255)
    val b = (color.blue * 255f).toInt().coerceIn(0, 255)
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}

private fun downsampleArgbSquare(src: IntArray, srcW: Int, srcH: Int, targetSize: Int): IntArray {
    val side = min(srcW, srcH).coerceAtLeast(1)
    val sx0 = (srcW - side) / 2
    val sy0 = (srcH - side) / 2
    val out = IntArray(targetSize * targetSize)
    val step = side.toFloat() / targetSize.toFloat()

    for (ty in 0 until targetSize) {
        val yStart = sy0 + (ty * step).toInt()
        val yEnd = max(yStart + 1, sy0 + ((ty + 1) * step).toInt()).coerceAtMost(srcH)
        for (tx in 0 until targetSize) {
            val xStart = sx0 + (tx * step).toInt()
            val xEnd = max(xStart + 1, sx0 + ((tx + 1) * step).toInt()).coerceAtMost(srcW)
            var aSum = 0L
            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            var count = 0
            for (y in yStart until yEnd) {
                val rowOff = y * srcW
                for (x in xStart until xEnd) {
                    val c = src[rowOff + x]
                    aSum += (c ushr 24) and 0xFF
                    rSum += (c ushr 16) and 0xFF
                    gSum += (c ushr 8) and 0xFF
                    bSum += c and 0xFF
                    count++
                }
            }
            if (count > 0) {
                val a = (aSum / count).toInt()
                val r = (rSum / count).toInt()
                val g = (gSum / count).toInt()
                val b = (bSum / count).toInt()
                out[ty * targetSize + tx] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }
    return out
}

// =============================================================================
// 7. 零依赖纯 Kotlin GIF87a/GIF89a 逐帧解码器（支持静态图回退）
// =============================================================================

private fun decodeUriToDotMatrixAnimation(
    context: Context,
    uri: Uri,
): Result<CustomDotMatrixAnimation> = runCatching {
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        ?: error(context.getString(R.string.dot_studio_read_file_failed))
    require(bytes.isNotEmpty()) { context.getString(R.string.dot_studio_file_empty) }

    val displayName = uri.lastPathSegment?.substringAfterLast('/')?.take(24) ?: "custom.gif"

    val gifFrames = PureGifDecoder.decodeToSquareFrames(bytes, targetSize = 24, maxFrames = 40)
    if (gifFrames != null && gifFrames.isNotEmpty()) {
        return@runCatching CustomDotMatrixAnimation(name = displayName, frames = gifFrames)
    }

    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        ?: error(context.getString(R.string.dot_studio_decode_image_failed))
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    val square = downsampleArgbSquare(pixels, bitmap.width, bitmap.height, 24)
    bitmap.recycle()
    CustomDotMatrixAnimation(
        name = displayName,
        frames = listOf(DotMatrixRawFrame(size = 24, argb = square, delayMs = 500L)),
    )
}

private object PureGifDecoder {
    fun decodeToSquareFrames(
        bytes: ByteArray,
        targetSize: Int = 24,
        maxFrames: Int = 40,
    ): List<DotMatrixRawFrame>? {
        if (bytes.size < 14) return null
        val header = String(bytes, 0, 6, Charsets.US_ASCII)
        if (header != "GIF87a" && header != "GIF89a") return null

        var pos = 6
        fun readU8(): Int = if (pos < bytes.size) bytes[pos++].toInt() and 0xFF else 0
        fun readU16(): Int = readU8() or (readU8() shl 8)
        fun readColorTable(count: Int): IntArray {
            val tbl = IntArray(count)
            for (i in 0 until count) {
                val r = readU8()
                val g = readU8()
                val b = readU8()
                tbl[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            return tbl
        }
        fun readSubBlocks(): ByteArray {
            val chunks = ArrayList<ByteArray>()
            var total = 0
            while (pos < bytes.size) {
                val len = readU8()
                if (len == 0) break
                val actual = min(len, bytes.size - pos)
                val slice = bytes.copyOfRange(pos, pos + actual)
                pos += actual
                chunks.add(slice)
                total += actual
            }
            val out = ByteArray(total)
            var off = 0
            for (c in chunks) {
                System.arraycopy(c, 0, out, off, c.size)
                off += c.size
            }
            return out
        }

        val lsdW = readU16()
        val lsdH = readU16()
        if (lsdW <= 0 || lsdH <= 0 || lsdW > 4096 || lsdH > 4096) return null
        val packed = readU8()
        readU8()
        readU8()

        val hasGct = (packed and 0x80) != 0
        val gct = if (hasGct) readColorTable(1 shl ((packed and 0x07) + 1)) else IntArray(256)

        val canvas = IntArray(lsdW * lsdH)
        val rawFrames = ArrayList<DotMatrixRawFrame>()
        var delayMs = 100L
        var disposal = 0
        var hasTrans = false
        var transIdx = 0

        while (pos < bytes.size) {
            when (readU8()) {
                0x3B -> break
                0x21 -> {
                    val label = readU8()
                    if (label == 0xF9) {
                        val size = readU8()
                        if (size >= 4) {
                            val flags = readU8()
                            disposal = (flags ushr 2) and 0x07
                            hasTrans = (flags and 0x01) != 0
                            delayMs = max(40L, readU16().toLong() * 10L)
                            transIdx = readU8()
                            repeat((size - 4).coerceAtLeast(0)) { readU8() }
                        }
                        readSubBlocks()
                    } else {
                        readSubBlocks()
                    }
                }
                0x2C -> {
                    val left = readU16()
                    val top = readU16()
                    val w = readU16()
                    val h = readU16()
                    val imgPacked = readU8()
                    if (w <= 0 || h <= 0 || w.toLong() * h.toLong() > 16_777_216L) return null
                    val hasLct = (imgPacked and 0x80) != 0
                    val interlaced = (imgPacked and 0x40) != 0
                    val ct = if (hasLct) readColorTable(1 shl ((imgPacked and 0x07) + 1)) else gct
                    val minCodeSize = readU8().coerceIn(2, 11)
                    val lzwBytes = readSubBlocks()
                    val indices = lzwDecode(minCodeSize, lzwBytes, w * h)

                    val prevSnapshot = if (disposal == 3) canvas.copyOf() else null
                    val rowMap = if (interlaced) buildInterlaceMap(h) else null

                    for (iy in 0 until h) {
                        val dy = top + (rowMap?.get(iy) ?: iy)
                        if (dy !in 0 until lsdH) continue
                        val rowOff = dy * lsdW
                        val srcOff = iy * w
                        for (ix in 0 until w) {
                            val dx = left + ix
                            if (dx !in 0 until lsdW) continue
                            val ci = indices[srcOff + ix].toInt() and 0xFF
                            if (hasTrans && ci == transIdx) continue
                            if (ci < ct.size) canvas[rowOff + dx] = ct[ci]
                        }
                    }

                    rawFrames.add(
                        DotMatrixRawFrame(
                            size = targetSize,
                            argb = downsampleArgbSquare(canvas, lsdW, lsdH, targetSize),
                            delayMs = delayMs,
                        ),
                    )

                    if (disposal == 2) {
                        for (iy in 0 until h) {
                            val dy = top + iy
                            if (dy !in 0 until lsdH) continue
                            val rowOff = dy * lsdW
                            for (ix in 0 until w) {
                                val dx = left + ix
                                if (dx in 0 until lsdW) canvas[rowOff + dx] = 0
                            }
                        }
                    } else if (disposal == 3 && prevSnapshot != null) {
                        System.arraycopy(prevSnapshot, 0, canvas, 0, canvas.size)
                    }

                    delayMs = 100L
                    disposal = 0
                    hasTrans = false
                    if (rawFrames.size >= maxFrames * 3) break
                }
                else -> break
            }
        }

        if (rawFrames.isEmpty()) return null
        if (rawFrames.size <= maxFrames) return rawFrames
        val stride = rawFrames.size.toFloat() / maxFrames.toFloat()
        return List(maxFrames) { i ->
            val idx = (i * stride).toInt().coerceIn(0, rawFrames.lastIndex)
            val f = rawFrames[idx]
            f.copy(delayMs = (f.delayMs * stride).toLong().coerceIn(45L, 1500L))
        }
    }

    private fun buildInterlaceMap(h: Int): IntArray {
        val map = IntArray(h)
        val starts = intArrayOf(0, 4, 2, 1)
        val steps = intArrayOf(8, 8, 4, 2)
        var idx = 0
        for (p in 0 until 4) {
            var y = starts[p]
            while (y < h && idx < h) {
                map[idx++] = y
                y += steps[p]
            }
        }
        return map
    }

    private fun lzwDecode(minCodeSize: Int, data: ByteArray, pixelCount: Int): ByteArray {
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1
        var codeSize = minCodeSize + 1
        var codeMask = (1 shl codeSize) - 1
        var available = clearCode + 2
        val prefix = IntArray(4096)
        val suffix = ByteArray(4096)
        val stack = ByteArray(4097)
        for (i in 0 until clearCode) suffix[i] = i.toByte()

        val out = ByteArray(pixelCount)
        var outPos = 0
        var bitBuf = 0
        var bitCnt = 0
        var dataPos = 0
        var oldCode = -1
        var firstChar = 0

        while (outPos < pixelCount) {
            while (bitCnt < codeSize && dataPos < data.size) {
                bitBuf = bitBuf or ((data[dataPos++].toInt() and 0xFF) shl bitCnt)
                bitCnt += 8
            }
            if (bitCnt < codeSize) break
            var code = bitBuf and codeMask
            bitBuf = bitBuf ushr codeSize
            bitCnt -= codeSize

            if (code == clearCode) {
                codeSize = minCodeSize + 1
                codeMask = (1 shl codeSize) - 1
                available = clearCode + 2
                oldCode = -1
                continue
            }
            if (code == eoiCode) break
            if (oldCode == -1) {
                if (code < 4096) {
                    out[outPos++] = suffix[code]
                    oldCode = code
                    firstChar = suffix[code].toInt() and 0xFF
                }
                continue
            }
            val inCode = code
            var top = 0
            if (code >= available) {
                stack[top++] = firstChar.toByte()
                code = oldCode
            }
            while (code >= clearCode && code < 4096 && top < 4096) {
                stack[top++] = suffix[code]
                code = prefix[code]
            }
            firstChar = suffix[code.coerceIn(0, 4095)].toInt() and 0xFF
            stack[top++] = firstChar.toByte()
            if (available < 4096) {
                prefix[available] = oldCode
                suffix[available] = firstChar.toByte()
                available++
                if ((available and codeMask) == 0 && codeSize < 12) {
                    codeSize++
                    codeMask = (1 shl codeSize) - 1
                }
            }
            oldCode = inCode
            while (top > 0 && outPos < pixelCount) {
                out[outPos++] = stack[--top]
            }
        }
        return out
    }
}

// =============================================================================
// 8. 内置 16×16 全套实时语义玩梗像素帧库（12 种状态，每帧严格 16×16）
// =============================================================================

private object BuiltinMemeMatrixLibrary {
    fun intervalFor(state: DotMatrixState): Long = when (state) {
        DotMatrixState.IDLE -> 520L
        DotMatrixState.THINKING -> 260L
        DotMatrixState.BACKTRACK -> 270L
        DotMatrixState.EUREKA -> 250L
        DotMatrixState.TOOL_SEARCH -> 220L
        DotMatrixState.TOOL_ROOT -> 185L
        DotMatrixState.TOOL_PANIC -> 175L
        DotMatrixState.RUNNING, DotMatrixState.TOOL_RUN -> 160L
        DotMatrixState.SUCCESS -> 320L
        DotMatrixState.ERROR -> 360L
        DotMatrixState.PAUSED -> 480L
    }

    fun framesFor(state: DotMatrixState, idleUseDoge: Boolean): List<List<String>> = when (state) {
        DotMatrixState.IDLE -> if (idleUseDoge) DOGE_FRAMES else CAT_IDLE_FRAMES
        DotMatrixState.THINKING -> CPU_SMOKE_FRAMES
        DotMatrixState.BACKTRACK -> BACKTRACK_FRAMES
        DotMatrixState.EUREKA -> EUREKA_FRAMES
        DotMatrixState.TOOL_SEARCH -> SEARCH_FRAMES
        DotMatrixState.TOOL_ROOT -> ROOT_HACKER_FRAMES
        DotMatrixState.TOOL_PANIC -> PANIC_FRAMES
        DotMatrixState.RUNNING, DotMatrixState.TOOL_RUN -> BONGO_CAT_FRAMES
        DotMatrixState.SUCCESS -> DEAL_WITH_IT_FRAMES
        DotMatrixState.ERROR -> DEAD_ERROR_FRAMES
        DotMatrixState.PAUSED -> SLEEP_ZZZ_FRAMES
    }

    private val CAT_IDLE_FRAMES = listOf(
        listOf(
            "................",
            "..#..........#..",
            "..##........##..",
            "..###.####.###..",
            "..############..",
            ".#............#.",
            ".#..##....##..#.",
            ".#..##....##..#.",
            ".#............#.",
            ".#.!...##...!.#.",
            ".#...#.##.#...#.",
            ".#....#..#....#.",
            "..#..........#..",
            "...##########...",
            ".......!!.......",
            "................",
        ),
        listOf(
            "................",
            "..#..........#..",
            "..##........##..",
            "..###.####.###..",
            "..############..",
            ".#............#.",
            ".#............#.",
            ".#.###....###.#.",
            ".#............#.",
            ".#.!...##...!.#.",
            ".#...#.##.#...#.",
            ".#....#..#....#.",
            "..#..........#..",
            "...##########...",
            ".......!!.......",
            "................",
        ),
        listOf(
            "................",
            "..#..........#..",
            "..##........##..",
            "..###.####.###..",
            "..############..",
            ".#............#.",
            ".#...##....##.#.",
            ".#...##....##.#.",
            ".#............#.",
            ".#.!...##...!.#.",
            ".#...#.##.#...#.",
            ".#....#..#....#.",
            "..#..........#..",
            "...##########...",
            ".......!!.......",
            "................",
        ),
    )

    private val DOGE_FRAMES = listOf(
        listOf(
            "....~~~~~~~~....",
            "..~~........~~..",
            ".~............~.",
            ".~.##......##.~.",
            ".~...##..##...~.",
            ".~..##....##..~.",
            ".~.##......##.~.",
            ".~............~.",
            ".~.!........!.~.",
            ".~..#......#..~.",
            ".~...######...~.",
            ".~............~.",
            "..~~........~~..",
            "....~~~~~~~~....",
            "................",
            "................",
        ),
        listOf(
            "....~~~~~~~~....",
            "..~~........~~..",
            ".~............~.",
            ".~.##......##.~.",
            ".~....##.##...~.",
            ".~...##...##..~.",
            ".~..##.....##.~.",
            ".~............~.",
            ".~.!!......!!.~.",
            ".~..#......#..~.",
            ".~...######...~.",
            ".~............~.",
            "..~~........~~..",
            "....~~~~~~~~....",
            "................",
            "................",
        ),
    )

    private val CPU_SMOKE_FRAMES = listOf(
        listOf(
            "....~.....!.....",
            ".....!.....~....",
            "....~..!!..~....",
            "....########....",
            "..##........##..",
            ".#............#.",
            ".#..###..###..#.",
            ".#..#.#..#.#.*#.",
            ".#..###..###..#.",
            ".#............#.",
            ".#.....~~.....#.",
            ".#....~..~....#.",
            "..##........##..",
            "....########....",
            "..!!............",
            "................",
        ),
        listOf(
            ".....!.....~....",
            "....~..!!..~....",
            ".....!....!.....",
            "....########....",
            "..##........##..",
            ".#............#.",
            ".#..###..###.*#.",
            ".#..##...##..*#.",
            ".#..###..###..#.",
            ".#............#.",
            ".#....~..~....#.",
            ".#.....~~.....#.",
            "..##........##..",
            "....########....",
            "..!!!!!.........",
            "................",
        ),
        listOf(
            "...~....!....~..",
            "....!....~..!...",
            ".....~..!!......",
            "....########....",
            "..##........##..",
            ".#............#.",
            ".#..###..###..#.",
            ".#...##...##..#.",
            ".#..###..###.*#.",
            ".#...........*#.",
            ".#.....~~.....#.",
            ".#....~..~....#.",
            "..##........##..",
            "....########....",
            "..!!!!!!!!......",
            "................",
        ),
        listOf(
            "....!......~....",
            ".....~..!!..~...",
            "....!......!....",
            "....########....",
            "..##........##..",
            ".#............#.",
            ".#..###..###..#.",
            ".#..#.#..#.#..#.",
            ".#..###..###..#.",
            ".#...........*#.",
            ".#....~~~~....#.",
            ".#............#.",
            "..##........##..",
            "....########....",
            "..!!!!!!!!!!!!..",
            "................",
        ),
    )

    private val BACKTRACK_FRAMES = listOf(
        listOf(
            ".!~..........~!.",
            "..~!........!~..",
            "....########....",
            "..##........##..",
            ".#..~~....~~..#.",
            ".#............#.",
            ".#.###....###.#.",
            ".#.#.#....#.#*#.",
            ".#.###....###*#.",
            ".#............#.",
            ".#....~~~~....#.",
            ".#...~....~...#.",
            "..##........##..",
            "....########....",
            "....!...~...!...",
            "................",
        ),
        listOf(
            "..~~........!...",
            "...!~......~!...",
            "....########....",
            "..##........##..",
            ".#............#.",
            ".#..~~....~~..#.",
            ".#.###....###.#.",
            ".#.##......##.#.",
            ".#.###....###.#.",
            ".#...........*#.",
            ".#.....~~....*#.",
            ".#....~..~....#.",
            "..##........##..",
            "....########....",
            "..~....!!....~..",
            "................",
        ),
        listOf(
            "....!~....~!....",
            ".....~....~.....",
            "....########....",
            "..##........##..",
            ".#..~~....~~..#.",
            ".#............#.",
            ".#..##....##..#.",
            ".#.#..#..#..#*#.",
            ".#..##....##..#.",
            ".#............#.",
            ".#.....##.....#.",
            ".#....#..#....#.",
            "..##...##...##..",
            "....########....",
            "...!~..!!..~!...",
            "................",
        ),
    )

    private val EUREKA_FRAMES = listOf(
        listOf(
            ".......~........",
            ".....~.~.~......",
            "......~~~.......",
            ".....~###~......",
            "......~~~.......",
            ".......#........",
            "....########....",
            "..##........##..",
            ".#..#......#..#.",
            ".#.#.#....#.#.#.",
            ".#............#.",
            ".#...#....#...#.",
            ".#....####....#.",
            "..##........##..",
            "....########....",
            "................",
        ),
        listOf(
            "...~...~...~....",
            "....~.~#~.~.....",
            "..~..~###~..~...",
            ".....~###~......",
            "....~.~#~.~.....",
            ".......#........",
            "....########....",
            "..##........##..",
            ".#..#......#..#.",
            ".#.#.#....#.#.#.",
            ".#............#.",
            ".#..!!....!!..#.",
            ".#....####....#.",
            "..##........##..",
            "....########....",
            "..+..........+..",
        ),
        listOf(
            "......+~+.......",
            "....~.~#~.~.....",
            ".....~###~......",
            "...+.~###~.+....",
            "......~~~.......",
            ".......#........",
            "....########....",
            "..##........##..",
            ".#..#......#..#.",
            ".#.#.#....#.#.#.",
            ".#............#.",
            ".#...#....#...#.",
            ".#....####....#.",
            "..##........##..",
            "....########....",
            ".....++++++.....",
        ),
    )

    private val SEARCH_FRAMES = listOf(
        listOf(
            "................",
            "..#####.........",
            ".#*****#........",
            ".#*#***#..####..",
            ".#*****#........",
            "..#####...###...",
            "......##........",
            ".......##.####..",
            "........##......",
            ".........##.##..",
            "..####..........",
            "..######..###...",
            "................",
            "..****..........",
            "................",
            "................",
        ),
        listOf(
            "................",
            ".....#####......",
            "....#*****#.....",
            "..#.#*#***#.##..",
            "....#*****#.....",
            "..#..#####..##..",
            ".........##.....",
            "..###.....##....",
            "...........##...",
            "..##........##..",
            "..######........",
            "..####....####..",
            "................",
            "......****......",
            "................",
            "................",
        ),
        listOf(
            "................",
            "........#####...",
            ".......#*****#..",
            "..####.#*#***#..",
            ".......#*****#..",
            "..###...#####...",
            ".............##.",
            "..####.......##.",
            "..............#.",
            "..##...####.....",
            "..####....###...",
            "..######........",
            "................",
            "..........****..",
            "................",
            "................",
        ),
    )

    private val ROOT_HACKER_FRAMES = listOf(
        listOf(
            ".+....+....+....",
            "....########....",
            "..##........##..",
            ".#............#.",
            ".#.##########.#.",
            ".#.!!########.#.",
            ".#.##########.#.",
            ".#............#.",
            ".#....++++....#.",
            "..##........##..",
            "....########....",
            ".+....+....+....",
            "...+....+....+..",
            ".+..++++++++..+.",
            "................",
            "................",
        ),
        listOf(
            "...+....+....+..",
            "....########....",
            "..##........##..",
            ".#............#.",
            ".#.##########.#.",
            ".#.####!!####.#.",
            ".#.##########.#.",
            ".#............#.",
            ".#....++++....#.",
            "..##........##..",
            "....########....",
            "...+....+....+..",
            ".+....+....+....",
            "...++++++++++...",
            "................",
            "................",
        ),
        listOf(
            "....+....+....+.",
            "....########....",
            "..##........##..",
            ".#............#.",
            ".#.##########.#.",
            ".#.########!!.#.",
            ".#.##########.#.",
            ".#............#.",
            ".#....++++....#.",
            "..##........##..",
            "....########....",
            "....+....+....+.",
            "..+....+....+...",
            ".+..++++++++..+.",
            "................",
            "................",
        ),
    )

    private val PANIC_FRAMES = listOf(
        listOf(
            ".!............!.",
            ".!!..######..!!.",
            "....#......#....",
            "..*#..#..#..#*..",
            "..*#.#....#.#*..",
            "...#........#...",
            "...#..!!!!..#...",
            "...#.#....#.#...",
            "..#..#....#..#..",
            ".#....####....#.",
            "#..............#",
            "................",
            "..!..!....!..!..",
            "....!......!....",
            "................",
            "................",
        ),
        listOf(
            "..!..........!..",
            "..!..######..!..",
            "....#......#....",
            "...#..#..#..#...",
            "..*#.#....#.#*..",
            "..*#........#*..",
            "...#..####..#...",
            "...#..!!!!..#...",
            "....#......#....",
            ".#...######...#.",
            "..#..........#..",
            "...#........#...",
            ".!....!..!....!.",
            "................",
            "................",
            "................",
        ),
    )

    private val BONGO_CAT_FRAMES = listOf(
        listOf(
            "................",
            "...#........#...",
            "...##......##...",
            "...##########...",
            "..#..........#..",
            "..#..#....#..#..",
            "..#....##....#..",
            "..#.........###.",
            "..#..........##.",
            ".!#.............",
            "###!############",
            "###.####..####..",
            "################",
            "................",
            "..++++..........",
            "................",
        ),
        listOf(
            "................",
            "...#........#...",
            "...##......##...",
            "...##########...",
            "..#..........#..",
            "..#..#....#..#..",
            "..#....##....#..",
            ".###.........#..",
            ".##..........#..",
            ".............#!.",
            "############!###",
            "..####..####.###",
            "################",
            "................",
            "..........++++..",
            "................",
        ),
        listOf(
            "................",
            "...#........#...",
            "...##......##...",
            "...##########...",
            "..#..........#..",
            "..#..#....#..#..",
            "..#....##....#..",
            "..#..........#..",
            ".~............~.",
            ".!#..........#!.",
            "###!########!###",
            "###.####..####.#",
            "################",
            "................",
            "..++++++++++++..",
            "................",
        ),
    )

    private val DEAL_WITH_IT_FRAMES = listOf(
        listOf(
            ".##############.",
            ".#####....#####.",
            "....########....",
            "..##........##..",
            ".#............#.",
            ".#..##....##..#.",
            ".#............#.",
            ".#............#.",
            ".#...#....#...#.",
            ".#....####....#.",
            "..##........##..",
            "....########....",
            "................",
            "................",
            "................",
            "................",
        ),
        listOf(
            "................",
            "....########....",
            "..##........##..",
            ".##############.",
            ".#####....#####.",
            ".#..##....##..#.",
            ".#............#.",
            ".#............#.",
            ".#...#....#...#.",
            ".#....####....#.",
            "..##........##..",
            "....########....",
            "................",
            "................",
            "................",
            "................",
        ),
        listOf(
            "..............+.",
            "....########.+++",
            "..##........##+.",
            ".#............#.",
            ".#.##########.#.",
            ".#.####..####.#.",
            ".#.###!..####.#.",
            ".#............#.",
            ".#...#....#...#.",
            ".#....####....#.",
            "..##........##..",
            "....########....",
            "................",
            "..+..........+..",
            "................",
            "................",
        ),
    )

    private val DEAD_ERROR_FRAMES = listOf(
        listOf(
            ".!............!.",
            "....########....",
            "..##........##..",
            ".#............#.",
            ".#.!.!....!.!.#.",
            ".#..!......!..#.",
            ".#.!.!....!.!.#.",
            ".#............#.",
            ".#............#.",
            ".#....####....#.",
            ".#...#....#...#.",
            ".#.......!!...#.",
            "..##.....!!.##..",
            "....########....",
            "................",
            ".!..!.!..!..!.!.",
        ),
        listOf(
            "..!..........!..",
            "....########....",
            "..##........##..",
            ".#............#.",
            ".#.!.!....!.!.#.",
            ".#..!......!..#.",
            ".#.!.!....!.!.#.",
            ".#............#.",
            ".#............#.",
            ".#...######...#.",
            ".#..#......#..#.",
            ".#......!!....#.",
            "..##....!!..##..",
            "....########....",
            "................",
            "!..!..!.!..!..!.",
        ),
    )

    private val SLEEP_ZZZ_FRAMES = listOf(
        listOf(
            "...........***..",
            ".............*..",
            "............*...",
            "...........***..",
            "....######......",
            "..##......##....",
            ".#..........#...",
            ".#.##....##.#...",
            ".#..........#...",
            ".#....##....#...",
            ".#....##....#...",
            "..##......##....",
            "....######......",
            "................",
            "................",
            "................",
        ),
        listOf(
            ".............**.",
            "..............*.",
            ".............**.",
            ".........**.....",
            "....######*.....",
            "..##......##....",
            ".#..........#...",
            ".#.##....##.#...",
            ".#..........#...",
            ".#.....#....#...",
            ".#..........#...",
            "..##......##....",
            "....######......",
            "................",
            "................",
            "................",
        ),
        listOf(
            "........***.....",
            "..........*.....",
            ".........*......",
            "........***.....",
            "....######......",
            "..##......##....",
            ".#..........#...",
            ".#.##....##.#...",
            ".#..........#...",
            ".#....##....#...",
            ".#....##....#...",
            "..##......##....",
            "....######......",
            "................",
            "................",
            "................",
        ),
    )
}
