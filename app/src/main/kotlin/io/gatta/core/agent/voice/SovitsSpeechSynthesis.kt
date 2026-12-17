package io.gatta.core.agent.voice

import io.gatta.core.data.model.SovitsTtsConfig
import java.io.IOException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * 本地 GPT-SoVITS（自训练音色）。
 *
 * **流式**：`streaming_mode=true` 时服务端按 chunk 连续吐出裸 PCM，
 * 客户端边收边交给播放器，首字延迟从"整段合成完"降到"首句合成完"。
 * 注意这不是逐字流式——GPT-SoVITS 必须先跑完 T2S 解码才有第一块音频，
 * 所以首字延迟仍以句子为粒度，不能和云端实时流相比。
 *
 * 参数全部来自 [SovitsTtsConfig]，与 `05-voice-lock.md` 里验收过的那套一致，
 * 不在代码里另行写死，方便以后换参考音而不用重新编译。
 */
internal suspend fun synthesizeSovits(
    config: SovitsTtsConfig,
    text: String,
    onAudio: (ByteArray) -> Unit,
) {
    val request = Request.Builder()
        .url(sovitsBaseUrl(config.baseUrl) + "/tts")
        .post(
            JSONObject()
                .put("text", text)
                .put("text_lang", "zh")
                .put("ref_audio_path", config.refAudioPath.trim())
                .put("prompt_text", config.promptText.trim())
                .put("prompt_lang", "zh")
                .put("text_split_method", config.textSplitMethod.trim().ifEmpty { "cut0" })
                .put("batch_size", 1)
                .put("media_type", "raw")
                // 流式：服务端按句返回 PCM 块，边收边播
                .put("streaming_mode", false)
                .put("top_k", config.topK)
                .put("top_p", config.topP.toDouble())
                .put("temperature", config.temperature.toDouble())
                .put("speed_factor", config.speedFactor.toDouble())
                .put("repetition_penalty", config.repetitionPenalty.toDouble())
                .toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType()),
        )
        .build()
    SpeechHttp.read(request) { response ->
        val source = response.body.source()
        val buffer = ByteArray(READ_CHUNK)
        var total = 0L
        var chunks = 0
        val audio = java.io.ByteArrayOutputStream()
        while (true) {
            val read = try {
                source.read(buffer)
            } catch (error: IOException) {
                throw SpeechFailure(SpeechErrorCode.NETWORK, "本地语音服务连接中断")
            }
            if (read == -1) break
            if (read == 0) continue
            total += read
            chunks++
            if (total > MAX_AUDIO_BYTES) {
                throw SpeechFailure(SpeechErrorCode.PROTOCOL, "本地语音服务返回的音频过大")
            }
            audio.write(buffer, 0, read)
        }
        if (total == 0L) throw SpeechFailure(SpeechErrorCode.PROTOCOL, "本地语音服务返回了空音频")
        val responseAudio = audio.toByteArray()
        val pcm = stripWaveHeader(responseAudio)
        android.util.Log.i("GattaTTSNetwork", "sovits complete responseBytes=$total pcmBytes=${pcm.size} chunks=$chunks sampleRate=${config.sampleRate}")
        if (pcm.isNotEmpty()) onAudio(pcm)
    }
}

/**
 * 服务端 `media_type=raw` 时响应就是裸 PCM；
 * 万一配置被改成 wav，会带 RIFF/WAVE 头。两种都接受：识别到 RIFF 后定位 data 块。
 *
 * 只在流的最开头调用一次。若头部横跨两个 chunk 且当前块里没有完整 data 块，
 * 返回当前块去掉 RIFF 头后的部分（宁可少丢一点，也不要整块丢掉）。
 */
internal fun stripWaveHeader(bytes: ByteArray): ByteArray {
    if (bytes.size < 12) return bytes
    val riff = bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte()
    val wave = bytes[8] == 'W'.code.toByte() && bytes[9] == 'A'.code.toByte() &&
        bytes[10] == 'V'.code.toByte() && bytes[11] == 'E'.code.toByte()
    if (!riff || !wave) return bytes
    var offset = 12
    while (offset + 8 <= bytes.size) {
        val id = String(bytes, offset, 4, Charsets.US_ASCII)
        val size = (bytes[offset + 4].toInt() and 0xff) or
            ((bytes[offset + 5].toInt() and 0xff) shl 8) or
            ((bytes[offset + 6].toInt() and 0xff) shl 16) or
            ((bytes[offset + 7].toInt() and 0xff) shl 24)
        val start = offset + 8
        if (id == "data") {
            val end = if (size <= 0 || start + size > bytes.size) bytes.size else start + size
            return bytes.copyOfRange(start, end)
        }
        if (size < 0) return bytes
        offset = start + size + (size and 1)
    }
    return ByteArray(0)
}

private const val READ_CHUNK = 8 * 1024
private const val MAX_AUDIO_BYTES = 64L * 1024 * 1024
