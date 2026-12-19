package io.gatta.core.agent.pc

import io.gatta.core.agent.model.AgentHttpClient
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * 下载电脑端安装程序（GattaCore-PCAgent-Setup.exe）。
 *
 * **解决什么**：以前是在 App 内把 6 个脚本导出到 Download/pc-agent/，用户还得自己搬文件。
 * 现在改为直接下载仓库上的独立安装程序，拷到电脑双击按向导安装即可，不再分发散装脚本。
 *
 * **进度**：按 Content-Length 计算百分比，通过 [onProgress] 回调（0..100）通知；
 * 下载中先写 .part 文件，完成后再替换正式文件。
 */
internal object PcAgentDeployer {

    private const val DOWNLOAD_URL =
        "https://raw.githubusercontent.com/quw11113-star/GattaCore/main/pc-agent/GattaCore-PCAgent-Setup.exe"
    private const val DEST_DIR = "/storage/emulated/0/Download"
    const val DEST_NAME = "GattaCore-PCAgent-Setup.exe"

    sealed interface Result {
        data class Ok(val path: String, val bytes: Long) : Result
        data class Failure(val message: String) : Result
    }

    suspend fun download(onProgress: (Int) -> Unit = {}): Result = withContext(Dispatchers.IO) {
        val dest = File(DEST_DIR, DEST_NAME)
        val part = File(DEST_DIR, DEST_NAME + ".part")
        try {
            val parent = dest.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                return@withContext Result.Failure("无法创建目录 $DEST_DIR，请检查存储权限")
            }
            val request = Request.Builder()
                .url(DOWNLOAD_URL)
                .header("User-Agent", "GattaCore-PCAgent-Downloader")
                .build()
            AgentHttpClient.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.Failure("下载失败：HTTP ${response.code}")
                }
                val body = response.body
                val total = body.contentLength()
                var downloaded = 0L
                var lastPct = -1
                body.byteStream().use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            downloaded += n
                            if (total > 0) {
                                val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                    }
                }
                if (dest.exists()) dest.delete()
                if (!part.renameTo(dest)) {
                    part.delete()
                    return@withContext Result.Failure("下载完成但无法保存到 $DEST_DIR")
                }
                onProgress(100)
                Result.Ok(dest.absolutePath, downloaded)
            }
        } catch (cancelled: CancellationException) {
            part.delete()
            throw cancelled
        } catch (error: Exception) {
            part.delete()
            Result.Failure("下载失败：${error.javaClass.simpleName}: ${error.message ?: ""}")
        }
    }
}
