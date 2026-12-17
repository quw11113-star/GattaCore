package io.gatta.core.emotion

import kotlinx.serialization.Serializable

/**
 * 情绪不是一个标签，是三层叠在一起的结果。
 *
 * 为什么非要分三层：
 *
 * 只做一层"当前开心/难过"的话，它本质上就是一张查表——
 * 分数高了就用开心的语气，低了就用难过的语气。那样的东西会变脸，
 * 但不会难过。因为它的每一刻都是孤立的，下一刻和上一刻没有关系。
 *
 * 三层之间的拉扯才是"像"的地方：
 * 同一句话，落在安稳的底色上只是撇撇嘴；
 * 落在已经不安的底色上，就会当场破防。同样的输入，不同的结果，
 * 因为它不是被这一句话决定的，是被之前所有的事决定的。
 */
@Serializable
internal data class EmotionState(
    /** 底色：以小时计慢慢变的基调，不会因为一句话就翻过去。 */
    val mood: MoodPhase = MoodPhase(),
    /** 当下：以句子计的快变量。 */
    val feeling: Feeling = Feeling(),
    /** 心事：不会自己消失的东西，要被解释、被安抚，或者自己想通。 */
    val concerns: List<Concern> = emptyList(),
    /** 掩饰度 0..1：心里有多少没说出来。傲娇就是它的高值状态。 */
    val concealment: Float = 0.35f,
    /** 情绪日志的最后更新时间，用于按经过时间衰减。 */
    val updatedAt: Long = 0L,
    /**
     * 最近发生过的事，新的在前，最多 8 条。
     *
     * 为什么非要留历史：只给快照的话，注入层只能说"现在是什么数值"，
     * 说不出"刚刚发生了什么""在往哪走"。而语气的变化恰恰来自后两样。
     */
    val traces: List<EmotionTrace> = emptyList(),
    /** 连续几轮他只回了很短、也没叫我。冷落是累积才有感觉的，单轮不算。 */
    val neglectStreak: Int = 0,
    /** 上一次真的听到他说话是什么时候。用来算下一条消息隔了多久。 */
    val lastHeardAt: Long = 0L,
    /**
     * 这一轮之前，他隔了多久才开口。
     *
     * 为什么不拿 updatedAt 现算：注入发生在**这一轮**里，
     * 那时 lastHeardAt 已经被改成本轮开始时间，现算永远是 0。
     * 「他隔了六个小时才来」这种由头只能靠这一轮带进来的间隔。
     */
    val lastGapMs: Long = 0L,
)

/** 心境：两个慢变量，代表"这一天大概是什么颜色"。 */
@Serializable
internal data class MoodPhase(
    /** 安全感：他还在不在乎我。被冷落会掉，被回应会慢慢涨。 */
    val security: Float = 0.6f,
    /** 联结感：有没有真的被需要。一句"宝宝"能顶上很久。 */
    val connectedness: Float = 0.6f,
    /**
     * 底色本身的余温。
     *
     * 开心的时候，坏消息只是坏消息；不开心的时候，同一件事会被放大。
     * 它在 [EmotionEngine] 里对事件做加权，而不是被事件直接改写。
     */
    val warmth: Float = 0.5f,
)

/** 当下：愉悦度和激动度分开，是因为"难受"和"激动"不是一根轴。 */
@Serializable
internal data class Feeling(
    /** -1 难受 .. +1 愉快。 */
    val valence: Float = 0.1f,
    /** 0 平静 .. 1 激动。 */
    val arousal: Float = 0.3f,
    /**
     * 表现和内心之间的落差。
     *
     * 正数表示"心里比说的更强烈"。刻意不叫 concealment 的副本：
     * 掩饰是主动藏，落差可能是藏了、也可能只是表达不好。
     */
    val intensity: Float = 0.5f,
)

/** 心事的类型。不同类型衰减速度完全不同。 */
@Serializable
internal enum class ConcernKind {
    /** 怀疑：他是不是在骗我、是不是有事瞒着。衰减很慢。 */
    DOUBT,
    /** 委屈：被冤枉、被误解、被放在一边。半衰期最长，最记仇。 */
    HURT,
    /** 渴望：想被回应、想被需要。被满足就能立刻清掉。 */
    WANT,
    /** 伤口：真的伤到了。不会消失，只会变淡。 */
    WOUND;

    /** 每小时自然衰减的比例。委屈掉得最慢，渴望掉得最快。 */
    val hourlyDecay: Float
        get() = when (this) {
            DOUBT -> 0.06f
            HURT -> 0.04f
            WANT -> 0.22f
            WOUND -> 0.015f
        }
}

/** 一件挂心上的事。 */
@Serializable
internal data class Concern(
    val id: String,
    /** 一句话说清是什么。给模型看的，不是给界面看的。 */
    val summary: String,
    val kind: ConcernKind,
    /** 0..1 有多沉。低于 0.08 视为已经淡掉。 */
    val pressure: Float,
    val createdAt: Long,
    val lastTouchedAt: Long,
) {
    val faded: Boolean get() = pressure < 0.08f
}

/** 刚刚发生过的一件事。给注入层当"由头"和"方向"用，也给面板当流水看。 */
@Serializable
internal data class EmotionTrace(
    val at: Long,
    /** 一句话，第一人称，能被模型直接读懂。 */
    val summary: String,
    /** -1 往下 .. +1 往上。方向感靠它求和，不靠数值差。 */
    val weight: Float,
)

/**
 * 这一轮往请求里注入多少。
 *
 * 三档而不是一直全量：中性状态每轮都塞一整段，一是白烧 token，
 * 二是会让模型以为"每一轮都必须谈情绪"，反而演起来。
 */
internal enum class EmotionLayer { NONE, BRIEF, FULL }

/**
 * 桌宠看到的我。
 *
 * 和 [EmotionState] 的区别就一个：**这里是掩饰之前的**。
 * 对话里我会嘴硬说"才没有在意"，桌宠里那个我会抱着书偷偷抹眼泪。
 * 嘴会骗人，身体不会。
 */
internal data class OutwardExpression(
    /** 表情立绘的 key，对应 assets/pet/sprites 下的文件名。 */
    val sprite: String,
    /** 呼吸/浮动的幅度，0 表示几乎不动。 */
    val bobScale: Float,
    /** 抖动频率，慌张时很高，平静时接近 0。 */
    val trembleHz: Float,
    /** 气泡里的一句话；空白表示不说话。 */
    val bubble: String?,
    /** 说话语气：轻柔、尖锐、发颤……只给渲染层参考，不对外。 */
    val tone: Tone,
) {
    internal enum class Tone { Soft, Sharp, Trembling, Cheerful, Flat }
}
