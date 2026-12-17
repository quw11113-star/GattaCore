package io.gatta.core.framework

import android.content.Context
import io.gatta.core.probe.ProbeRuntime
import io.gatta.core.probe.ProbeTargets

/**
 * Magisk 模块管理。
 *
 * Magisk 的模块开关本质上是目录里的标记文件，这也是官方管理器的做法：
 * - `disable` 存在 = 停用
 * - `remove` 存在 = 下次开机删除整个模块目录
 * - `update` 存在 / `modules_update/<id>` 存在 = 有待生效的更新或安装
 *
 * 所以这里的每个操作都只增删标记文件，**不动模块本身的任何文件**：
 * 全部可撤销，且都在下次重启后生效。
 */
internal object MagiskFrameworkProvider : FrameworkProvider {

    override val id: String = "magisk"
    override val displayName: String = "Magisk"

    private const val MODULES_DIR = "/data/adb/modules"
    private const val UPDATE_DIR = "/data/adb/modules_update"

    /** Magisk 接受的模块 id 字符集。不符合的目录照常展示，但不提供任何操作。 */
    private val MODULE_ID = Regex("^[a-zA-Z][a-zA-Z0-9._-]+$")

    /**
     * 停用或删除后可能无法开机、丢失 Root、或让本应用失效的模块。
     * 只影响确认流程（需要再点一次），不禁止操作。
     */
    private val CRITICAL_IDS = setOf(
        "zygisksu",
        "zygisk_lsposed",
        "gatta-core",
        "RescueBrick",
    )

    private val SCAN_SCRIPT = buildString {
        appendLine("echo \"@@MAGISK \$(magisk -v 2>/dev/null)|\$(magisk -V 2>/dev/null)|\$(pidof magiskd 2>/dev/null)\"")
        appendLine("for d in $MODULES_DIR/*/; do")
        appendLine("  [ -f \"\$d/module.prop\" ] || continue")
        appendLine("  id=\${d%/}; id=\${id##*/}")
        appendLine("  echo \"@@MODULE \$id\"")
        appendLine("  cat \"\$d/module.prop\"; echo")
        appendLine("  f=\"\"")
        appendLine("  [ -e \"\$d/disable\" ] && f=\"\$f disable\"")
        appendLine("  [ -e \"\$d/remove\" ] && f=\"\$f remove\"")
        appendLine("  [ -e \"\$d/update\" ] && f=\"\$f update\"")
        appendLine("  [ -e \"\$d/skip_mount\" ] && f=\"\$f skip_mount\"")
        appendLine("  [ -d \"\$d/webroot\" ] && f=\"\$f webroot\"")
        appendLine("  [ -f \"\$d/action.sh\" ] && f=\"\$f action\"")
        appendLine("  [ -d \"\$d/zygisk\" ] && f=\"\$f zygisk\"")
        appendLine("  echo \"@@FLAGS\$f\"")
        appendLine("done")
        appendLine("for d in $UPDATE_DIR/*/; do")
        appendLine("  [ -f \"\$d/module.prop\" ] || continue")
        appendLine("  id=\${d%/}; id=\${id##*/}")
        appendLine("  echo \"@@UPDATE \$id\"")
        appendLine("done")
        appendLine("echo \"@@END\"")
    }

    // ── 扫描 ──────────────────────────────────────────────

    private data class RawModule(
        val dirName: String,
        val props: Map<String, String>,
        val flags: Set<String>,
    )

    private data class RawScan(
        val version: String,
        val versionCode: String,
        val daemonPid: String,
        val modules: List<RawModule>,
        val pendingUpdates: Set<String>,
        val complete: Boolean,
    )

    private fun parse(output: String): RawScan {
        var version = ""
        var versionCode = ""
        var daemonPid = ""
        val modules = mutableListOf<RawModule>()
        val updates = mutableSetOf<String>()
        var complete = false

        var currentId: String? = null
        var props = LinkedHashMap<String, String>()

        output.lineSequence().forEach { line ->
            when {
                line.startsWith("@@MAGISK ") -> {
                    val parts = line.removePrefix("@@MAGISK ").split('|')
                    version = parts.getOrElse(0) { "" }.trim()
                    versionCode = parts.getOrElse(1) { "" }.trim()
                    daemonPid = parts.getOrElse(2) { "" }.trim()
                }
                line.startsWith("@@MODULE ") -> {
                    currentId = line.removePrefix("@@MODULE ").trim()
                    props = LinkedHashMap()
                }
                line.startsWith("@@FLAGS") -> {
                    val id = currentId
                    if (id != null) {
                        val flags = line.removePrefix("@@FLAGS").trim()
                            .split(' ').filter { it.isNotBlank() }.toSet()
                        modules += RawModule(id, props, flags)
                    }
                    currentId = null
                }
                line.startsWith("@@UPDATE ") -> updates += line.removePrefix("@@UPDATE ").trim()
                line == "@@END" -> complete = true
                currentId != null -> {
                    val eq = line.indexOf('=')
                    if (eq > 0) {
                        // 同一个键出现多次时保留第一次。
                        props.putIfAbsent(line.substring(0, eq).trim(), line.substring(eq + 1).trim())
                    }
                }
            }
        }
        return RawScan(version, versionCode, daemonPid, modules, updates, complete)
    }

    private fun toModule(raw: RawModule, pendingUpdates: Set<String>): FrameworkModule {
        val id = raw.dirName
        val disabled = "disable" in raw.flags
        val removePending = "remove" in raw.flags
        val updatePending = "update" in raw.flags || id in pendingUpdates
        val valid = MODULE_ID.matches(id)

        val flags = buildSet {
            if (removePending) add(ModuleFlag.REMOVE_PENDING)
            if (updatePending) add(ModuleFlag.UPDATE_PENDING)
            if ("skip_mount" in raw.flags) add(ModuleFlag.SKIP_MOUNT)
            if ("webroot" in raw.flags) add(ModuleFlag.WEB_UI)
            if ("action" in raw.flags) add(ModuleFlag.HAS_ACTION)
            if ("zygisk" in raw.flags) add(ModuleFlag.ZYGISK)
            if (id in CRITICAL_IDS) add(ModuleFlag.CRITICAL)
        }
        val actions = when {
            !valid -> emptyList()
            removePending -> listOf(ModuleAction.UNDO_REMOVE)
            disabled -> listOf(ModuleAction.ENABLE, ModuleAction.MARK_REMOVE)
            else -> listOf(ModuleAction.DISABLE, ModuleAction.MARK_REMOVE)
        }
        return FrameworkModule(
            id = id,
            name = raw.props["name"].orEmpty().ifBlank { id },
            version = raw.props["version"].orEmpty(),
            author = raw.props["author"].orEmpty(),
            description = raw.props["description"].orEmpty(),
            enabled = !disabled,
            flags = flags,
            actions = actions,
        )
    }

    /** 只在 modules_update 里、还没装进 modules 的新模块：只展示，不能操作。 */
    private fun installPending(id: String): FrameworkModule = FrameworkModule(
        id = id,
        name = id,
        version = "",
        author = "",
        description = "新安装的模块，重启后生效",
        enabled = false,
        flags = setOf(ModuleFlag.INSTALL_PENDING),
        actions = emptyList(),
    )

    private fun scanRaw(): Pair<RawScan?, String?> {
        val result = ProbeRuntime.run(
            target = ProbeTargets.magiskScan,
            args = { mapOf("超时" to 15_000L) },
        ) {
            FrameworkRootShell.run(SCAN_SCRIPT, timeoutMillis = 15_000L)
        }
        if (!result.ok) return null to FrameworkRootShell.describeFailure(result)
        val raw = parse(result.stdout)
        return when {
            result.truncated -> raw to "输出被截断，列表可能不完整"
            !raw.complete -> raw to "扫描没有正常结束，列表可能不完整"
            else -> raw to null
        }
    }

    override fun scan(context: Context): FrameworkSnapshot {
        val (raw, problem) = scanRaw()
        if (raw == null) {
            return FrameworkSnapshot(
                providerId = id, displayName = displayName,
                installed = false, running = false, version = "",
                modules = emptyList(), error = problem,
            )
        }
        val installedIds = raw.modules.map { it.dirName }.toSet()
        val modules = raw.modules.map { toModule(it, raw.pendingUpdates) } +
            raw.pendingUpdates.filter { it !in installedIds }.sorted().map(::installPending)

        val versionText = when {
            raw.version.isBlank() -> ""
            raw.versionCode.isBlank() -> raw.version
            else -> "${raw.version.substringBefore(':')} (${raw.versionCode})"
        }
        return FrameworkSnapshot(
            providerId = id,
            displayName = displayName,
            installed = raw.version.isNotBlank() || modules.isNotEmpty(),
            running = raw.daemonPid.isNotBlank(),
            version = versionText,
            modules = modules.sortedBy { it.name.lowercase() },
            error = problem,
        )
    }

    // ── 操作 ──────────────────────────────────────────────

    override fun perform(context: Context, moduleId: String, action: ModuleAction): FrameworkActionOutcome {
        if (!MODULE_ID.matches(moduleId)) {
            return FrameworkActionOutcome(false, "模块 id 不合法：$moduleId")
        }
        val (before, problem) = scanRaw()
        if (before == null) return FrameworkActionOutcome(false, problem ?: "扫描失败")
        val current = before.modules.firstOrNull { it.dirName == moduleId }
            ?: return FrameworkActionOutcome(false, "找不到模块 $moduleId")
        val currentModule = toModule(current, before.pendingUpdates)
        if (action !in currentModule.actions) {
            return FrameworkActionOutcome(false, "当前状态下不能「${action.label}」")
        }

        val dir = FrameworkRootShell.quote("$MODULES_DIR/$moduleId")
        val op = when (action) {
            ModuleAction.ENABLE -> "rm -f $dir/disable"
            ModuleAction.DISABLE -> "touch $dir/disable"
            ModuleAction.MARK_REMOVE -> "touch $dir/remove"
            ModuleAction.UNDO_REMOVE -> "rm -f $dir/remove"
        }
        // 目录不存在时返回 3，防止 touch 在不存在的路径上报出含糊的错误。
        val result = FrameworkRootShell.run("[ -d $dir ] || exit 3; $op")
        if (!result.ok) {
            val reason = if (result.exitCode == 3) "模块目录已不存在" else FrameworkRootShell.describeFailure(result)
            return FrameworkActionOutcome(false, reason)
        }

        // 不信退出码，重新读一遍确认。
        val (after, _) = scanRaw()
        val readBack = after?.modules?.firstOrNull { it.dirName == moduleId }
        val confirmed = readBack != null && when (action) {
            ModuleAction.ENABLE -> "disable" !in readBack.flags
            ModuleAction.DISABLE -> "disable" in readBack.flags
            ModuleAction.MARK_REMOVE -> "remove" in readBack.flags
            ModuleAction.UNDO_REMOVE -> "remove" !in readBack.flags
        }
        val updated = if (after != null && readBack != null) toModule(readBack, after.pendingUpdates) else null
        return if (confirmed) {
            FrameworkActionOutcome(
                success = true,
                message = "${currentModule.name}：${action.doneText}，重启后生效",
                verified = true,
                requiresReboot = true,
                updatedModule = updated,
            )
        } else {
            FrameworkActionOutcome(
                success = false,
                message = "${currentModule.name}：命令已执行，但读回状态不符，请重新扫描",
                updatedModule = updated,
            )
        }
    }
}
