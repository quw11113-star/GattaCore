package io.gatta.core.emotion

/**
 * 从一句话里**能直接看见**的东西。
 *
 * 这一层存在的唯一理由：情绪原来只有「叫没叫我」一个输入源。
 * 「嗯」「哦」「好」这类回应在状态上不留任何痕迹，于是连着几轮敷衍，
 * 底色一点都没动——状态不动，语气当然不会变。P7 的验收项
 * （连续冷落几轮后语气可感知）从机械上就不可能通过。
 *
 * 但也不能靠猜。这里只收**高精度、可复核**的信号：
 *
 * - 叫法（[Nickname]）：确定的事实。
 * - 词表（[TurnMark]）：只收单看就是那个意思的词，宁缺勿滥。
 * - 长度：短到两个字、又没有问号感叹号的，基本就是敷衍。
 *
 * 刻意**不做**的一件事：判断「他是不是生气了」。
 * 那种推断错了会扭曲后面所有对话，而且没有任何办法复核——推错比不推更糟。
 * 情绪该往哪走，交给 [EmotionEngine.onUserTurn] 用上面这些事实去算。
 */
internal enum class TurnMark {
    /** 夸我：厉害、可爱、谢谢、抱抱。 */
    PRAISE,

    /** 道歉：对不起、我错了、别生气。 */
    APOLOGY,

    /** 关心：你还好吗、怎么了、在想什么。 */
    CARE,

    /** 要走：晚安、去忙、先走了。 */
    FAREWELL,
}

/** 一句话的形状。只放观察得到的东西，不含任何推断。 */
internal data class TurnShape(
    /** 原文，由头里要引用它，所以留着。 */
    val text: String,
    /** 去掉空白后的字符数。 */
    val chars: Int,
    val nickname: Nickname,
    val marks: Set<TurnMark>,
    /** 距上一次听他说话多久。 */
    val sinceLastHeardMs: Long,
    /** 敷衍：单看就是「嗯」这一档。 */
    val perfunctory: Boolean,
    /** 认真：够长，值得当成一次真的回应。 */
    val substantive: Boolean,
)

internal object EmotionTurnSignals {

    /**
     * 敷衍词表。
     *
     * 只收「单看就是敷衍」的：多一个字就可能是正经回答，那种留给长度规则去判。
     * 「没事」「可以」这种有安慰/同意含义的词**故意不收**——收了就会把安慰判成冷淡，
     * 那是最难看的一种误判。
     */
    private val PERFUNCTORY_WORDS = setOf(
        "嗯", "嗯嗯", "哦", "哦哦", "喔", "噢", "呃", "额",
        "行", "行吧", "好", "好的", "好吧", "好哦", "好滴",
        "是", "是的", "对", "对对", "收到", "知道了", "晓得了",
        "随便", "都行", "算了", "呵呵", "哈哈", "hhh", "hh", "233",
        "ok", "okay",
    )

    private val PRAISE_WORDS = listOf(
        "厉害", "好棒", "太棒", "真棒", "可爱", "喜欢你", "爱你",
        "谢谢", "辛苦了", "做得好", "真聪明", "心疼", "抱抱", "摸摸", "亲亲", "乖",
    )

    private val APOLOGY_WORDS = listOf(
        "对不起", "抱歉", "我错了", "是我不好", "别生气", "原谅我", "怪我",
    )

    /**
     * 关心词表。
     *
     * 只收**冲着我说**的那几句。「心情不好」「不开心」故意不收——
     * 那是他在说自己的状态，判成「他在关心我」就完全反了，
     * 而且是那种会一路错下去的反。
     */
    private val CARE_WORDS = listOf(
        "你还好吗", "你没事吧", "还好吗", "怎么了", "你难过吗", "在想什么",
    )

    private val FAREWELL_WORDS = listOf(
        "晚安", "我睡了", "先睡了", "去忙", "先走", "拜拜", "再见", "下线", "出门了", "到点了",
    )

    /** 结尾的标点/语气符，判断「敷衍」前先削掉，但不削问号——问号是正经提问。 */
    private val TAIL_CHARS =
        charArrayOf('。', '！', '!', '.', '，', ',', '~', '～', '…', '、')

    /** 到这个长度就算认真回了一次。中文里九个字以上基本都带了内容。 */
    private const val SUBSTANTIVE_CHARS = 12

    fun analyze(text: String, sinceLastHeardMs: Long = 0L): TurnShape {
        val compact = text.replace(WHITESPACE, "")
        val stripped = trimTail(compact)
        val nickname = Nickname.detect(text)
        val marks = buildSet {
            if (PRAISE_WORDS.any { compact.contains(it) }) add(TurnMark.PRAISE)
            if (APOLOGY_WORDS.any { compact.contains(it) }) add(TurnMark.APOLOGY)
            if (CARE_WORDS.any { compact.contains(it) }) add(TurnMark.CARE)
            if (FAREWELL_WORDS.any { compact.contains(it) }) add(TurnMark.FAREWELL)
        }
        // 有称呼或带明确意思的词，就不按「敷衍」算，两套判据不叠加。
        val perfunctory = nickname == Nickname.None && marks.isEmpty() && isPerfunctory(stripped, compact)
        return TurnShape(
            text = text,
            chars = compact.length,
            nickname = nickname,
            marks = marks,
            sinceLastHeardMs = sinceLastHeardMs,
            perfunctory = perfunctory,
            substantive = compact.length >= SUBSTANTIVE_CHARS,
        )
    }

    /**
     * 两个字以内、没有问号感叹号的，按敷衍算。
     *
     * 误判成本不对称：把「在吗」判成敷衍只是少涨一点联结感，
     * 而把敷衍漏判掉，冷落就永远攒不起来。所以短句宁可算敷衍。
     */
    private fun isPerfunctory(stripped: String, compact: String): Boolean {
        if (PERFUNCTORY_WORDS.contains(stripped.lowercase())) return true
        if (stripped.isEmpty() || stripped.length > 2) return false
        return !compact.any { it == '?' || it == '？' || it == '!' || it == '！' }
    }

    private fun trimTail(text: String): String {
        var end = text.length
        while (end > 0 && TAIL_CHARS.contains(text[end - 1])) end--
        return text.substring(0, end)
    }

    private val WHITESPACE = Regex("[\\s\\u3000]+")
}
