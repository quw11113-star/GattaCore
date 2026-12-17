package io.gatta.core.agent.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.WeakHashMap

/**
 * 上下文体积的本地估算。
 *
 * 服务端 usage 只代表「它自己认为」的占用：中转站可能把缓存命中排除在
 * prompt_tokens 之外，模型目录里的窗口值也可能高于实际可用值。压缩判据
 * 因此不能只依赖其中任何一方，这里按消息内容给出一个与厂商无关的下限估计。
 *
 * 估算用于决定何时压缩、尾部保留多少、压缩后是否达标，绝不参与请求参数。
 * 多模态内容按结构计费，不按 JSON 文本长度计，避免内联图片把估算推到离谱。
 */
internal object AgentContextBudget {

    /**
     * 消息级 token 估算缓存：以 JSONObject 引用为 key。
     * 历史消息在 Prompt Cache 保护下写入后不可变，因此旧消息每轮 O(1) 命中，无需重复逐码点统计。
     */
    private val messageTokenCache: MutableMap<JSONObject, Int> =
        Collections.synchronizedMap(WeakHashMap<JSONObject, Int>())

    /** 估算消息数组的 token 体积；跳过前 [systemCount] 条系统提示。 */
    fun estimate(messages: JSONArray, systemCount: Int = 0): Int {
        var total = 0L
        for (index in systemCount.coerceAtLeast(0) until messages.length()) {
            val message = messages.optJSONObject(index) ?: continue
            total += estimateMessageCached(message)
        }
        return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    // 注入余量最多占窗口的四分之一：避免手动填得过大导致长期过早压缩。
    fun providerReserve(configured: Int, window: Int): Int = configured.coerceIn(0, window / 4)

    fun sum(vararg tokens: Int): Int = tokens.sumOf { it.toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    fun requestEstimate(messages: JSONArray, schemaTokens: Int, reserveTokens: Int, previousUsage: Int?): Int =
        maxOf(previousUsage ?: 0, sum(estimate(messages), schemaTokens, reserveTokens))

    /** 带缓存的单条消息估算；仅用于写入后不再原地修改的 JSONObject。 */
    fun estimateMessageCached(message: JSONObject): Int {
        messageTokenCache[message]?.let { return it }
        val estimated = estimateMessage(message)
        messageTokenCache[message] = estimated
        return estimated
    }

    fun invalidateMessageTokenCache(message: JSONObject) {
        messageTokenCache.remove(message)
    }

    fun clearMessageTokenCache() {
        messageTokenCache.clear()
    }

    /** 估算单条消息；压缩时用它决定尾部保留到哪里。 */
    fun estimateMessage(message: JSONObject): Int {
        val total = estimateContent(message.opt("content")).toLong() +
            estimateText(message.opt("reasoning_content") as? String ?: "") +
            estimateText(message.opt("tool_calls")?.toString() ?: "") +
            MESSAGE_OVERHEAD_TOKENS
        return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * 估算单段文本的 token 体积。
     *
     * 宽字符（CJK 等）按一字一 token，其余按四字符一 token。系数刻意取在偏下
     * 的位置：估高了会把正常会话推去压缩，估低了只是回到原来的漏报。
     */
    fun estimateText(text: String): Int {
        if (text.isEmpty()) return 0
        var wide = 0
        var narrow = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            if (codePoint >= WIDE_CODE_POINT_START) wide++ else narrow++
            index += Character.charCount(codePoint)
        }
        return wide + (narrow + NARROW_CHARS_PER_TOKEN - 1) / NARROW_CHARS_PER_TOKEN
    }

    /** 内容可能是纯文本，也可能是多模态 parts 数组。 */
    private fun estimateContent(value: Any?): Int = when (value) {
        null, JSONObject.NULL -> 0
        is JSONArray -> estimateParts(value)
        is String -> estimateText(value)
        else -> estimateText(value.toString())
    }

    private fun estimateParts(parts: JSONArray): Int {
        var total = 0
        for (index in 0 until parts.length()) {
            val part = parts.optJSONObject(index)
            if (part == null) {
                total += estimateText(parts.optString(index))
                continue
            }
            total += when (part.optString("type")) {
                "text", "input_text", "output_text" -> estimateText(part.optString("text"))
                // 图片、音频等按固定额度计，避免 base64 把估算推到离谱。
                else -> MEDIA_PART_TOKENS
            }
        }
        return total
    }

    private const val WIDE_CODE_POINT_START = 0x2E80
    private const val NARROW_CHARS_PER_TOKEN = 4
    private const val MESSAGE_OVERHEAD_TOKENS = 4
    private const val MEDIA_PART_TOKENS = 1_000
}
