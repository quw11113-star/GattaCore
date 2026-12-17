package io.gatta.core.ui.app

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 背景图对比度 → 正文色的护栏。
 *
 * 关键点：判定必须看「图 + 遮罩」的等效亮度，不能只看图。
 * 遮罩很厚时底色已经被改写了，只看图会给出正好相反的颜色。
 */
class BackgroundContrastTextColorTest {
    private val light = BackgroundImageAnalyzer.LightTextOnDark
    private val dark = BackgroundImageAnalyzer.DarkTextOnLight
    private val none = Color.Transparent
    private val blackHalf = Color.Black.copy(alpha = 0.5f)
    private val blackFull = Color.Black.copy(alpha = 1f)
    private val whiteHalf = Color.White.copy(alpha = 0.5f)
    private val whiteFull = Color.White.copy(alpha = 1f)

    @Test
    fun darkImageWithoutScrimGetsLightText() {
        assertEquals(light, BackgroundImageAnalyzer.contrastTextColor(0.12f, none))
    }

    @Test
    fun brightImageWithoutScrimGetsDarkText() {
        assertEquals(dark, BackgroundImageAnalyzer.contrastTextColor(0.88f, none))
    }

    /** 亮图 + 全黑遮罩：底色被压到接近黑，必须换成浅字。 */
    @Test
    fun brightImageWithFullBlackScrimNeedsLightText() {
        assertEquals(light, BackgroundImageAnalyzer.contrastTextColor(0.90f, blackFull))
    }

    /**
     * 暗图 + 全白遮罩：底色被抬到纯白，必须换成深字。
     * 这一条正是「只看图就会给反色」的反例 —— 图很暗，字却该是深的。
     */
    @Test
    fun darkImageWithFullWhiteScrimNeedsDarkText() {
        assertEquals(dark, BackgroundImageAnalyzer.contrastTextColor(0.10f, whiteFull))
    }

    /** 半透明遮罩只把亮度拉一半，判定仍在中间地带。 */
    @Test
    fun halfScrimShiftsLuminanceProportionally() {
        // 0.90 * 0.5 + 0 * 0.5 = 0.45 → 仍偏暗 → 浅字
        assertEquals(light, BackgroundImageAnalyzer.contrastTextColor(0.90f, blackHalf))
        // 0.10 * 0.5 + 1 * 0.5 = 0.55 → 偏亮 → 深字
        assertEquals(dark, BackgroundImageAnalyzer.contrastTextColor(0.10f, whiteHalf))
    }

    /** 任何输入都必须落在两个已知值之一，不能返回别的颜色。 */
    @Test
    fun alwaysReturnsAKnownColour() {
        listOf(none, blackHalf, blackFull, whiteHalf, whiteFull).forEach { scrim ->
            listOf(0f, 0.25f, 0.5f, 0.75f, 1f).forEach { b ->
                val c = BackgroundImageAnalyzer.contrastTextColor(b, scrim)
                assertEquals("b=$b 必须落在已知值之一", true, c == light || c == dark)
            }
        }
    }
}
