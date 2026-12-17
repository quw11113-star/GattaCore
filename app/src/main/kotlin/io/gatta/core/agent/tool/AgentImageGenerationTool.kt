package io.gatta.core.agent.tool

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.provider.MediaStore
import android.util.Base64
import io.gatta.core.agent.media.AgentImageCodec
import io.gatta.core.agent.model.AgentHttpClient
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.data.model.ImageGenerationSettings
import io.gatta.core.data.model.ProviderSetting
import io.gatta.core.data.repository.ProviderRepository
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * 图像生成工具。
 *
 * 走 OpenAI 兼容的 `/v1/images/generations` 端点，拿 base64，写进系统相册。
 *
 * 为什么单独做一个工具、而不是把图像模型塞进 Subagent：
 * 图像模型不接受 `/v1/chat/completions`（实测返回 400
 * "This model is not supported on the Chat Completions endpoint"），
 * 而 Agent 的子智能体一律走对话协议。所以走不通的是架构，不是配置。
 */
internal class AgentImageGenerationTool @JvmOverloads constructor(
    private val context: Context,
    /**
     * 图像生成设置源。
     *
     * 做成注入而不是直接依赖 SettingsDataStore：工具类不该知道数据层长什么样，
     * 也避免再次因为包名写错而编译失败。
     *
     * **必须是 suspend lambda** —— `SettingsDataStore.imageGenerationSettings()` 是挂起函数，
     * 非挂起的 `() -> T` 装不下它。
     *
     * 传 null 表示不读设置，由 [resolveTarget] 自动扫描可用的生图服务商。
     */
    private val settingsProvider: (suspend () -> ImageGenerationSettings)? = null,
) {
    suspend fun generate(args: JSONObject): AgentModelClient.ToolResult = withContext(Dispatchers.IO) {
        val prompt = args.optString("prompt").trim()
        if (prompt.isEmpty()) return@withContext fail("INVALID_ARGUMENTS", "prompt 不能为空")
        if (prompt.length > MAX_PROMPT_CHARS) {
            return@withContext fail("INVALID_ARGUMENTS", "prompt 超过 $MAX_PROMPT_CHARS 字符")
        }

        val settings = settingsProvider?.invoke()
        val count = args.optInt("count", 1).coerceIn(1, MAX_COUNT)
        val size = args.optString("size").trim()
            .ifBlank { settings?.size?.takeIf { it.isNotBlank() } ?: ImageGenerationSettings.DEFAULT_SIZE }

        val references = readReferences(args)
        if (references.size > MAX_REFERENCES) {
            return@withContext fail("INVALID_ARGUMENTS", "参考图最多 $MAX_REFERENCES 张")
        }

        val uploads = if (references.isEmpty()) {
            emptyList<UploadReference>()
        } else {
            val loaded = mutableListOf<UploadReference>()
            for ((index, reference) in references.withIndex()) {
                val prepared = try {
                    loadReference(reference)
                } catch (failure: Throwable) {
                    return@withContext fail(
                        "IMAGE_REFERENCE_FAILED",
                        "第 ${index + 1} 张参考图读取失败：${failure.message ?: failure.javaClass.simpleName}",
                    )
                }
                loaded.add(prepared)
            }
            loaded
        }

        val target = resolveTarget(settings)
            ?: return@withContext fail(
                "IMAGE_NO_PROVIDER",
                "没有可用的图像生成服务商。请在设置里指定一个支持 /v1/images/generations 的服务商与模型。",
            )

        var mode = if (uploads.isEmpty()) "text" else "img2img"
        val generated = mutableListOf<String>()
        val failures = mutableListOf<String>()
        for (i in 1..count) {
            runCatching {
                if (uploads.isEmpty()) {
                    GenerationResult(requestOne(target, prompt, size), "text")
                } else {
                    requestWithReferences(target, prompt, size, uploads)
                }
            }
                .onSuccess { result ->
                    mode = result.mode
                    val saved = runCatching { saveToGallery(result.bytes, prompt) }.getOrNull()
                    if (saved != null) generated.add(saved) else failures.add("第 $i 张写入相册失败")
                }
                .onFailure { failures.add("第 $i 张：${it.message ?: it.javaClass.simpleName}") }
        }

        if (generated.isEmpty()) {
            return@withContext fail(
                "IMAGE_GENERATION_FAILED",
                "生成失败：${failures.joinToString("；").ifBlank { "未知原因" }}",
            )
        }

        val payload = JSONObject()
            .put("ok", true)
            .put("model", target.model)
            .put("provider", target.providerName)
            .put("size", size)
            .put("count", generated.size)
            .put("paths", JSONArray(generated))
            .put("uri", generated.first())
            .put("mode", mode)
            .put("references", uploads.size)
            .put("message", "已保存 ${generated.size} 张到相册")

        AgentModelClient.ToolResult(content = payload.toString())
    }

    // ---------------------------------------------------------------- 选路

    private data class Target(
        val baseUrl: String,
        val apiKey: String,
        val model: String,
        val providerName: String,
    )

    private suspend fun resolveTarget(settings: ImageGenerationSettings?): Target? {
        /*
         * 0. 独立生图配置优先。
         *
         * 这一条是「模型列表里拉不到生图模型」的正解：中转站把生图模型单独挂着时，
         * 对话目录的过滤会把它们筛掉，所以从 Provider 列表里永远选不中。
         * 这里绕过 Provider，直连生图端点。
         */
        val directBase = settings?.baseUrl?.trim().orEmpty()
        val directKey = settings?.apiKey?.trim().orEmpty()
        if (directBase.isNotEmpty() && directKey.isNotEmpty()) {
            val models = settings?.knownModels.orEmpty()
            val model = settings?.modelId?.takeIf { it.isNotBlank() }
                ?: models.firstOrNull()
                ?: probeModels(directBase, directKey).models.firstOrNull()
            if (model != null) {
                return Target(endpointBase(directBase), directKey, model, "生图独立配置")
            }
        }

        ProviderRepository.ensureBuiltInsMerged()
        val all = ProviderRepository.allProviders().filter { it.isEnabled }

        // 1. 明确指定了服务商
        val explicit = settings?.providerId?.takeIf { it.isNotBlank() }?.let { id ->
            all.firstOrNull { it.id == id }
        }
        if (explicit != null) {
            val model = settings?.modelId?.takeIf { it.isNotBlank() }
                ?: discoverImageModel(explicit).firstOrNull()
            if (model != null && explicit.baseUrl.isNotBlank() && explicit.apiKey.isNotBlank()) {
                return Target(endpointBase(explicit.baseUrl), explicit.apiKey.trim(), model, explicit.name)
            }
        }

        // 2. 自动扫：谁家能把图像模型列出来就用谁
        val preferred = settings?.modelId?.takeIf { it.isNotBlank() }
        for (provider in all) {
            if (provider.baseUrl.isBlank() || provider.apiKey.isBlank()) continue
            val models = discoverImageModel(provider)
            if (models.isEmpty()) continue
            val model = preferred?.takeIf { it in models } ?: models.first()
            return Target(endpointBase(provider.baseUrl), provider.apiKey.trim(), model, provider.name)
        }
        return null
    }

    /**
     * 把用户填的地址规范成「能直接拼 /images/generations 和 /models」的基址。
     *
     * 实测 2026-11-29：`https://api.ginka.cloud` 直接拼 `/models` 返回的是 HTML 首页
     * （HTTP 200 但不是 JSON），于是模型列表永远是空的——这不是服务商坏了，
     * 是地址缺了版本段。这里统一补 `/v1`，去掉误填的完整端点后缀，
     * 让「填域名」和「填 /v1」两种直觉都能用。
     */
    internal fun endpointBase(raw: String): String {
        var base = raw.trim()
        if (base.isEmpty()) return ""
        // 误贴了完整对话端点
        for (suffix in listOf("/chat/completions", "/completions", "/images/generations", "/models")) {
            if (base.endsWith(suffix)) base = base.dropLast(suffix.length)
        }
        base = base.trimEnd('/')
        if (base.isEmpty()) return ""
        // 已含版本段（/v1、/v1beta、/openai/v1 …）就原样用
        if (Regex("/v\\d+(?:beta)?", RegexOption.IGNORE_CASE).containsMatchIn(base)) return base
        return "$base/v1"
    }

    /**
     * 拉模型列表的独立入口，给设置页的「拉取模型」按钮用。
     *
     * 先按规范化地址试一次；拿不到 JSON 再退回原始地址试一次——某些中转站的
     * 版本段形状不标准，两条路都走一遍比只猜一种更省用户时间。
     */
    suspend fun probeModels(baseUrl: String, apiKey: String): ModelProbe = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (baseUrl.isBlank() || key.isEmpty()) {
            return@withContext ModelProbe(false, emptyList(), "请先填写地址和密钥")
        }
        val candidates = listOf(endpointBase(baseUrl))
            .plus(baseUrl.trim().trimEnd('/'))
            .distinct()
        var lastError = ""
        for (base in candidates) {
            if (base.isEmpty()) continue
            val result = fetchModels(base, key)
            if (result.first != null) {
                return@withContext ModelProbe(true, result.first!!, null)
            }
            lastError = result.second
        }
        ModelProbe(false, emptyList(), lastError.ifBlank { "拉取失败" })
    }

    private fun fetchModels(base: String, key: String): Pair<List<String>?, String> = try {
        val request = Request.Builder()
            .url("$base/models")
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $key")
            .get()
            .build()
        probeClient.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                return null to ("HTTP ${response.code}")
            }
            // HTML 首页也会回 200，必须确认真的是 JSON 才有意义
            val trimmed = text.trimStart()
            if (!trimmed.startsWith("{")) {
                return null to ("地址返回的不是 JSON（HTTP ${response.code}），可能缺了 /v1")
            }
            val data = runCatching { JSONObject(trimmed).optJSONArray("data") }.getOrNull()
                ?: return null to "返回里没有 data 字段"
            val ids = (0 until data.length()).mapNotNull { i ->
                data.optJSONObject(i)?.optString("id")?.trim()?.takeIf { it.isNotEmpty() }
            }
            if (ids.isEmpty()) return null to "模型列表为空"
            ids to ""
        }
    } catch (failure: Throwable) {
        null to (failure.message ?: failure.javaClass.simpleName)
    }

    /** 探测结果。error 为 null 时 models 才有意义。 */
    internal data class ModelProbe(
        val ok: Boolean,
        val models: List<String>,
        val error: String?,
    )

    /** 拉一次 /v1/models，挑出名字像图像模型的。失败就返回空，由上层继续试下一个。 */
    private fun discoverImageModel(provider: ProviderSetting): List<String> {
        if (provider.baseUrl.isBlank() || provider.apiKey.isBlank()) return emptyList()
        return try {
            val url = endpointBase(provider.baseUrl) + "/models"
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer ${provider.apiKey.trim()}")
                .get()
                .build()
            probeClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    emptyList()
                } else {
                    val body = response.body?.string().orEmpty()
                    val data = runCatching { JSONObject(body).optJSONArray("data") }.getOrNull()
                    if (data == null) {
                        emptyList()
                    } else {
                        val found = mutableListOf<String>()
                        for (i in 0 until data.length()) {
                            val item = data.optJSONObject(i) ?: continue
                            val id = item.optString("id").trim()
                            if (id.isNotEmpty() &&
                                IMAGE_MODEL_MARKERS.any { marker -> marker in id.lowercase() }
                            ) {
                                found.add(id)
                            }
                        }
                        found.toList()
                    }
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    // ---------------------------------------------------------------- 请求

    private fun requestOne(target: Target, prompt: String, size: String): ByteArray {
        val body = JSONObject()
            .put("model", target.model)
            .put("prompt", prompt)
            .put("n", 1)
            .put("size", size)
            .toString()
        val request = Request.Builder()
            .url(target.baseUrl + "/images/generations")
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer ${target.apiKey}")
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        return client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val message = runCatching {
                    JSONObject(text).optJSONObject("error")?.optString("message")
                }.getOrNull().takeUnless { it.isNullOrBlank() }
                error("HTTP ${response.code}${message?.let { " · $it" }.orEmpty()}")
            }
            val data = JSONObject(text).optJSONArray("data")
                ?: error("服务商没有返回 data 字段")
            val first = data.optJSONObject(0) ?: error("data 为空")
            val b64 = first.optString("b64_json").trim()
            if (b64.isNotEmpty()) {
                android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            } else {
                val url = first.optString("url").trim()
                if (url.isEmpty()) error("返回里既没有 b64_json 也没有 url")
                download(url)
            }
        }
    }

    private fun download(url: String): ByteArray {
        val request = Request.Builder().url(url).get().build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("下载图片失败 HTTP ${response.code}")
            response.body?.bytes() ?: error("下载图片为空")
        }
    }


    // ---------------------------------------------------------------- 图生图

    /** 一次生成的结果 + 实际走的通道，便于回报是哪条路生效。 */
    private data class GenerationResult(val bytes: ByteArray, val mode: String)

    /**
     * 一张已就绪的参考图。
     *
     * dataUrl 供 /images/generations 的内联参考图字段使用；
     * bytes/mime 供 /images/edits 的 multipart 使用。
     */
    private class UploadReference(val bytes: ByteArray, val mime: String, val extension: String) {
        val dataUrl: String =
            "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    /**
     * 带参考图的生成。
     *
     * 路线按兼容性降级：
     * 1. `/images/edits` + multipart `image[]` —— OpenAI 官方图生图端点；
     * 2. `/images/generations` + `image` 数组（data URL）—— 多数中转站的实现；
     * 3. `/images/generations` + `images` 数组 —— 少数中转用的复数名。
     *
     * 三条都失败时把每条的原始报错都带上，避免只看到「失败」却不知道服务商缺哪块能力。
     */
    private fun requestWithReferences(
        target: Target,
        prompt: String,
        size: String,
        references: List<UploadReference>,
    ): GenerationResult {
        var editFailure: String? = null
        try {
            return GenerationResult(
                requestEdits(target, prompt, editsSize(size), references),
                "img2img-edits",
            )
        } catch (failure: Throwable) {
            editFailure = failure.readableMessage()
        }
        for (field in INLINE_IMAGE_FIELDS) {
            try {
                return GenerationResult(
                    requestInline(target, prompt, size, field, references),
                    "img2img-$field",
                )
            } catch (failure: Throwable) {
                editFailure = (editFailure ?: "") + "；$field：" + failure.readableMessage()
            }
        }
        error(
            "图生图失败（edits 与 inline 都不通）：${editFailure.orEmpty()}。" +
                "该服务商可能不支持带参考图的生成，请换支持图生图的模型或中转。",
        )
    }

    private fun requestEdits(
        target: Target,
        prompt: String,
        size: String,
        references: List<UploadReference>,
    ): ByteArray {
        val form = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", target.model)
            .addFormDataPart("prompt", prompt)
            .addFormDataPart("n", "1")
            .addFormDataPart("size", size)
        references.forEachIndexed { index, reference ->
            form.addFormDataPart(
                "image[]",
                "reference-${index + 1}.${reference.extension}",
                reference.bytes.toRequestBody(reference.mime.toMediaType()),
            )
        }
        val request = Request.Builder()
            .url(target.baseUrl + "/images/edits")
            .header("Authorization", "Bearer ${target.apiKey}")
            .post(form.build())
            .build()
        return readImageBytes(request)
    }

    private fun requestInline(
        target: Target,
        prompt: String,
        size: String,
        field: String,
        references: List<UploadReference>,
    ): ByteArray {
        val images = JSONArray()
        references.forEach { images.put(it.dataUrl) }
        val body = JSONObject()
            .put("model", target.model)
            .put("prompt", prompt)
            .put("n", 1)
            .put("size", size)
            .put(field, images)
            .toString()
        val request = Request.Builder()
            .url(target.baseUrl + "/images/generations")
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer ${target.apiKey}")
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        return readImageBytes(request)
    }

    /** 统一解析 OpenAI 兼容的图片响应：优先 b64_json，其次 url 下载。 */
    private fun readImageBytes(request: Request): ByteArray =
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val message = runCatching {
                    JSONObject(text).optJSONObject("error")?.optString("message")
                }.getOrNull().takeUnless { it.isNullOrBlank() }
                error("HTTP ${response.code}${message?.let { " · $it" }.orEmpty()}")
            }
            val data = JSONObject(text).optJSONArray("data")
                ?: error("服务商没有返回 data 字段")
            val first = data.optJSONObject(0) ?: error("data 为空")
            val b64 = first.optString("b64_json").trim()
            if (b64.isNotEmpty()) {
                Base64.decode(b64, Base64.DEFAULT)
            } else {
                val url = first.optString("url").trim()
                if (url.isEmpty()) error("返回里既没有 b64_json 也没有 url")
                download(url)
            }
        }

    /**
     * 读取一张参考图。
     *
     * 支持相册 content URI、本地绝对路径、file URI 与 http(s) 链接；
     * 解析与压缩交给 AgentImageCodec（它已经处理方向、缩放与大小上限），
     * 这里只把结果拆成上传需要的形态。
     */
    private fun loadReference(raw: String): UploadReference {
        val value = raw.trim()
        if (value.isEmpty()) error("参考图地址为空")
        val image = AgentImageCodec.fromReference(context, value, "generate_image_reference")
            ?: error("无法解析参考图：$value")
        val reference = image.reference
        if (reference.startsWith("data:image/", ignoreCase = true)) {
            val marker = reference.indexOf("base64,")
            if (marker <= 5) error("参考图 data URL 格式异常")
            val mime = reference.substring("data:".length, marker - 1)
                .ifBlank { "image/jpeg" }
            val bytes = Base64.decode(reference.substring(marker + 7), Base64.DEFAULT)
            if (bytes.isEmpty()) error("参考图内容为空")
            return UploadReference(bytes, mime, extensionFor(mime))
        }
        // http(s) 链接：Codec 只保留 URL，正文要自己下载
        val bytes = download(reference)
        if (bytes.isEmpty()) error("参考图下载为空")
        val mime = detectImageMime(bytes)
            ?: image.mimeType.takeIf { it.startsWith("image/") }
            ?: "image/jpeg"
        return UploadReference(bytes, mime, extensionFor(mime))
    }

    private fun readReferences(args: JSONObject): List<String> {
        val array = args.optJSONArray("images") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            array.optString(index).trim().takeIf { it.isNotEmpty() }
        }
    }

    /**
     * GPT 系图像编辑端点只接受三档尺寸，其它值会被直接拒；
     * 按长宽比就近映射，而不是把请求原样打回去吃一个 400。
     */
    private fun editsSize(size: String): String {
        val normalized = size.trim().lowercase()
        if (normalized in EDITS_SIZES) return normalized
        val parts = normalized.split('x')
        val width = parts.getOrNull(0)?.toIntOrNull()
        val height = parts.getOrNull(1)?.toIntOrNull()
        if (width == null || height == null || width <= 0 || height <= 0) return EDITS_SIZES[0]
        return when {
            height.toDouble() / width > 1.2 -> EDITS_SIZES[2]
            width.toDouble() / height > 1.2 -> EDITS_SIZES[1]
            else -> EDITS_SIZES[0]
        }
    }

    private fun detectImageMime(bytes: ByteArray): String? = when {
        bytes.size > 8 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() -> "image/png"
        bytes.size > 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
        bytes.size > 16 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() -> "image/webp"
        bytes.size > 8 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() -> "image/gif"
        else -> null
    }

    private fun extensionFor(mime: String): String = when (mime.lowercase()) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> "jpg"
    }

    private fun Throwable.readableMessage(): String = message ?: javaClass.simpleName

    // ---------------------------------------------------------------- 存相册
    /** 写进 MediaStore，相册立刻可见，不需要额外发广播。返回 content URI。 */
    private fun saveToGallery(bytes: ByteArray, prompt: String): String {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth.takeIf { it > 0 } ?: 1024
        val height = bounds.outHeight.takeIf { it > 0 } ?: 1024

        val actualMime = detectImageMime(bytes) ?: "image/png"
        val ext = extensionFor(actualMime)
        val name = "Gatta-${System.currentTimeMillis()}-${slug(prompt)}.$ext"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, actualMime)
            put(MediaStore.Images.Media.WIDTH, width)
            put(MediaStore.Images.Media.HEIGHT, height)
            put(MediaStore.Images.Media.RELATIVE_PATH, ALBUM_DIR)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("无法在相册中创建条目")
        resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("无法写入相册")
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri.toString()
    }

    private fun slug(prompt: String): String =
        prompt.replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-').take(24).ifBlank { "image" }

    // ---------------------------------------------------------------- 杂项

    private fun fail(code: String, message: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(
            content = JSONObject()
                .put("ok", false)
                .put("code", code)
                .put("message", message)
                .toString(),
        )

    private companion object {
        const val MAX_COUNT = 4
        const val MAX_PROMPT_CHARS = 4000
        const val MAX_REFERENCES = 4
        val INLINE_IMAGE_FIELDS = listOf("image", "images")
        val EDITS_SIZES = listOf("1024x1024", "1536x1024", "1024x1536")
        const val ALBUM_DIR = "DCIM/GattaCore"

        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        /** 图像模型名字里常见的关键词。注意这是「用来挑生图模型」，和聊天目录的排除列表方向相反。 */
        val IMAGE_MODEL_MARKERS = listOf(
            "image", "dall-e", "flux", "stable-diffusion", "sd3", "sdxl",
            "wanx", "hidream", "seedream", "imagen", "kolors", "recraft",
        )

        /** 只用于 /models 探测：慢或不可达的服务商不应拖住生图主流程。 */
        val probeClient: OkHttpClient by lazy {
            AgentHttpClient.client.newBuilder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(12, TimeUnit.SECONDS)
                .build()
        }

        /** 生图常要 30 秒以上，读超时给足。 */
        val client: OkHttpClient by lazy {
            AgentHttpClient.client.newBuilder()
                .readTimeout(180, TimeUnit.SECONDS)
                .callTimeout(240, TimeUnit.SECONDS)
                .build()
        }
    }
}
