package io.gatta.core.emotion

import org.json.JSONArray
import org.json.JSONObject

/**
 * 把情绪投影进请求。
 *
 * **为什么不能写进系统提示**
 *
 * `AgentPromptBuilder` 里记着一条硬约束：系统提示是请求前缀的开头，
 * 任何字节变化都会让其后的全部历史失去缓存。情绪每轮都变，
 * 放进去等于每轮都把整段缓存扔掉重算——一晚上就能烧掉一个月的额度。
 *
 * 所以走和 [io.gatta.core.agent.model.AssistantScreenContextProjection] 同一条路：
 * **只在发给 Provider 的那一份副本末尾追加，不写 transcript、不写持久上下文。**
 * 位置在最后，是因为尾部变动的代价最小——它前面的部分仍然命中缓存。
 *
 * 还有一个必须遵守的点：这段文字是**状态描述与行为倾向**，不是指令。
 * 它不说「请用伤心的语气回答」，只说「此刻是什么感受、刚刚发生了什么、
 * 这一轮我大概会怎么说话」。给它祈使句它就会表演，而表演不是情绪。
 *
 * **为什么要分三档（P7）**
 *
 * 原来这里是「角色会话就每轮塞一整段」——中性状态也塞。
 * 两个后果：一是纯浪费（每轮几百 token），二是模型会以为
 * 「每一轮都必须谈情绪」，于是每句话都要带情绪，反而更假。
 * 现在 [EmotionEngine.layer] 按离中性多远分 NONE / BRIEF / FULL：
 * 平静时一个字都不加，轻微偏离给一行，只有真有由头才给一整段。
 */
internal object EmotionProjection {

    private const val MARKER = "_gatta_emotion_state"

    /**
     * 这一轮注入多少。
     *
     * [roleplay] 传的是「这个会话该不该谈情绪」——纯工具型任务不该谈。
     */
    fun layer(roleplay: Boolean, state: EmotionState = EmotionRuntime.current()): EmotionLayer {
        if (!roleplay || !EmotionRuntime.isEnabled()) return EmotionLayer.NONE
        return EmotionEngine.layer(state)
    }

    /**
     * 追加到请求副本的末尾。
     *
     * 返回的数组是新建的，调用方的 messages / transcript 完全不受影响。
     * [enabled] 为 false（非角色会话）、或者状态离中性不够远时，
     * 只摘掉自己上一轮的残留，不做任何追加——零 token 开销。
     */
    fun project(messages: JSONArray, enabled: Boolean = true): JSONArray {
        if (!EmotionRuntime.isEnabled()) return messages

        // 同一请求里可能被调多次，先把自己上一条摘掉，避免叠加。
        val base = withoutMarker(messages)
        if (!enabled) return base

        val state = EmotionRuntime.current()
        val text = when (layer(enabled, state)) {
            EmotionLayer.NONE -> return base
            EmotionLayer.BRIEF -> EmotionEngine.brief(state)
            EmotionLayer.FULL -> EmotionEngine.perceive(state)
        }
        if (text.isBlank()) return base

        return JSONArray().also { projected ->
            for (index in 0 until base.length()) projected.put(base.getJSONObject(index))
            // role 用 system 而不是 user：它不是用户在说话，是环境状态。
            // 放在最后一条，前面的历史前缀不受影响，缓存仍然命中。
            projected.put(
                JSONObject()
                    .put("role", "system")
                    .put(MARKER, true)
                    .put("content", text),
            )
        }
    }

    /** 桌宠取用的、掩饰之前的表情。 */
    fun outward(): OutwardExpression = EmotionEngine.express(EmotionRuntime.current())

    /**
     * 从用户这一句话里读情绪输入。
     *
     * 原来这里只做一件事：认出称呼，其余交给模型自己理解——
     * 结果是「嗯」「哦」「好」这类回应在状态上不留任何痕迹，
     * 连着几轮敷衍，底色一点都没动。
     *
     * 现在交给 [EmotionTurnSignals] 先把这句话的**形状**读出来
     * （叫法、长度、是不是敷衍、隔了多久），再由 [EmotionEngine.onUserTurn]
     * 用这些事实推动状态。
     *
     * 唯一仍然不做的事：推断「他是不是生气了」。
     * 那种判断没法复核，错了会扭曲后面所有对话——推错比不推更糟。
     */
    fun observeUserMessage(text: String, now: Long = System.currentTimeMillis()) {
        if (!EmotionRuntime.isEnabled()) return
        val state = EmotionRuntime.current()
        val since = if (state.lastHeardAt > 0L) state.lastHeardAt else state.updatedAt
        val turn = EmotionTurnSignals.analyze(
            text = text,
            sinceLastHeardMs = if (since > 0L) (now - since).coerceAtLeast(0L) else 0L,
        )
        EmotionRuntime.update(now) { current -> EmotionEngine.onUserTurn(current, turn, now) }
    }

    /** 把数组里带自己标记的那条去掉；没有就原样返回，不复制。 */
    private fun withoutMarker(messages: JSONArray): JSONArray {
        val marked = (0 until messages.length()).any { messages.optJSONObject(it)?.has(MARKER) == true }
        if (!marked) return messages
        return JSONArray().also { clean ->
            for (index in 0 until messages.length()) {
                val message = messages.getJSONObject(index)
                if (!message.optBoolean(MARKER)) clean.put(message)
            }
        }
    }
}
