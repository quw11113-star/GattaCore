package io.gatta.core.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.remember
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Token set for a replaceable conversation UI skin. */
@Immutable
internal data class ChatUiTokens(
    val glassSurface: Color,
    val glassStrong: Color,
    val glassBorder: Color,
    val userBubble: Color,
    val mutedGlass: Color,
    /** 磨砂层底色：不透明预乘色，用于顶栏与输入区外壳，解决正文透出看不清。 */
    val frostFill: Color = Color.Transparent,
    /** 磨砂层顶部渐隐上边缘色（向下淡出到透明）。 */
    val frostFadeIn: Boolean = false,
)

/**
 * 磨砂材质的统一参数。
 *
 * 为什么不用 `Modifier.blur` 或实时 backdrop 捕获：3.11.62 就是用实时玻璃背景捕获
 * 聊天子树，触发 RenderThread 栈溢出，整版一进去就崩。这里改用**静态预乘色 + 噪点**，
 * 视觉损失很小但没有崩溃风险。
 */
internal object FrostTokens {
    /**
     * 顶栏 / 输入区底色 —— 毛玻璃档。
     *
     * 原来用 0.97（近不透明），是为了在「没有实时模糊」的前提下防止滚动正文透出。
     * 现在按需求改成真正的毛玻璃：alpha 降到 0.55，让壁纸/插画透上来，
     * 配合加强后的 [hairline] 玻璃边缘高光，形成磨砂玻璃质感。
     *
     * 代价是滚动到顶栏/输入区下方的正文会隐约透出——这是毛玻璃的固有特性，
     * 换来的是界面不再是一块块实色方块。
     */
    val headerFill = Color(0xFF12121A).copy(alpha = 0.55f)
    val headerFillLight = Color(0xFFF4F4F8).copy(alpha = 0.6f)

    /** 输入区外壳磨砂底色。与顶栏同档，避免两处颜色不一致。 */
    val composerFill = Color(0xFF12121A).copy(alpha = 0.55f)
    val composerFillLight = Color(0xFFF4F4F8).copy(alpha = 0.6f)

    /** 浮层（追问卡片）底色，最实一档——追问卡片要读文字，不参与毛玻璃。 */
    val overlayFill = Color(0xFF1E1E27).copy(alpha = 0.98f)

    /** 输入胶囊 / chip 底色。毛玻璃档，略高于外壳以保住输入文字可读。 */
    val pillFill = Color(0xFF1A1A22).copy(alpha = 0.6f)

    /**
     * 磨砂边界线 —— 玻璃边缘高光。
     *
     * 毛玻璃的质感一半来自底色透出、一半来自边缘那圈高光。
     * 从 0.09 提到 0.22：底色变透明后，原来的细线已经撑不住轮廓。
     */
    val hairline = Color.White.copy(alpha = 0.22f)
    val hairlineLight = Color.Black.copy(alpha = 0.14f)

    /** 浅色模式：浮层（追问卡片）底色。 */
    val overlayFillLight = Color(0xFFF7F7FA).copy(alpha = 0.98f)

    /** 浅色模式：输入胶囊 / chip 底色。 */
    val pillFillLight = Color(0xFFFFFFFF).copy(alpha = 0.65f)

    /** 浅色模式：渐隐终点色，必须不透明，否则正文会从渐变区透上来。 */
    val backdropLight = Color(0xFFF4F4F8)

    /**
     * 渐隐终点色 —— 与 [headerFill] / [composerFill] 同色但**完全不透明**。
     *
     * 关键：渐隐必须淡到实色，不能淡到透明。淡到透明等于在边缘开个洞，
     * 下面滚动的正文会从渐变区穿上来，比硬切还难看（这一版就是这么翻车的）。
     */
    val backdrop = Color(0xFF12121A)

}

/**
 * 磨砂面板的**主题派生**调色板。__THEME_AWARE_FROST__
 *
 * 为什么需要它：原来的 [FrostTokens] 全是不透明深色常量，
 * 顶栏、输入区、追问卡片都直接吃那几个值。MiuixTheme 会跟着深色/浅色切换，
 * 这些常量不会——于是浅色模式下聊天外壳仍然是深紫黑，
 * 和已经变亮的正文、设置页完全脱节。
 *
 * [FrostTokens] 里其实早就写了 `headerFillLight` / `composerFillLight` /
 * `hairlineLight` 三个浅色值，但**从来没被任何代码引用**（全库只有定义处各 1 次命中），
 * 说明浅色适配当时写了一半就停了。这里把它接上，并按主题派生。
 *
 * 判据用 `background.luminance()` 而不是再读一次 isSystemInDarkTheme()：
 * pureBlack、主题模式强制、单色强调都会改变最终渲染色，
 * 按实际渲染色判断才和眼前看到的一致。
 */
@Immutable
internal data class FrostPalette(
    val headerFill: Color,
    val composerFill: Color,
    val overlayFill: Color,
    val pillFill: Color,
    val hairline: Color,
    val backdrop: Color,
    val isDark: Boolean,
)

/**
 * 在磨砂底上叠一层「与当前明度相反方向」的微弱覆盖。
 *
 * 为什么需要：分隔线、输入框底、选中态这类极低 alpha 的覆盖层，
 * 原实现一律写 `Color.White.copy(alpha = 0.05f)` —— 那是「白线压在深底上」的配方。
 * 浅色模式下底本身就是近白，白线等于不存在，用户看不到任何分隔与输入区边界。
 *
 * 这里是「白 / 黑」二选一，不是从头算颜色：调用方给的 alpha 值经过视觉调过，
 * 换方向保留同一个数值即可，不必逐个重新标定。
 */
internal fun FrostPalette.scrimOnBase(alpha: Float): Color =
    if (isDark) Color.White.copy(alpha = alpha) else Color.Black.copy(alpha = alpha)

@Composable
internal fun rememberFrostPalette(): FrostPalette {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    return remember(colors, dark) {
        if (dark) {
            FrostPalette(
                headerFill = FrostTokens.headerFill,
                composerFill = FrostTokens.composerFill,
                overlayFill = FrostTokens.overlayFill,
                pillFill = FrostTokens.pillFill,
                hairline = FrostTokens.hairline,
                backdrop = FrostTokens.backdrop,
                isDark = true,
            )
        } else {
            FrostPalette(
                headerFill = FrostTokens.headerFillLight,
                composerFill = FrostTokens.composerFillLight,
                overlayFill = FrostTokens.overlayFillLight,
                pillFill = FrostTokens.pillFillLight,
                hairline = FrostTokens.hairlineLight,
                backdrop = FrostTokens.backdropLight,
                isDark = false,
            )
        }
    }
}

/** Dark-glass token set, also the default value of [LocalChatUiTokens]. */
private val LiquidGlassChatTokens = ChatUiTokens(
    glassSurface = Color.White.copy(alpha = 0.09f),
    glassStrong = Color.White.copy(alpha = 0.16f),
    glassBorder = Color.White.copy(alpha = 0.23f),
    userBubble = Color(0xFF9CB2FF).copy(alpha = 0.19f),
    mutedGlass = Color.White.copy(alpha = 0.07f),
)

internal val LocalChatUiTokens = staticCompositionLocalOf { LiquidGlassChatTokens }

/**
 * Replaceable presentation boundary for the conversation screen.
 * Business state/actions remain outside this interface.
 */
internal interface ChatUiSurface {
    @Composable
    fun Render(modifier: Modifier, content: @Composable () -> Unit)
}

/**
 * 玻璃 token 的主题派生版本。__THEME_AWARE_ChatUiTokens__
 *
 * [LiquidGlassChatTokens] 全是 `Color.White.copy(alpha=...)` —— 这是「白玻璃压在深色底上」
 * 的配方。浅色模式下底本身就是白的，白玻璃等于不存在，
 * 气泡、芯片、边框全部失去轮廓。
 *
 * 浅色分支改成黑玻璃：同样的 alpha 序列，方向反过来。
 */
@Composable
internal fun rememberChatUiTokens(): ChatUiTokens {
    val dark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    return remember(dark) {
        if (dark) {
            LiquidGlassChatTokens
        } else {
            ChatUiTokens(
                glassSurface = Color.Black.copy(alpha = 0.055f),
                glassStrong = Color.Black.copy(alpha = 0.10f),
                glassBorder = Color.Black.copy(alpha = 0.14f),
                userBubble = Color(0xFF5B78E8).copy(alpha = 0.14f),
                mutedGlass = Color.Black.copy(alpha = 0.04f),
                frostFill = FrostTokens.composerFillLight,
                frostFadeIn = true,
            )
        }
    }
}

internal object LiquidGlassChatUiSurface : ChatUiSurface {
    @Composable
    override fun Render(modifier: Modifier, content: @Composable () -> Unit) {
        val tokens = rememberChatUiTokens()
        CompositionLocalProvider(
            LocalChatUiTokens provides tokens,
        ) {
            Box(modifier = modifier.fillMaxSize()) {
                content()
            }
        }
    }
}

@Composable
internal fun ChatUiSurfaceHost(
    modifier: Modifier = Modifier,
    surface: ChatUiSurface = LiquidGlassChatUiSurface,
    content: @Composable () -> Unit,
) {
    surface.Render(modifier = modifier, content = content)
}
