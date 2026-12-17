package io.gatta.core.core

import android.content.Context
import android.os.Build
import android.os.Environment
import io.gatta.core.agent.device.BoundedRootCommandExecutor
import io.gatta.core.agent.device.RootAccess
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 扩展目录的读取权限来源。
 *
 * **为什么要分级**：`/storage/emulated/0` 是 FUSE 挂载点，App 普通身份读不到
 * 其他 App 创建的文件（2026-11-11 实测 `Permission denied`）。
 * 但共享目录对用户最方便，所以按可用性从高到低逐级降级：
 *
 * 1. [MANAGE_EXTERNAL_STORAGE] —— 用户开了「所有文件访问权限」时直接读
 * 2. [SHIZUKU] —— 预留，接入 Shizuku 后可用
 * 3. [ROOT] —— 用 `su -c` 读
 * 4. [DENIED] —— 都不行，明确告知用户
 *
 * 私有目录不在此列——它永远可用，不需要任何权限。
 */
internal enum class ExtensionAccess {
    MANAGE_EXTERNAL_STORAGE,
    SHIZUKU,
    ROOT,
    DENIED,
}

internal data class ExtensionAccessReport(
    val access: ExtensionAccess,
    /** 给用户看的可操作提示；可用时为 null。 */
    val hint: String?,
)

/**
 * 统一读取共享目录里扩展文件的入口。
 *
 * **设计边界**：
 * - 只读，不写。写扩展不是这个类的职责。
 * - 只读固定文件名（manifest.json / skill.md）和目录列表，不读任意路径。
 * - root 路径走 [BoundedRootCommandExecutor]，命令在内部固定构造，不接收模型输入。
 * - Shizuku 只留接口，未接入时返回 null，调用方按 ROOT 继续降级。
 */
internal class ExtensionFileReader(
    private val context: Context,
    /** Shizuku 读取实现。未接入时返回 null。 */
    private val shizukuReader: ((String) -> String?)? = null,
) {
    /** 探测当前可用的最高级别读取方式。 */
    fun probe(): ExtensionAccessReport {
        if (hasManageExternalStorage()) {
            return ExtensionAccessReport(ExtensionAccess.MANAGE_EXTERNAL_STORAGE, null)
        }
        if (shizukuReader != null && shizukuAvailable()) {
            return ExtensionAccessReport(ExtensionAccess.SHIZUKU, null)
        }
        if (rootAvailable()) {
            return ExtensionAccessReport(ExtensionAccess.ROOT, null)
        }
        return ExtensionAccessReport(
            ExtensionAccess.DENIED,
            "读不到共享扩展目录。请在系统设置里给 Gatta Core 开「所有文件访问权限」，" +
                "或者授予 Root。也可以直接使用私有目录（不需要任何权限）。",
        )
    }

    /** 列出目录下的子目录名。读不到返回空列表。 */
    fun listDirectories(root: File): List<String> {
        listDirectoriesWith(root)?.let { return it }
        return when (probe().access) {
            ExtensionAccess.MANAGE_EXTERNAL_STORAGE -> root.listFiles()
                ?.filter { it.isDirectory }?.map { it.name } ?: emptyList()
            ExtensionAccess.SHIZUKU -> shizukuList(root.absolutePath) ?: emptyList()
            ExtensionAccess.ROOT -> rootList(root.absolutePath) ?: emptyList()
            ExtensionAccess.DENIED -> emptyList()
        }
    }

    /** 读文本文件。读不到返回 null。 */
    suspend fun readText(file: File): String? {
        file.takeIf { it.isFile }?.let { direct ->
            if (direct.canRead()) {
                runCatching { direct.readText(Charsets.UTF_8) }.getOrNull()?.let { return it }
            }
        }
        return when (probe().access) {
            ExtensionAccess.MANAGE_EXTERNAL_STORAGE ->
                runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            ExtensionAccess.SHIZUKU -> shizukuReader?.invoke(file.absolutePath)
            ExtensionAccess.ROOT -> rootReadText(file.absolutePath)
            ExtensionAccess.DENIED -> null
        }
    }

    /** 文件是否存在（大小用于上限校验）。读不到返回 null。 */
    fun lengthOf(file: File): Long? {
        file.takeIf { it.isFile }?.let { if (it.canRead()) return it.length() }
        return when (probe().access) {
            ExtensionAccess.MANAGE_EXTERNAL_STORAGE -> file.takeIf { it.isFile }?.length()
            ExtensionAccess.SHIZUKU -> null
            ExtensionAccess.ROOT -> rootLength(file.absolutePath)
            ExtensionAccess.DENIED -> null
        }
    }

    // ---- 私有实现的旁路：私有目录永远是普通 File 访问，不走降级 ----

    private fun listDirectoriesWith(root: File): List<String>? {
        if (!root.isDirectory || !root.canRead()) return null
        return root.listFiles()?.filter { it.isDirectory }?.map { it.name }
    }

    private fun hasManageExternalStorage(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
        return Environment.isExternalStorageManager()
    }

    private fun shizukuAvailable(): Boolean = false

    private fun rootAvailable(): Boolean = runCatching { RootAccess.isGranted }.getOrDefault(false)

    private fun rootReadText(path: String): String? {
        val command = "cat ${shellQuote(path)}"
        return runCatching {
            BoundedRootCommandExecutor(AndroidAgentLogger).use { executor ->
                val result = executor.execute(command, timeoutMillis = 10_000L, maxOutputBytes = 256 * 1024)
                if (result.ok) result.stdout else null
            }
        }.getOrNull()
    }

    private fun rootLength(path: String): Long? {
        val command = "stat -c %s ${shellQuote(path)}"
        return runCatching {
            BoundedRootCommandExecutor(AndroidAgentLogger).use { executor ->
                val result = executor.execute(command, timeoutMillis = 5_000L, maxOutputBytes = 1024)
                if (result.ok) result.stdout.trim().toLongOrNull() else null
            }
        }.getOrNull()
    }

    private fun rootList(dirPath: String): List<String>? {
        val command = "ls -1 ${shellQuote(dirPath)}"
        return runCatching {
            BoundedRootCommandExecutor(AndroidAgentLogger).use { executor ->
                val result = executor.execute(command, timeoutMillis = 8_000L, maxOutputBytes = 64 * 1024)
                if (!result.ok) null
                else result.stdout.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            }
        }.getOrNull()
    }

    private fun shizukuList(dirPath: String): List<String>? = null

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
