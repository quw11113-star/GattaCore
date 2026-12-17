package io.gatta.core.agent.accessibility

/**
 * SET_TEXT 之后的回读验证。
 *
 * 根本问题：动作成功和「能立刻验证成功」被绑成了一件事。
 * `ACTION_SET_TEXT` 返回 true 时文字已经写入，但 Compose 文本框是异步重组的，
 * 紧接着的一次 `refresh()` 往往读到空。实测 2026-11-24 的真机现场：
 *
 * ```
 * set-text-mismatch expected_chars=6 observed_chars=0
 * ```
 *
 * 而屏幕上的输入框里，那 6 个字明明已经在了。
 *
 * 所以这里把判定拆成三件事：
 * 1. 读到一致          → 已确认；
 * 2. 读到空            → 大概率还没渲染完，继续等，等到期仍空就说「未能确认」；
 * 3. 读到具体但不同    → 真实的冲突，立刻停下，别重复写。
 *
 * 注意：「未能确认」不是失败。动作已经被节点接受，这是事实；
 * 只是没拿到内容层的证据。调用方按“已写入但未验证”处理即可。
 */
internal object TextSetVerification {
    enum class Decision {
        /** 读回内容与请求一致。 */
        VERIFIED,

        /** 读回成功但内容与请求不同：真实冲突，应停止而不是重试写入。 */
        MISMATCH,

        /** 到期仍读不到内容（refresh 失败或一直是空）。动作已被接受，但无法确认内容。 */
        UNVERIFIABLE,

        /** 密码框按设计不回读。 */
        PASSWORD,
    }

    /**
     * 有界轮询：给异步重组留出时间，但不无限等。
     *
     * @param read 读一次当前文本；refresh 失败返回 null。
     */
    fun verify(
        expected: String,
        isPassword: Boolean,
        read: () -> String?,
    ): Decision {
        if (isPassword) return Decision.PASSWORD
        repeat(attempts) { attempt ->
            when (val observed = read()) {
                null -> Unit // refresh 失败，下一轮再试
                expected -> return Decision.VERIFIED
                // 空串不等于“写错了”：多数是重组还没跑完，继续等。
                "" -> if (expected.isEmpty()) return Decision.VERIFIED
                else -> return Decision.MISMATCH
            }
            if (attempt < attempts - 1) sleep(intervalMillis)
        }
        return Decision.UNVERIFIABLE
    }

    /** 轮询次数：4 次 × 60ms ≈ 240ms，够覆盖一帧到几帧的重组。 */
    var attempts: Int = 4
        set(value) {
            field = value.coerceAtLeast(1)
        }

    var intervalMillis: Long = 60L

    /** 便于测试替换；生产就是 Thread.sleep。 */
    var sleep: (Long) -> Unit = { Thread.sleep(it) }
}
