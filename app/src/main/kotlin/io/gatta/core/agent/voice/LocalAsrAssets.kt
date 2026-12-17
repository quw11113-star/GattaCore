package io.gatta.core.agent.voice

import android.content.Context
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.CRC32
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

internal data class LocalAsrAssetSpec(
    val id: String,
    val archiveUrl: String,
    val vadUrl: String,
    val modelFileName: String,
)

/** Pluggable source catalog: replace/add providers here without coupling Worker to a vendor model. */
internal interface LocalAsrModelProvider {
    val spec: LocalAsrAssetSpec
}

internal object SenseVoiceSmallInt8Provider : LocalAsrModelProvider {
    override val spec = LocalAsrAssetSpec(
        id = "sensevoice-small-int8-v1",
        archiveUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2",
        vadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.int8.onnx",
        modelFileName = "model.int8.onnx",
    )
}

internal data class LocalAsrAssets(val directory: File, val model: File, val tokens: File, val vad: File)
internal data class LocalAsrDownloadProgress(val phase: String, val received: Long, val total: Long) {
    val fraction: Float? get() = if (total > 0L) (received.toDouble() / total).toFloat().coerceIn(0f, 1f) else null
}

internal object LocalAsrAssetStore {
    private const val MAX_ARCHIVE_BYTES = 512L * 1024 * 1024
    private const val MAX_FILE_BYTES = 512L * 1024 * 1024
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 60_000

    fun ensure(
        context: Context,
        provider: LocalAsrModelProvider = SenseVoiceSmallInt8Provider,
        onProgress: (LocalAsrDownloadProgress) -> Unit = {},
    ): LocalAsrAssets {
        val root = File(context.filesDir, "asr-models/${provider.spec.id}")
        val model = File(root, provider.spec.modelFileName)
        val tokens = File(root, "tokens.txt")
        val vad = File(root, "silero_vad.int8.onnx")
        if (!model.isFile || model.length() < 8L * 1024 * 1024 || !tokens.isFile || tokens.length() < 1024 || !vad.isFile || vad.length() < 50_000) {
            root.mkdirs()
            if (!model.isFile || model.length() < 8L * 1024 * 1024 || !tokens.isFile || tokens.length() < 1024) {
                downloadAndExtract(provider.spec.archiveUrl, File(root, "sensevoice.tar.bz2.part"), root, provider.spec.modelFileName, onProgress)
            }
            if (!vad.isFile || vad.length() < 50_000) {
                download(provider.spec.vadUrl, File(root, "silero_vad.int8.onnx.part"), vad, onProgress, "vad")
            }
        }
        check(model.isFile && model.length() >= 8L * 1024 * 1024 && tokens.isFile && tokens.length() > 1024 && vad.isFile && vad.length() > 50_000) {
            "ASR_ASSET_VALIDATION_FAILED"
        }
        return LocalAsrAssets(root, model, tokens, vad)
    }

    private fun downloadAndExtract(
        url: String,
        archivePart: File,
        root: File,
        modelFileName: String,
        onProgress: (LocalAsrDownloadProgress) -> Unit,
    ) {
        download(url, archivePart, archivePart, onProgress, "sensevoice")
        onProgress(LocalAsrDownloadProgress("extracting", archivePart.length(), archivePart.length()))
        val staging = File(root, ".stage-${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(archivePart.inputStream()))).use { tar ->
                var entry = tar.nextEntry
                var extracted = 0L
                while (entry != null) {
                    val name = entry.name.replace('\\', '/')
                    require(!entry.isSymbolicLink && !entry.isLink && !name.startsWith('/') && name.split('/').none { it == ".." }) { "ASR_ARCHIVE_UNSAFE" }
                    val leaf = name.substringAfterLast('/')
                    if (!entry.isDirectory && leaf in setOf(modelFileName, "tokens.txt")) {
                        require(entry.size in 1..MAX_FILE_BYTES) { "ASR_ASSET_SIZE_INVALID" }
                        val target = File(staging, leaf)
                        FileOutputStream(target).use { out ->
                            val buf = ByteArray(64 * 1024)
                            var count: Int
                            var written = 0L
                            while (tar.read(buf).also { count = it } >= 0) {
                                if (count == 0) continue
                                written += count
                                require(written <= MAX_FILE_BYTES) { "ASR_ASSET_TOO_LARGE" }
                                out.write(buf, 0, count)
                            }
                            require(written == entry.size) { "ASR_ASSET_TRUNCATED" }
                            extracted += written
                        }
                    }
                    entry = tar.nextEntry
                }
                require(File(staging, modelFileName).length() >= 8L * 1024 * 1024 && File(staging, "tokens.txt").length() > 1024 && extracted <= MAX_ARCHIVE_BYTES) { "ASR_ASSET_MISSING" }
            }
            for (leaf in listOf(modelFileName, "tokens.txt")) {
                val target = File(root, leaf)
                val part = File(root, "$leaf.part")
                staging.resolve(leaf).copyTo(part, overwrite = true)
                check(part.renameTo(target)) { "ASR_ASSET_COMMIT_FAILED" }
            }
        } finally {
            staging.deleteRecursively()
            archivePart.delete()
        }
    }

    private fun download(
        url: String,
        part: File,
        destination: File,
        onProgress: (LocalAsrDownloadProgress) -> Unit,
        phase: String,
    ) {
        part.parentFile?.mkdirs()
        var lastError: Throwable? = null
        for (attempt in 0..2) {
            var connection: HttpURLConnection? = null
            try {
                var offset = if (part.isFile) part.length() else 0L
                if (offset > MAX_FILE_BYTES) { part.delete(); offset = 0L }
                connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "GattaCore-ASR/1")
                    if (offset > 0L) setRequestProperty("Range", "bytes=$offset-")
                }
                val code = connection.responseCode
                check(code == 200 || code == 206) { "ASR_DOWNLOAD_HTTP_$code" }
                val append = code == 206 && offset > 0L
                if (!append) offset = 0L
                val totalLength = if (append) {
                    Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)
                        .find(connection.getHeaderField("Content-Range").orEmpty())?.groupValues?.get(1)?.toLongOrNull()
                        ?: throw java.io.IOException("ASR_DOWNLOAD_CONTENT_RANGE_INVALID")
                } else connection.contentLengthLong
                require(totalLength in 1..MAX_FILE_BYTES) { "ASR_DOWNLOAD_SIZE_INVALID" }
                connection.inputStream.use { input ->
                    FileOutputStream(part, append).use { output ->
                        val buffer = ByteArray(128 * 1024)
                        var received = offset
                        onProgress(LocalAsrDownloadProgress(phase, received, totalLength))
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            received += n
                            require(received <= totalLength && received <= MAX_FILE_BYTES) { "ASR_DOWNLOAD_TOO_LARGE" }
                            output.write(buffer, 0, n)
                            onProgress(LocalAsrDownloadProgress(phase, received, totalLength))
                        }
                        output.fd.sync()
                        require(received == totalLength) { "ASR_DOWNLOAD_TRUNCATED" }
                    }
                }
                if (part.absoluteFile != destination.absoluteFile) {
                    destination.delete()
                    check(part.renameTo(destination)) { "ASR_DOWNLOAD_COMMIT_FAILED" }
                }
                return
            } catch (error: Throwable) {
                lastError = error
                if (error.message?.startsWith("ASR_DOWNLOAD_HTTP_") == true || error.message?.startsWith("ASR_DOWNLOAD_SIZE_") == true || error.message?.startsWith("ASR_DOWNLOAD_TOO_LARGE") == true) part.delete()
                if (attempt < 2) Thread.sleep(750L * (attempt + 1))
            } finally {
                connection?.disconnect()
            }
        }
        throw java.io.IOException("ASR_DOWNLOAD_FAILED_${lastError?.javaClass?.simpleName ?: "IO"}", lastError)
    }
}