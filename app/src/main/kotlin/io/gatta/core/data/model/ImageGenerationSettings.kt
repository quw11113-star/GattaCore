package io.gatta.core.data.model

import kotlinx.serialization.Serializable

/**
 * 生图配置。
 *
 * 两条路，优先走独立配置：
 *
 * 1. **独立直连**（[baseUrl] + [apiKey] 非空时）—— 只给生图用，不占普通模型服务的名额。
 *    很多中转站把生图模型单独计费、单独限流，混在对话服务商列表里会被
 *    `/v1/chat/completions` 的目录过滤掉，这就是「模型列表里拉不到生图模型」的原因。
 *
 * 2. **借用已有 Provider**（[providerId] 为空则自动扫描）—— 兼容老配置。
 *
 * [size] 是期望输出尺寸，如 `1024x1024`。服务商不支持时会忽略。
 */
@Serializable
internal data class ImageGenerationSettings(
    val providerId: String? = null,
    val modelId: String? = null,
    val size: String = DEFAULT_SIZE,
    /** 独立生图服务的 base URL；含不含 `/v1` 都能用，请求前会规范化。 */
    val baseUrl: String = "",
    /** 独立生图服务的密钥。与 Provider 一样明文落在 DataStore，不额外加密。 */
    val apiKey: String = "",
    /** 最近一次拉到的模型列表，供设置页展示；不由用户手填。 */
    val knownModels: List<String> = emptyList(),
) {
    val isAuto: Boolean
        get() = providerId.isNullOrBlank()

    /** 独立配置是否可用：地址与密钥都填了才算。 */
    val hasDirect: Boolean
        get() = baseUrl.isNotBlank() && apiKey.isNotBlank()

    companion object {
        const val DEFAULT_SIZE = "1024x1024"

        /** 设置页推荐的尺寸档位。 */
        val SIZE_CHOICES = listOf("1024x1024", "1024x1536", "1536x1024", "512x512")
    }
}
