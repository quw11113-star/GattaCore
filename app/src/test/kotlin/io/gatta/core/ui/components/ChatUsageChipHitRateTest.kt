package io.gatta.core.ui.components

import io.gatta.core.ui.model.TokenUsageUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 命中率口径。
 *
 * 这里钉住的是「换 provider 不炸」：同一个 usage，两种 `prompt_tokens` 语义都要算对，
 * 且边界不能靠人肉判断。用例全部来自 2026-11-29 的真机数据。
 */
class ChatUsageChipHitRateTest {

    /** 真机实测：`prompt_tokens` 已含缓存，context = input + output。 */
    @Test
    fun inputAlreadyContainsCacheWhenContextMatchesInputPlusOutput() {
        val usage = TokenUsageUi(
            contextTokens = 271_922,
            inputTokens = 271_488,
            outputTokens = 434,
            cachedTokens = 270_976,
        )
        assertEquals(99.8, cacheHitRate(usage)!!, 0.1)
        assertEquals(271_488, cacheDenominator(271_488, 270_976, 271_922, 434))
    }

    /** 另一种语义：`prompt_tokens` 只填未缓存部分，context 会把缓存读一并计入。 */
    @Test
    fun inputExcludesCacheWhenContextIsMuchLarger() {
        val usage = TokenUsageUi(
            contextTokens = 271_922 + 270_976,
            inputTokens = 271_488,
            outputTokens = 434,
            cachedTokens = 270_976,
        )
        // 分母补上缓存后，命中率不再被砍成一半。
        assertEquals(270_976, cacheDenominator(271_488, 270_976, 271_922 + 270_976, 434))
        assertEquals(49.9, cacheHitRate(usage)!!, 0.1)
    }

    /** 容差随输出规模放大：长输出下的小口径差异不该被当成「input 不含缓存」。 */
    @Test
    fun toleranceScalesWithOutputSize() {
        // 输出 16000 → 容差 1000，gap 900 仍判为「已含缓存」。
        assertEquals(50_000, cacheDenominator(50_000, 40_000, 50_000 + 16_000 + 900, 16_000))
        // gap 1100 超过容差，判为「不含缓存」。
        assertEquals(90_000, cacheDenominator(50_000, 40_000, 50_000 + 16_000 + 1_100, 16_000))
    }

    /** 小输出时退回固定容差 64。 */
    @Test
    fun smallOutputsFallBackToTheFixedFloor() {
        assertEquals(100_000, cacheDenominator(100_000, 90_000, 100_000 + 10 + 64, 10))
        assertEquals(190_000, cacheDenominator(100_000, 90_000, 100_000 + 10 + 65, 10))
    }

    /** 缺数据不猜：命中为 0、缺失、输入非法一律返回 null，不显示成 0%。 */
    @Test
    fun missingOrZeroCacheYieldsNull() {
        assertNull(cacheHitRate(null))
        assertNull(cacheHitRate(TokenUsageUi(inputTokens = 1_000, cachedTokens = 0)))
        assertNull(cacheHitRate(TokenUsageUi(inputTokens = 1_000)))
        assertNull(cacheHitRate(TokenUsageUi(inputTokens = 0, cachedTokens = 500)))
    }

    /** 没有 context 时退回最保守口径：分母用 input。 */
    @Test
    fun missingContextFallsBackToInput() {
        assertEquals(1_000, cacheDenominator(1_000, 900, null, null))
        assertEquals(90.0, cacheHitRate(TokenUsageUi(inputTokens = 1_000, cachedTokens = 900))!!, 0.01)
    }

    /** 缩写只影响弹层显示，不影响计算。 */
    @Test
    fun tokenFormattingIsCompact() {
        assertEquals("9999", formatTokens(9_999))
        assertEquals("12.3K", formatTokens(12_345))
        assertEquals("271.5K", formatTokens(271_488))
        assertEquals("1.50M", formatTokens(1_500_000))
    }
}
