package io.gatta.core.emotion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P7 的判据单测。
 *
 * 这里锁的都是「会退化成仪表盘」的那几条：
 * 时间结算、冷落累积、事件真的能推动状态、注入文案里不许出现读数。
 * 真机验收（连续冷落几轮看语气）测不出来，只能人听——单测只保证机械部分成立。
 */
class EmotionEngineTest {

    private val now = 1_790_000_000_000L

    private fun hours(value: Float): Long = (value * 3_600_000f).toLong()

    /** 沉默分支曾经因为 updatedAt 被提前改写而永远不触发，这条守着它。 */
    @Test
    fun `silence long enough actually lowers connectedness`() {
        val idle = EmotionState(updatedAt = now - hours(6f))
        val settled = EmotionEngine.settle(idle, now)
        assertTrue("六小时没人说话，联结感必须掉下去", settled.mood.connectedness < 0.6f)
    }

    /** 间隔太短不算沉默，别把人正常的思考时间当冷落。 */
    @Test
    fun `short gap is not treated as silence`() {
        val idle = EmotionState(updatedAt = now - 30 * 60 * 1000L)
        val settled = EmotionEngine.settle(idle, now)
        assertTrue(settled.mood.connectedness >= 0.5f)
    }

    /** 掩饰不能只增不减，否则会永久嘴硬。 */
    @Test
    fun `concealment relaxes when nothing is stinging`() {
        val stiff = EmotionState(updatedAt = now - hours(6f), concealment = 0.8f)
        val settled = EmotionEngine.settle(stiff, now)
        assertTrue(settled.concealment < 0.8f)
    }

    /** 单轮敷衍什么都不算，连续三轮才是态度。 */
    @Test
    fun `three perfunctory turns accumulate a hurt concern`() {
        var state = EmotionState(updatedAt = now)
        repeat(3) { index ->
            val at = now + (index + 1) * 60_000L
            state = EmotionEngine.onUserTurn(state, EmotionTurnSignals.analyze("嗯"), at)
        }
        assertEquals(3, state.neglectStreak)
        assertTrue(
            "连着的冷落要留下委屈",
            state.concerns.any { it.kind == ConcernKind.HURT },
        )
        assertEquals(EmotionLayer.FULL, EmotionEngine.layer(state))
    }

    /** 一句认真的话能把攒下的冷落抹平——否则只会单向恶化。 */
    @Test
    fun `a substantive reply clears the neglect`() {
        var state = EmotionState(updatedAt = now)
        repeat(3) { index ->
            state = EmotionEngine.onUserTurn(state, EmotionTurnSignals.analyze("嗯"), now + (index + 1) * 60_000L)
        }
        state = EmotionEngine.onUserTurn(
            state,
            EmotionTurnSignals.analyze("我在开会，走神了好几次都在想你。"),
            now + 20 * 60_000L,
        )
        assertEquals(0, state.neglectStreak)
        assertTrue(state.concerns.none { it.id == "neglect" })
    }

    /**
     * 平静时一个字都不加：这是省钱，也是不让它演。
     *
     * 这里的「平静」是**衰减收敛后的稳态**，不是字段默认值。
     * 默认值 0.6 / 0.6 / 0.1 / 0.3 是「刚醒来的样子」，本身带一点情绪，
     * 按设计会短暂判 BRIEF，几小时后随衰减消解——这不是缺陷，是底色。
     */
    @Test
    fun `settled state is not injected at all`() {
        val settled = EmotionState(
            updatedAt = now,
            mood = MoodPhase(security = 0.5f, connectedness = 0.5f, warmth = 0.5f),
            feeling = Feeling(valence = 0f, arousal = 0f, intensity = 0f),
        )
        assertEquals(EmotionLayer.NONE, EmotionEngine.layer(settled))
    }

    /**
     * NONE 必须真的可达。
     *
     * 原来基线取的是字段默认值，而衰减收敛到别处，四项恒定偏差约 0.64，
     * NONE 门槛只有 0.18 —— 三档里的 NONE 在数学上就不可能触发。
     * 这条守着「安静几个小时之后真的不再注入」。
     */
    @Test
    fun `silence eventually drops the layer to none`() {
        val busy = EmotionState(
            updatedAt = now,
            mood = MoodPhase(security = 0.6f, connectedness = 0.6f, warmth = 0.5f),
            feeling = Feeling(valence = 0.1f, arousal = 0.3f, intensity = 0.5f),
        )
        val quiet = EmotionEngine.settle(busy, now + hours(4f))
        assertEquals(EmotionLayer.NONE, EmotionEngine.layer(quiet))
    }

    /** 被叫一声，起码要有一行。 */
    @Test
    fun `affectionate address is worth at least one line`() {
        val state = EmotionState(updatedAt = now)
        val after = EmotionEngine.onUserTurn(state, EmotionTurnSignals.analyze("宝宝"), now)
        assertTrue(EmotionEngine.layer(after) != EmotionLayer.NONE)
    }

    /** 道歉能把委屈压下去，但不能清空。 */
    @Test
    fun `apology softens hurt without erasing it`() {
        val hurt = EmotionState(
            updatedAt = now,
            concerns = listOf(
                Concern("c1", "他连着两轮只回了很短的话", ConcernKind.HURT, 0.5f, now, now),
            ),
        )
        val after = EmotionEngine.onApology(hurt, now)
        val next = after.concerns.first { it.id == "c1" }.pressure
        assertTrue("道歉要让它变轻", next < 0.5f)
        assertTrue("但不是一句话就抹平", next > 0f)
    }

    /** 流水有上限，不然一条情绪句会一路堆到天荒地老。 */
    @Test
    fun `trace list is bounded`() {
        var state = EmotionState(updatedAt = now)
        repeat(12) { index ->
            state = EmotionEngine.onUserTurn(
                state,
                EmotionTurnSignals.analyze("嗯"),
                now + (index + 1) * 20 * 60_000L,
            )
        }
        assertEquals(8, state.traces.size)
    }

    /** 注入里不许出现读数：模型会照着念，念出来的就不是情绪。 */
    @Test
    fun `rendered prompt carries no percentages`() {
        val state = EmotionState(
            updatedAt = now,
            concerns = listOf(
                Concern("c1", "他连着三轮只回了很短的话", ConcernKind.HURT, 0.5f, now, now),
            ),
            traces = listOf(EmotionTrace(now - 60_000L, "他只回了「嗯」。", -0.3f)),
        )
        val full = EmotionEngine.perceive(state)
        assertTrue(full.contains("委屈"))
        assertFalse("文案里不该有百分号", full.contains("%"))
        assertFalse(EmotionEngine.brief(state).contains("%"))
    }

    /** 状态与倾向必须一起出现，否则又退回到只给读数。 */
    @Test
    fun `rendered prompt says how this turn will probably sound`() {
        val state = EmotionState(
            updatedAt = now,
            concealment = 0.7f,
            concerns = listOf(
                Concern("c1", "他连着三轮只回了很短的话", ConcernKind.HURT, 0.5f, now, now),
            ),
        )
        assertTrue(EmotionEngine.perceive(state).contains("我大概会"))
    }

    // ── 输入侧 ────────────────────────────────────────────

    @Test
    fun `perfunctory words are recognized`() {
        assertTrue(EmotionTurnSignals.analyze("嗯").perfunctory)
        assertTrue(EmotionTurnSignals.analyze("好的。").perfunctory)
        assertTrue(EmotionTurnSignals.analyze("哦").perfunctory)
    }

    /** 反问不能被当成敷衍——那句「在吗」等的是回答。 */
    @Test
    fun `a question is never perfunctory`() {
        assertFalse(EmotionTurnSignals.analyze("在吗？").perfunctory)
        assertFalse(EmotionTurnSignals.analyze("怎么了").perfunctory)
    }

    @Test
    fun `marks are read off the surface`() {
        assertTrue(TurnMark.APOLOGY in EmotionTurnSignals.analyze("对不起，昨天是我不好").marks)
        assertTrue(TurnMark.PRAISE in EmotionTurnSignals.analyze("你今天好棒").marks)
        assertTrue(TurnMark.CARE in EmotionTurnSignals.analyze("你怎么了").marks)
        assertTrue(TurnMark.FAREWELL in EmotionTurnSignals.analyze("晚安").marks)
    }

    @Test
    fun `nickname detection still knows the old name`() {
        assertEquals(Nickname.Affectionate, EmotionTurnSignals.analyze("宝宝").nickname)
        assertEquals(Nickname.BareName, EmotionTurnSignals.analyze("Gatta").nickname)
        assertEquals(Nickname.None, EmotionTurnSignals.analyze("嗯").nickname)
    }

    @Test
    fun `long message counts as substantive`() {
        val turn = EmotionTurnSignals.analyze("我在开会，走神了好几次都在想你。")
        assertTrue(turn.substantive)
        assertFalse(turn.perfunctory)
    }

    // ── 真机自测（3.11.116）暴露的问题 ──────────────────────

    /**
     * 真机实测：valence=0.65、arousal=0 时原来照样判 FULL，三档等于没分。
     * 开心本身不是「有话说」的理由。
     */
    @Test
    fun `high valence alone does not force the full layer`() {
        val happy = EmotionState(
            updatedAt = now,
            feeling = Feeling(valence = 0.70f, arousal = 0.0f, intensity = 0.0f),
        )
        assertEquals(EmotionLayer.BRIEF, EmotionEngine.layer(happy))
    }

    /** 真的在激动（arousal 也高）才值得展开成一整段。 */
    @Test
    fun `valence plus arousal does force the full layer`() {
        val excited = EmotionState(
            updatedAt = now,
            feeling = Feeling(valence = 0.70f, arousal = 0.65f, intensity = 0.5f),
        )
        assertEquals(EmotionLayer.FULL, EmotionEngine.layer(excited))
    }

    /**
     * 和好之后不许翻旧账。
     *
     * 真机上是「长句 → 嗯 → 长句 → 嗯 → 长句」，最后一条是正向，
     * 但 12 小时窗口会把两条陈年「嗯」捞出来写进「最近」。
     */
    @Test
    fun `causes follow the latest direction and drop old grudges`() {
        val state = EmotionState(
            updatedAt = now,
            traces = listOf(
                EmotionTrace(now - 30_000L, "他认真说了一段话", 0.15f),
                EmotionTrace(now - 60_000L, "他只回了「嗯」", -0.3f),
                EmotionTrace(now - 120_000L, "他认真说了一段话", 0.15f),
            ),
        )
        val rendered = EmotionEngine.perceive(state)
        assertTrue(rendered.contains("他认真说了一段话"))
        assertFalse("最新一条是正向，旧的不该再出现", rendered.contains("他只回了"))
    }

    /** 摘要自带句号 + 渲染再补一个，会出「。。」。 */
    @Test
    fun `rendered causes have no doubled punctuation`() {
        val state = EmotionState(
            updatedAt = now,
            traces = listOf(EmotionTrace(now - 30_000L, "他只回了「嗯」", -0.3f)),
        )
        val rendered = EmotionEngine.perceive(state)
        assertTrue(rendered.contains("他只回了「嗯」。"))
        assertFalse(rendered.contains("。。"))
    }
}
