package io.gatta.core.agent.prompt

import java.time.ZoneId

/**
 * 输入预处理：用户消息进入模型前在本机做一次处理。
 *
 * 硬约束：**只允许改写本轮用户消息**。系统提示是请求前缀的开头，任何字节变化都会让其后的
 * 全部历史失去缓存（实测 `cache=379136`，一次系统提示变动 = 三万多 token 全价），
 * 所以这里既拿不到系统提示，也不允许碰历史。
 *
 * 新增一个预处理器只需要：实现本接口 + 在 [PromptPreprocessChain.BUILT_IN] 里登记一行 +
 * 在 `Prefs.Keys` 里给一个开关键。不再需要动 prompt 组装代码。
 */
internal interface PromptPreprocessor {
    /** 稳定标识，用于日志、预算归属与去重。 */
    val id: String

    /**
     * 设置页开关所在的配置键；`null` 表示这条不受设置页控制（例如只用于测试）。
     * 读取时缺省值取 `Prefs.Keys.BOOLEAN_DEFAULTS[key]`，取不到则默认开启。
     */
    val prefsKey: String?

    /**
     * 返回要追加到本轮用户消息末尾的片段；返回 `null` 或空白表示「本轮不改」。
     *
     * 允许抛异常：注册表会吞掉并只跳过这一条，正常对话不受影响。因此这里**不要**
     * 做任何必须成功的副作用。
     */
    fun process(input: PromptPreprocessInput): String?
}

/** 一次预处理所需的全部输入。预处理器只读，不得回写。 */
internal data class PromptPreprocessInput(
    /** 本轮用户输入原文。 */
    val userText: String,
    /** 会话标识；按会话记忆的预处理器据此区分，当前仅作扩展位。 */
    val conversationId: String? = null,
    /**
     * 角色会话。现实时间、系统状态这类事实与剧情设定冲突，
     * 预处理器应自行让路，而不是硬塞进去。
     */
    val roleplay: Boolean = false,
    /** 当前会话使用的模型标识，只用于诊断。 */
    val model: String = "",
    /** 注入时刻，测试可传定值。 */
    val nowMillis: Long = System.currentTimeMillis(),
    /** 注入所用时区，测试可传定值。 */
    val zoneId: ZoneId = ZoneId.systemDefault(),
) {
    /** 在保留原文的前提下换一个时刻/时区，便于链式传递。 */
    fun withTime(millis: Long, zone: ZoneId): PromptPreprocessInput =
        copy(nowMillis = millis, zoneId = zone)
}
