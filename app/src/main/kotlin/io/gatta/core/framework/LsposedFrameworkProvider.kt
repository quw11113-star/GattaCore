package io.gatta.core.framework

import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import io.gatta.core.probe.ProbeRuntime
import io.gatta.core.probe.ProbeTargets
import java.io.File

/**
 * LSPosed 模块查看。
 *
 * **只读，且是有意为之。** LSPosed 的模块开关与作用域保存在 lspd 常驻打开的
 * `modules_config.db`（WAL 模式）里。外部直接写这个库，lspd 内存里的状态不会跟着变，
 * 还可能和它自己的写入冲突。所以这里：
 *
 * 1. 用 Root 把 `db` 和 `db-wal` 读成 base64，在本应用缓存里还原成一份副本；
 * 2. 只在副本上查询，原库一个字节都不碰；
 * 3. 要改开关或作用域，跳转到 LSPosed 官方管理器。
 *
 * 不复制 `-shm`：它只是 WAL 的内存索引，SQLite 打开副本时会按 WAL 重建。
 * 两个文件不是在同一瞬间读出的，lspd 恰好在中间做 checkpoint 时副本可能读不到
 * 最新几条改动；这只影响显示，重新扫描即可。
 */
internal object LsposedFrameworkProvider : FrameworkProvider {

    override val id: String = "lsposed"
    override val displayName: String = "LSPosed"

    private const val CONFIG_DIR = "/data/adb/lspd/config"
    private const val MANAGER_PACKAGE = "org.lsposed.manager"
    private const val DB_NAME = "modules_config.db"
    private const val WAL_NAME = "modules_config.db-wal"

    /** 单个文件的上限。两份 base64 合计须低于执行器 2 MiB 的输出上限。 */
    private const val MAX_FILE_BYTES = 700 * 1024

    private val SCAN_SCRIPT = buildString {
        appendLine("for d in /data/adb/modules/*lsposed*/; do")
        appendLine("  [ -f \"\$d/module.prop\" ] && { echo \"@@MODULEDIR \${d%/}\"; cat \"\$d/module.prop\"; echo; break; }")
        appendLine("done")
        appendLine("echo \"@@DAEMON \$(pidof lspd 2>/dev/null)\"")
        appendLine("echo \"@@MANAGER \$(cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $MANAGER_PACKAGE 2>/dev/null | tail -n 1)\"")
        appendLine("for n in $DB_NAME $WAL_NAME; do")
        appendLine("  f=$CONFIG_DIR/\$n")
        appendLine("  [ -f \"\$f\" ] || continue")
        appendLine("  s=\$(wc -c < \"\$f\")")
        appendLine("  if [ \"\$s\" -gt $MAX_FILE_BYTES ]; then echo \"@@TOOBIG \$n \$s\"; continue; fi")
        appendLine("  echo \"@@FILE \$n \$s\"")
        appendLine("  base64 -w 0 \"\$f\"; echo")
        appendLine("done")
        appendLine("echo \"@@END\"")
    }

    /** 上次扫描解析出的管理器组件，供跳转复用。 */
    @Volatile
    private var managerComponent: String? = null

    // ── 扫描 ──────────────────────────────────────────────

    override fun scan(context: Context): FrameworkSnapshot {
        val result = ProbeRuntime.run(
            target = ProbeTargets.lsposedSnapshot,
            args = { mapOf("超时" to 20_000L) },
        ) {
            FrameworkRootShell.run(SCAN_SCRIPT, timeoutMillis = 20_000L, maxOutputBytes = 2 * 1024 * 1024)
        }
        if (!result.ok) {
            return empty(error = FrameworkRootShell.describeFailure(result))
        }

        val props = LinkedHashMap<String, String>()
        var moduleDirFound = false
        var inProps = false
        var daemonPid = ""
        var manager = ""
        val sizes = HashMap<String, Int>()
        val payloads = HashMap<String, String>()
        val tooBig = mutableListOf<String>()
        var pendingFile: String? = null
        var complete = false

        result.stdout.lineSequence().forEach { line ->
            val waiting = pendingFile
            when {
                waiting != null -> {
                    payloads[waiting] = line.trim()
                    pendingFile = null
                }
                line.startsWith("@@MODULEDIR ") -> { moduleDirFound = true; inProps = true }
                line.startsWith("@@DAEMON") -> { inProps = false; daemonPid = line.removePrefix("@@DAEMON").trim() }
                line.startsWith("@@MANAGER") -> manager = line.removePrefix("@@MANAGER").trim()
                line.startsWith("@@TOOBIG ") -> tooBig += line.removePrefix("@@TOOBIG ").trim()
                line.startsWith("@@FILE ") -> {
                    val parts = line.removePrefix("@@FILE ").trim().split(' ')
                    val name = parts.getOrNull(0)
                    val size = parts.getOrNull(1)?.toIntOrNull()
                    if (name != null && size != null) {
                        sizes[name] = size
                        pendingFile = name
                    }
                }
                line == "@@END" -> complete = true
                inProps -> {
                    val eq = line.indexOf('=')
                    if (eq > 0) props.putIfAbsent(line.substring(0, eq).trim(), line.substring(eq + 1).trim())
                }
            }
        }

        managerComponent = manager.takeIf { it.startsWith("$MANAGER_PACKAGE/") }
        val base = FrameworkSnapshot(
            providerId = id,
            displayName = displayName,
            installed = moduleDirFound,
            running = daemonPid.isNotBlank(),
            version = props["version"].orEmpty(),
            modules = emptyList(),
            readOnlyReason = "LSPosed 的开关与作用域保存在 lspd 正在使用的数据库里，" +
                "从外部改写不会同步到 lspd，还可能损坏数据。这里只读取副本，修改请在 LSPosed 管理器中进行。",
            externalManagerLabel = if (managerComponent != null) "打开 LSPosed 管理器" else null,
        )

        if (!moduleDirFound) return base
        if (!complete || result.truncated) return base.copy(error = "读取没有正常结束，请重新扫描")
        if (tooBig.isNotEmpty()) return base.copy(error = "LSPosed 数据库过大，暂不读取：${tooBig.joinToString()}")

        val db = decode(payloads[DB_NAME], sizes[DB_NAME])
            ?: return base.copy(error = "未能读取 $DB_NAME")
        // WAL 不存在或为空都合法（刚 checkpoint 过）。
        val wal = if (WAL_NAME in sizes) decode(payloads[WAL_NAME], sizes[WAL_NAME]) else ByteArray(0)
        if (wal == null) return base.copy(error = "未能完整读取 $WAL_NAME")

        return runCatching { base.copy(modules = readModules(context, db, wal)) }
            .getOrElse { base.copy(error = "解析 LSPosed 数据库失败：${it.message}") }
    }

    /** base64 解码并核对字节数；不一致说明传输被截断，宁可报错也不用残缺数据。 */
    private fun decode(payload: String?, expectedSize: Int?): ByteArray? {
        if (payload == null || expectedSize == null) return null
        if (expectedSize == 0) return ByteArray(0)
        val bytes = runCatching { Base64.decode(payload, Base64.DEFAULT) }.getOrNull() ?: return null
        return bytes.takeIf { it.size == expectedSize }
    }

    private fun readModules(context: Context, db: ByteArray, wal: ByteArray): List<FrameworkModule> {
        val dir = File(context.cacheDir, "lspd-snapshot").apply { mkdirs() }
        val dbFile = File(dir, DB_NAME)
        // 旧的 -shm/-journal 对应的是上一次的 WAL，留着会让 SQLite 读错帧。
        listOf("$DB_NAME-shm", "$DB_NAME-journal", WAL_NAME).forEach { File(dir, it).delete() }
        dbFile.writeBytes(db)
        if (wal.isNotEmpty()) File(dir, WAL_NAME).writeBytes(wal)

        val userId = android.os.Process.myUid() / 100_000
        val rows = mutableListOf<Triple<String, String, Boolean>>()
        val scopes = HashMap<String, MutableList<String>>()

        // 以读写方式打开的是副本：只读模式无法重建 -shm，会看不到 WAL 里的最新数据。
        SQLiteDatabase.openDatabase(
            dbFile.path, null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        ).use { database ->
            database.rawQuery(
                "SELECT m.module_pkg_name, m.apk_path, COALESCE(s.enabled, 0) " +
                    "FROM modules m LEFT JOIN modules_state s " +
                    "ON s.module_pkg_name = m.module_pkg_name AND s.user_id = ?",
                arrayOf(userId.toString()),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    rows += Triple(
                        cursor.getString(0).orEmpty(),
                        cursor.getString(1).orEmpty(),
                        cursor.getInt(2) == 1,
                    )
                }
            }
            database.rawQuery(
                "SELECT module_pkg_name, app_pkg_name FROM scope WHERE user_id = ?",
                arrayOf(userId.toString()),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val list = scopes.getOrPut(cursor.getString(0).orEmpty()) { mutableListOf() }
                    list.add(cursor.getString(1).orEmpty())
                }
            }
        }

        val pm = context.packageManager
        return rows.filter { it.first.isNotBlank() }.map { (pkg, apkPath, enabled) ->
            val label = readApkLabel(pm, apkPath)
            FrameworkModule(
                id = pkg,
                name = label.name ?: pkg,
                version = label.version.orEmpty(),
                author = "",
                description = label.description.orEmpty(),
                enabled = enabled,
                flags = if (pkg == context.packageName) setOf(ModuleFlag.CRITICAL) else emptySet(),
                actions = emptyList(),
                scope = scopes[pkg].orEmpty().sorted().map { scopeLabel(it) },
            )
        }.sortedBy { it.name.lowercase() }
    }

    private data class ApkLabel(val name: String?, val version: String?, val description: String?)

    /**
     * 直接从 APK 文件读名称和版本。
     *
     * 本应用没有 QUERY_ALL_PACKAGES，按包名查询其他应用会被系统当作不存在；
     * 读 APK 文件不受包可见性限制。读不到时退回包名，不影响列表。
     */
    private fun readApkLabel(pm: PackageManager, apkPath: String): ApkLabel = runCatching {
        if (apkPath.isBlank()) return@runCatching ApkLabel(null, null, null)
        val info = pm.getPackageArchiveInfo(
            apkPath,
            PackageManager.PackageInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
        ) ?: return@runCatching ApkLabel(null, null, null)
        val app = info.applicationInfo
        if (app != null) {
            app.sourceDir = apkPath
            app.publicSourceDir = apkPath
        }
        ApkLabel(
            name = app?.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() },
            version = info.versionName,
            description = app?.metaData?.getString("xposeddescription"),
        )
    }.getOrDefault(ApkLabel(null, null, null))

    private fun scopeLabel(pkg: String): String = if (pkg == "system") "系统框架（system）" else pkg

    private fun empty(error: String?): FrameworkSnapshot = FrameworkSnapshot(
        providerId = id, displayName = displayName,
        installed = false, running = false, version = "",
        modules = emptyList(), error = error,
    )

    // ── 操作 ──────────────────────────────────────────────

    override fun perform(context: Context, moduleId: String, action: ModuleAction): FrameworkActionOutcome =
        FrameworkActionOutcome(false, "LSPosed 模块请在 LSPosed 管理器中修改")

    override fun openExternalManager(context: Context): FrameworkActionOutcome {
        val component = managerComponent
            ?: return FrameworkActionOutcome(false, "没有找到 LSPosed 管理器，请先重新扫描")
        val result = FrameworkRootShell.run("am start -n ${FrameworkRootShell.quote(component)}")
        val output = result.stdout + result.stderr
        return when {
            !result.ok -> FrameworkActionOutcome(false, FrameworkRootShell.describeFailure(result))
            "Error" in output -> FrameworkActionOutcome(false, "启动失败：${output.trim().take(160)}")
            else -> FrameworkActionOutcome(true, "已打开 LSPosed 管理器", verified = "Starting" in output)
        }
    }
}
