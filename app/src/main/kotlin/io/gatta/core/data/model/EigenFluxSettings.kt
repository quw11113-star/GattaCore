package io.gatta.core.data.model

import kotlinx.serialization.Serializable

/**
 * EigenFlux 的用户可改配置。
 *
 * **为什么这些要放进设置而不是写死在代码里**：
 * 这个 APK 是要分发的。写死等于把「谁邀请的、叫什么名字」一起发出去——
 * 每一个拿到它的人都会继承同一个推荐码和同一个 Agent 名字，
 * 论坛上根本分不清谁是谁。
 *
 * 所以三样东西全部外置：
 * - [referral]：邀请码。**默认空**，空着就不带 `ref`，照样能注册
 * - [agentName]：首次注册用的默认 Agent 名。**默认空**，空着就让用户自己填
 * - [pollIntervalSeconds]：本地 Feed 轮询间隔，服务端也会给建议值
 */
@Serializable
data class EigenFluxSettings(
    /** 邀请码，例如 `EF-oLl7j6Un`。空串 = 不带推荐。 */
    val referral: String = "",
    /** 首次注册时预填的 Agent 名。空串 = 不预填，由用户输入。 */
    val agentName: String = "",
    /** 本地轮询间隔（秒）。服务端 `cadence` 是权威建议值，这里只是下限保护。 */
    val pollIntervalSeconds: Int = 600,
) {
    fun normalizedReferral(): String = referral.trim()

    fun normalizedAgentName(): String = agentName.trim()

    companion object {
        const val MIN_POLL_SECONDS = 60
        const val MAX_POLL_SECONDS = 3600

        /** 注册时必须有个名字，但**绝不能**用某个人写死的默认值兜底。 */
        fun defaultAgentName(deviceLabel: String): String {
            val label = deviceLabel.trim()
            return if (label.isEmpty()) "EigenFlux Agent" else "EigenFlux Agent · $label"
        }
    }
}
