package io.gatta.core.ui.navigation

import androidx.compose.animation.core.FastOutSlowInEasing
import top.yukonga.miuix.kmp.nav.transition.NavMotion
import top.yukonga.miuix.kmp.nav.transition.NavSettleSpec
import top.yukonga.miuix.kmp.nav.transition.navGraphicsTransition

/**
 * 页面转场。
 *
 * 原来一行都没配，所以走的是 Miuix 默认：全宽滑动 + 四分之一视差 + 500ms 匀速。
 * 读者感觉「生硬」，主要是那个时长——在聊天应用里，进一次设置要等半秒，
 * 人就會以为卡了。
 *
 * 这里只做两件事，都很克制：
 *
 * 1. **缩短**：程序化出入栈 260ms，比默认的 500ms 快小一半。
 * 2. **推入语义**：子页面从右侧推入，被覆盖层轻微退后，让「我在往下走」这件事可感。
 *
 * 刻意没做的：不加弹跳、不加旋转、不做全屏缩放。聊天应用里动效是干扰，
 * 每多一个效果，读文字的人就多分一次心。
 */
internal val GattaPageTransition = navGraphicsTransition(
    motion = NavMotion(
        programmatic = NavSettleSpec.Tween(
            durationMillis = PROGRAMMATIC_DURATION_MS,
            easing = FastOutSlowInEasing,
        ),
    ),
) { scope ->
    // relativeDepth：0 = 完全在前，1 = 完全退到下一层。
    // 读它不会触发重组——这里就在 graphicsLayer 的延迟读取区里。
    val depth = scope.relativeDepth
    val clamped = depth.coerceIn(0f, 1f)
    translationX = -clamped * scope.layoutSize.width.toFloat()
    // 退后层轻微缩放，制造前后关系；幅度压到 4%，再大就像在被拍照。
    val recede = 1f - RECEDE_SCALE * clamped
    scaleX = recede
    scaleY = recede
    // 淡入只作用在自己身上，不压暗下层：压暗会让背景图看起来在闪。
    alpha = if (depth > 0f) 1f - clamped * ENTER_ALPHA_FADE else 1f
}

/** 程序化出入栈的时长。返回与进入用同一曲线，方向由 depth 的正负决定。 */
private const val PROGRAMMATIC_DURATION_MS = 260

/** 下层退后的最大比例。 */
private const val RECEDE_SCALE = 0.04f

/** 进场淡入的最大幅度。 */
private const val ENTER_ALPHA_FADE = 0.15f
