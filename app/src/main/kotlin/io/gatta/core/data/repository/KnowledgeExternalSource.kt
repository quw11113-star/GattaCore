package io.gatta.core.data.repository

import android.content.Context
import java.io.File

/**
 * 知识库的外部目录通道。
 *
 * 现在的知识库和 AI 总线都还在应用外部，所以必须能挂一个
 * 应用之外的目录进来一起读：
 *
 * - 应用私有目录：`files/knowledge/`（内置 + 上传 + AI 写入）
 * - 外部目录：任意可读路径，例如 `/storage/emulated/0/GattaCore/KB`
 *
 * 只存路径字符串，不复制、不改外部内容。外部目录里的文档按同一套
 * frontmatter 解析，和内置文档一起出现在分类列表里。
 *
 * 用路径而不是 SAF tree URI：本应用通常持有「所有文件访问」权限，
 * 直接 File 访问更简单，也能让 AI 用终端工具直接操作同一批文件。
 */
internal object KnowledgeExternalSource {

    private const val PREFS_NAME = "gatta_knowledge_external"
    private const val KEY_PATH = "external_path"

    @Volatile
    private var cachedPath: String? = null

    fun load(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        cachedPath = prefs.getString(KEY_PATH, null)?.takeIf { it.isNotBlank() }
    }

    fun path(context: Context? = null): String? = cachedPath

    fun setPath(context: Context, path: String?) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val normalized = path?.trim()?.takeIf { it.isNotBlank() }
        prefs.edit().apply {
            if (normalized == null) remove(KEY_PATH) else putString(KEY_PATH, normalized)
        }.apply()
        cachedPath = normalized
    }

    /** 当前外部目录是否真实可读。 */
    fun rootDir(): File? {
        val path = cachedPath ?: return null
        val dir = File(path)
        return if (dir.isDirectory && dir.canRead()) dir else null
    }

    /** 给前端用的状态描述。 */
    fun statusText(): String {
        val path = cachedPath ?: return "未设置外部目录"
        val dir = rootDir()
        return when {
            dir == null -> "外部目录不可读：$path"
            else -> "外部目录：$path"
        }
    }
}
