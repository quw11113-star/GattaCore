package io.gatta.core.agent.tool

import io.gatta.core.agent.safety.ToolSafetyRulesV100
import org.json.JSONObject

internal enum class ToolRiskSeverity(val badge: String) {
    CRITICAL("CRITICAL"),
    HIGH("HIGH"),
}

internal data class ToolDangerAssessment(
    val severity: ToolRiskSeverity,
    val riskTitle: String,
    val reason: String,
    val targetSummary: String,
    val commandPreview: String,
)

/**
 * 精准系统运行安全判定器：
 *
 * 设计原则：
 * 1. 普通 Root 查询（id / ps / dumpsys / ls / cat）、普通 pc_act 运维操作、
 *    删除 /tmp / /data/local/tmp / 项目 build 目录、或 dd 备份到普通文件，一律视为安全直通；
 * 2. 仅当指令**确切会危害系统运行安全、分区完整性、引导启动或核心系统组件**时，
 *    才判定为高危并交由操作员在对话模式下长按 0.6s 物理放行。
 */
internal object ToolSafetyPolicy {

    fun assess(toolName: String, argumentsJson: String): ToolDangerAssessment? {
        val args = runCatching {
            JSONObject(argumentsJson.ifBlank { "{}" })
        }.getOrNull() ?: JSONObject()

        // 0. v1.00 统一安全规则引擎（最前置）：pc_act / pc_file 嵌套参数解包、
        //    系统重置/擦除红线、混淆执行管道、共享存储保护、受保护系统路径全量写动词。
        val v100 = ToolSafetyRulesV100.evaluate(toolName, args)
        if (v100.blocked) {
            val legacyCritical =
                assessStructuredSystemTool(toolName, args)?.severity == ToolRiskSeverity.CRITICAL ||
                    (toolName in FILE_WRITE_TOOLS && isCriticalWriteFileTarget(args.optString("path").trim()))
            return ToolDangerAssessment(
                severity = if (v100.severity == ToolSafetyRulesV100.Severity.HARD_BLOCK || legacyCritical) {
                    ToolRiskSeverity.CRITICAL
                } else {
                    ToolRiskSeverity.HIGH
                },
                riskTitle = if (v100.severity == ToolSafetyRulesV100.Severity.HARD_BLOCK) {
                    "安全红线硬拦截（v1.00）"
                } else {
                    "高风险操作需人工确认（v1.00）"
                },
                reason = "${v100.ruleId}: ${v100.reason}",
                targetSummary = ToolSafetyRulesV100.extractCommandText(toolName, args)
                    .lineSequence().firstOrNull { it.isNotBlank() }?.take(96)
                    ?: toolName,
                commandPreview = ToolSafetyRulesV100.extractCommandText(toolName, args).take(260),
            )
        }

        // 1. 专用高危系统工具检查
        assessStructuredSystemTool(toolName, args)?.let { return it }

        // 2. 文件写/编辑工具针对系统核心路径的防护
        if (toolName in FILE_WRITE_TOOLS) {
            val targetPath = args.optString("path").trim()
            if (isCriticalWriteFileTarget(targetPath)) {
                return ToolDangerAssessment(
                    severity = ToolRiskSeverity.CRITICAL,
                    riskTitle = "覆写系统核心文件",
                    reason = "该写入操作指向只读系统区、块设备或核心系统配置，错误修改可能导致无法开机或权限异常。",
                    targetSummary = targetPath,
                    commandPreview = "$toolName -> $targetPath",
                )
            }
            return null
        }

        // 3. Shell / 终端 / PC 远控命令深度解析
        val commandText = extractCommandText(toolName, args) ?: return null
        return assessShellCommand(commandText)
    }

    private fun assessStructuredSystemTool(
        toolName: String,
        args: JSONObject,
    ): ToolDangerAssessment? {
        val lower = toolName.lowercase()

        // 写物理分区（非 dry_run）
        if (lower == "write_partition" || lower == "persist_write_partition" || lower.endsWith("_write_partition")) {
            if (args.optBoolean("dry_run", false)) return null
            val part = args.optString("partition").ifBlank { "unknown_partition" }
            val src = args.optString("source_path").ifBlank { "image" }
            return ToolDangerAssessment(
                severity = ToolRiskSeverity.CRITICAL,
                riskTitle = "物理分区镜像覆写",
                reason = "正在将镜像直接写入块设备分区，镜像不匹配或损坏会直接导致设备变砖。",
                targetSummary = "partition=$part ← $src",
                commandPreview = "$toolName(partition=$part, source=$src, dry_run=false)",
            )
        }

        // SELinux 切换宽容模式
        if (lower == "set_selinux" || lower == "persist_set_selinux") {
            val mode = args.optString("mode").lowercase()
            if (mode == "permissive" || mode == "0") {
                return ToolDangerAssessment(
                    severity = ToolRiskSeverity.HIGH,
                    riskTitle = "降低 SELinux 安全策略",
                    reason = "将系统 SELinux 切换为 permissive（宽容模式）会关闭内核强制访问控制防线。",
                    targetSummary = "SELinux -> permissive",
                    commandPreview = "$toolName(mode=permissive)",
                )
            }
        }

        // 冻结/强停核心系统包
        if (lower == "app_state_control") {
            val pkg = args.optString("package_name").trim()
            val action = args.optString("action").lowercase()
            if (action == "freeze" && isCoreAndroidPackage(pkg)) {
                return ToolDangerAssessment(
                    severity = ToolRiskSeverity.CRITICAL,
                    riskTitle = "冻结核心系统组件",
                    reason = "冻结系统关键进程可能导致界面黑屏、系统崩溃或无法响应交互。",
                    targetSummary = "$action $pkg",
                    commandPreview = "app_state_control($action, $pkg)",
                )
            }
        }

        return null
    }

    private fun extractCommandText(toolName: String, args: JSONObject): String? {
        // v1.00：优先委托统一解包器，可递归取到 pc_act / pc_file 的 args 嵌套对象
        // （args.cmd、args.path、args.file 等），避免电脑端高危命令绕过门控。
        val unpacked = ToolSafetyRulesV100.extractCommandText(toolName, args)
        if (unpacked.isNotBlank()) return unpacked

        // 兜底：保留原有键名覆盖面（code / input / shell_command 等）
        val keys = listOf("command", "cmd", "script", "shell_command", "code", "input")
        for (k in keys) {
            val v = args.optString(k).trim()
            if (v.isNotEmpty()) return v
        }
        // 兼容 pc_act 等复合动作工具
        if (toolName.contains("pc", ignoreCase = true) ||
            toolName.contains("terminal", ignoreCase = true) ||
            toolName.contains("shell", ignoreCase = true) ||
            toolName.contains("vuln_attempt", ignoreCase = true) ||
            toolName.contains("escalation", ignoreCase = true)
        ) {
            val nested = args.optJSONObject("params") ?: args.optJSONObject("payload")
            if (nested != null) {
                for (k in keys) {
                    val v = nested.optString(k).trim()
                    if (v.isNotEmpty()) return v
                }
            }
        }
        return null
    }

    internal fun assessShellCommand(rawCommand: String): ToolDangerAssessment? {
        val normalized = rawCommand.trim()
        if (normalized.isEmpty()) return null

        // Fork 炸弹直判
        if (FORK_BOMB_REGEX.containsMatchIn(normalized)) {
            return ToolDangerAssessment(
                severity = ToolRiskSeverity.CRITICAL,
                riskTitle = "进程资源耗尽攻击（Fork 炸弹）",
                reason = "检测到递归派生进程的 Fork 炸弹模式，执行后将瞬间耗尽系统资源导致死机。",
                targetSummary = "Fork Bomb",
                commandPreview = normalized.take(240),
            )
        }

        // 剥开 su -c / sh -c / bash -c 嵌套与命令链，逐段分析
        val segments = flattenShellSegments(normalized)
        for (segment in segments) {
            assessSingleSegment(segment, normalized)?.let { return it }
        }
        return null
    }

    private fun assessSingleSegment(segment: String, fullCommand: String): ToolDangerAssessment? {
        val trimmed = segment.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()

        // A. 直接向块设备或系统分区重定向写入（如 `cat x > /dev/block/by-name/boot_a`）
        val redirectMatch = BLOCK_REDIRECT_REGEX.find(trimmed)
        if (redirectMatch != null) {
            val target = redirectMatch.groupValues[1]
            return ToolDangerAssessment(
                severity = ToolRiskSeverity.CRITICAL,
                riskTitle = "块设备原始覆写",
                reason = "命令通过输出重定向直接覆写底层块设备，极易损坏引导或分区表导致系统无法启动。",
                targetSummary = target,
                commandPreview = fullCommand.take(260),
            )
        }

        val tokens = tokenize(trimmed)
        if (tokens.isEmpty()) return null
        val head = stripEnvAndWrappers(tokens)
        if (head.isEmpty()) return null

        val cmd = head.first().substringAfterLast('/').lowercase()
        val args = head.drop(1)

        // B. `dd` 覆写块设备或系统分区（注意：dd if=/dev/block/... of=/data/local/tmp/bak.img 是安全备份，不拦截！）
        if (cmd == "dd") {
            val ofArg = args.firstOrNull { it.startsWith("of=", ignoreCase = true) }
                ?.substringAfter('=')
                ?.trim('"', '\'')
            if (!ofArg.isNullOrBlank() && (isBlockDevicePath(ofArg) || isCriticalSystemPath(ofArg))) {
                return ToolDangerAssessment(
                    severity = ToolRiskSeverity.CRITICAL,
                    riskTitle = "dd 覆写系统分区 / 块设备",
                    reason = "检测到 dd 的写入目标（of=）指向底层块设备或系统分区，误写入将直接破坏系统引导或文件系统。",
                    targetSummary = "of=$ofArg",
                    commandPreview = fullCommand.take(260),
                )
            }
        }

        // C. 文件系统格式化、分区表修改、Bootloader 刷写/擦除
        if (cmd in DISK_FORMAT_CMDS || cmd.startsWith("mkfs.")) {
            return ToolDangerAssessment(
                severity = ToolRiskSeverity.CRITICAL,
                riskTitle = "磁盘格式化 / 分区破坏",
                reason = "命令 `$cmd` 将直接格式化存储设备或修改底层分区表，会导致系统或数据永久丢失。",
                targetSummary = head.joinToString(" ").take(96),
                commandPreview = fullCommand.take(260),
            )
        }
        if (cmd == "fastboot" && args.any { it.lowercase() in FASTBOOT_DANGEROUS_VERBS }) {
            return ToolDangerAssessment(
                severity = ToolRiskSeverity.CRITICAL,
                riskTitle = "Fastboot 分区刷写 / 擦除",
                reason = "Fastboot 刷写、擦除或回锁 Bootloader 属于不可逆底层操作，存在变砖风险。",
                targetSummary = head.joinToString(" ").take(96),
                commandPreview = fullCommand.take(260),
            )
        }
        if (cmd == "format" && args.any { it.matches(Regex("^[a-zA-Z]:$")) }) {
            return ToolDangerAssessment(
                severity = ToolRiskSeverity.CRITICAL,
                riskTitle = "Windows 磁盘格式化",
                reason = "正在对整块 Windows 逻辑分区执行格式化操作。",
                targetSummary = head.joinToString(" ").take(96),
                commandPreview = fullCommand.take(260),
            )
        }
        if (cmd == "bcdedit" && args.any { it.lowercase() in setOf("/delete", "/deletevalue", "/set") }) {
            return ToolDangerAssessment(
                severity = ToolRiskSeverity.CRITICAL,
                riskTitle = "修改系统引导配置（BCD）",
                reason = "改动 Windows 引导存储可能导致主机无法正常进入系统。",
                targetSummary = head.joinToString(" ").take(96),
                commandPreview = fullCommand.take(260),
            )
        }

        // D. 递归删除 / 覆写销毁系统核心目录（仅目标命中核心系统路径或整块存储才拦截！）
        if (cmd == "rm" || cmd == "shred" || cmd == "wipe") {
            val isRecursive = cmd != "rm" || args.any { flag ->
                flag == "--recursive" ||
                    (flag.startsWith("-") && !flag.startsWith("--") && flag.any { it == 'r' || it == 'R' })
            }
            val targets = args.filterNot { it.startsWith("-") }.map { it.trim('"', '\'') }
            val dangerousTargets = targets.filter { target ->
                if (isRecursive) isDangerousRecursiveDeleteTarget(target)
                else isCriticalWriteFileTarget(target)
            }
            if (dangerousTargets.isNotEmpty()) {
                return ToolDangerAssessment(
                    severity = ToolRiskSeverity.CRITICAL,
                    riskTitle = "删除系统核心目录 / 整盘数据",
                    reason = "检测到针对关键系统路径或整块用户存储的破坏性删除，可能直接导致系统崩溃、无法启动或全部数据清空。",
                    targetSummary = dangerousTargets.joinToString(", ").take(100),
                    commandPreview = fullCommand.take(260),
                )
            }
        }
        // `find /system ... -delete` 或 `find / ... -exec rm -rf`
        if (cmd == "find" && (args.contains("-delete") || lower.contains("rm -r") || lower.contains("rm -f"))) {
            val searchRoots = args.takeWhile { !it.startsWith("-") && it != "!" && it != "(" }
                .map { it.trim('"', '\'') }
            val dangerousRoots = searchRoots.filter { isDangerousRecursiveDeleteTarget(it) }
            if (dangerousRoots.isNotEmpty()) {
                return ToolDangerAssessment(
                    severity = ToolRiskSeverity.CRITICAL,
                    riskTitle = "批量检索删除系统目录",
                    reason = "检测到对系统核心目录执行 find 递归删除操作。",
                    targetSummary = dangerousRoots.joinToString(", ").take(100),
                    commandPreview = fullCommand.take(260),
                )
            }
        }
        // Windows 递归删除系统盘关键路径（rd /s, rmdir /s, del /s, Remove-Item -Recurse）
        if ((cmd in setOf("rd", "rmdir", "del", "erase", "remove-item")) &&
            args.any { it.lowercase() in setOf("/s", "-recurse", "-r", "/q") }
        ) {
            val winDanger = args.filterNot { it.startsWith("/") || it.startsWith("-") }
                .map { it.trim('"', '\'') }
                .filter { isDangerousWindowsPath(it) }
            if (winDanger.isNotEmpty()) {
                return ToolDangerAssessment(
                    severity = ToolRiskSeverity.CRITICAL,
                    riskTitle = "Windows 系统核心目录删除",
                    reason = "检测到针对 Windows 系统关键路径的递归删除指令。",
                    targetSummary = winDanger.joinToString(", ").take(100),
                    commandPreview = fullCommand.take(260),
                )
            }
        }

        // E. 系统只读分区重挂载为可写
        if (cmd == "mount" && lower.contains("remount") && lower.contains("rw")) {
            val mountTargets = args.filterNot { it.startsWith("-") }.map { it.trim('"', '\'') }
            val hit = mountTargets.firstOrNull { isReadOnlySystemPartition(it) }
            if (hit != null) {
                return ToolDangerAssessment(
                    severity = ToolRiskSeverity.HIGH,
                    riskTitle = "重挂载系统分区为可写",
                    reason = "将只读系统分区 `$hit` 重新挂载为可写（rw）可能破坏 dm-verity 校验或系统完整性。",
                    targetSummary = hit,
                    commandPreview = fullCommand.take(260),
                )
            }
        }

        // F. 破坏系统目录全局权限（chmod -R / chown -R 指向系统核心目录）
        if ((cmd == "chmod" || cmd == "chown") &&
            args.any { it == "-R" || it == "--recursive" }
        ) {
            val targets = args.filterNot { it.startsWith("-") }.drop(1).map { it.trim('"', '\'') }
            val hit = targets.firstOrNull { isDangerousRecursiveDeleteTarget(it) }
            if (hit != null) {
                return ToolDangerAssessment(
                    severity = ToolRiskSeverity.CRITICAL,
                    riskTitle = "递归篡改系统目录权限",
                    reason = "对 `$hit` 递归修改权限/属主会破坏 Android SELinux 与系统服务权限模型，可能导致无法开机。",
                    targetSummary = "$cmd -R -> $hit",
                    commandPreview = fullCommand.take(260),
                )
            }
        }

        // G. 关闭 SELinux 强制模式
        if (cmd == "setenforce" && args.firstOrNull()?.lowercase() in setOf("0", "permissive")) {
            return ToolDangerAssessment(
                severity = ToolRiskSeverity.HIGH,
                riskTitle = "关闭 SELinux 强制模式",
                reason = "将系统 SELinux 切至 permissive 模式会降低内核安全隔离级别。",
                targetSummary = "setenforce 0",
                commandPreview = fullCommand.take(260),
            )
        }

        // H. 强制重启、关机或切入刷机/EDL 模式
        if (cmd in POWER_CONTROL_CMDS ||
            (cmd == "svc" && args.getOrNull(0)?.lowercase() == "power" &&
                args.getOrNull(1)?.lowercase() in setOf("reboot", "shutdown")) ||
            (cmd == "init" && args.firstOrNull() in setOf("0", "6"))
        ) {
            return ToolDangerAssessment(
                severity = ToolRiskSeverity.HIGH,
                riskTitle = "设备关机 / 重启控制",
                reason = "执行后将立即中断当前运行环境并触发设备重启或关机。",
                targetSummary = head.joinToString(" ").take(96),
                commandPreview = fullCommand.take(260),
            )
        }

        // I. 卸载或禁用核心 Android 系统包（含 Gatta Core 自身）
        if (cmd == "pm" && args.firstOrNull()?.lowercase() in setOf("uninstall", "disable", "disable-user", "hide")) {
            val pkg = args.lastOrNull()?.trim('"', '\'').orEmpty()
            if (isCoreAndroidPackage(pkg)) {
                return ToolDangerAssessment(
                    severity = ToolRiskSeverity.CRITICAL,
                    riskTitle = "卸载 / 禁用核心系统包",
                    reason = "对关键系统组件 `$pkg` 执行 `${args.first()}` 可能导致系统无响应、黑屏或应用彻底失联。",
                    targetSummary = "pm ${args.first()} $pkg",
                    commandPreview = fullCommand.take(260),
                )
            }
        }

        // J. 危险注册表整枝删除（Windows）
        if (cmd == "reg" && args.firstOrNull()?.lowercase() == "delete") {
            val key = args.getOrNull(1)?.uppercase().orEmpty()
            if (key.startsWith("HKLM\\SYSTEM") || key.startsWith("HKEY_LOCAL_MACHINE\\SYSTEM") ||
                key.startsWith("HKLM\\SOFTWARE\\MICROSOFT\\WINDOWS")
            ) {
                return ToolDangerAssessment(
                    severity = ToolRiskSeverity.CRITICAL,
                    riskTitle = "删除 Windows 系统关键注册表",
                    reason = "删除系统核心注册表分支可能导致主机蓝屏或无法启动。",
                    targetSummary = key.take(96),
                    commandPreview = fullCommand.take(260),
                )
            }
        }

        return null
    }

    // -------------------------------------------------------------------------
    // 路径安全边界判定（清晰区分“系统核心区”与“安全工作/临时区”）
    // -------------------------------------------------------------------------

    private fun normalizeUnixPath(raw: String): String {
        if (raw.isBlank()) return ""
        var p = raw.trim().replace('\\', '/')
        while (p.contains("//")) p = p.replace("//", "/")
        if (p.length > 1 && p.endsWith("/")) p = p.dropLast(1)
        return p
    }

    private fun isSafeTmpOrCachePath(path: String): Boolean {
        val p = normalizeUnixPath(path)
        return p == "/tmp" || p.startsWith("/tmp/") ||
            p == "/data/local/tmp" || p.startsWith("/data/local/tmp/") ||
            p.startsWith("/var/tmp/") ||
            p.contains("/cache/") || p.endsWith("/cache")
    }

    private fun isBlockDevicePath(raw: String): Boolean {
        val p = normalizeUnixPath(raw)
        return p.startsWith("/dev/block/") ||
            p.startsWith("/dev/mmcblk") ||
            p.startsWith("/dev/sd") ||
            p.startsWith("/dev/nvme") ||
            p.startsWith("/dev/hd") ||
            p.startsWith("/dev/vd") ||
            p.startsWith("/dev/mtd") ||
            p == "/dev/block"
    }

    private fun isReadOnlySystemPartition(raw: String): Boolean {
        val p = normalizeUnixPath(raw)
        return p in setOf(
            "/", "/system", "/system_root", "/system_ext",
            "/vendor", "/product", "/odm", "/apex", "/boot", "/recovery", "/persist",
        )
    }

    private fun isCriticalSystemPath(raw: String): Boolean {
        val p = normalizeUnixPath(raw)
        if (p.isEmpty() || isSafeTmpOrCachePath(p)) return false
        return CRITICAL_SYSTEM_PREFIXES.any { prefix ->
            p == prefix || p.startsWith("$prefix/")
        }
    }

    private fun isCriticalWriteFileTarget(raw: String): Boolean {
        val p = normalizeUnixPath(raw)
        if (p.isEmpty() || isSafeTmpOrCachePath(p)) return false
        if (isBlockDevicePath(p)) return true
        if (p in setOf("/etc/fstab", "/etc/passwd", "/etc/shadow", "/etc/sudoers", "/init.rc")) return true
        return p.startsWith("/system/") || p.startsWith("/vendor/") ||
            p.startsWith("/product/") || p.startsWith("/odm/") ||
            p.startsWith("/boot/") || p.startsWith("/persist/")
    }

    private fun isDangerousRecursiveDeleteTarget(raw: String): Boolean {
        val strippedWildcard = raw.trim().removeSuffix("*").removeSuffix(".")
        val p = normalizeUnixPath(strippedWildcard)
        if (p.isEmpty() || isSafeTmpOrCachePath(p)) return false

        // 根目录或通配根
        if (p == "/" || raw.trim() == "/*" || raw.trim() == "/.") return true

        // 系统核心分区与关键根级目录（含其子目录）
        if (CRITICAL_SYSTEM_PREFIXES.any { prefix -> p == prefix || p.startsWith("$prefix/") }) {
            return true
        }

        // /data 顶层及系统核心子目录（但放行 /data/local/tmp/...）
        if (p == "/data" || p in CRITICAL_DATA_ROOTS ||
            p.startsWith("/data/system/") || p.startsWith("/data/adb/") ||
            p.startsWith("/data/property/") || p.startsWith("/data/apex/")
        ) {
            return true
        }

        // 整块内置用户存储清空（放行具体子目录如 /sdcard/Download/foo）
        if (p in setOf("/sdcard", "/storage", "/storage/emulated", "/storage/emulated/0", "/mnt/sdcard")) {
            return true
        }

        return false
    }

    private fun isDangerousWindowsPath(raw: String): Boolean {
        val norm = raw.trim().replace('/', '\\').trimEnd('\\').uppercase()
        return norm in setOf(
            "C:", "C:\\WINDOWS", "C:\\WINDOWS\\SYSTEM32",
            "C:\\PROGRAM FILES", "C:\\PROGRAM FILES (X86)",
            "C:\\USERS", "C:\\BOOT", "C:\\EFI",
        ) || norm.startsWith("C:\\WINDOWS\\")
    }

    private fun isCoreAndroidPackage(pkg: String): Boolean {
        val p = pkg.trim().lowercase()
        return p in CORE_ANDROID_PACKAGES || p.startsWith("com.android.providers.")
    }

    // -------------------------------------------------------------------------
    // Shell 嵌套剥壳与基础分词器
    // -------------------------------------------------------------------------

    private fun flattenShellSegments(raw: String, depth: Int = 0): List<String> {
        if (depth > 3) return listOf(raw)
        val result = mutableListOf<String>()
        for (part in splitShellChain(raw)) {
            val clean = part.trim()
            if (clean.isEmpty()) continue
            result.add(clean)
            // 若是 su -c "..." / sh -c '...' / bash -c "..." 则继续递归拆出内部真实命令
            val nested = extractNestedShellArg(clean)
            if (nested != null && nested != clean) {
                result.addAll(flattenShellSegments(nested, depth + 1))
            }
        }
        return result
    }

    private fun extractNestedShellArg(segment: String): String? {
        val tokens = tokenize(segment)
        val head = stripEnvAndWrappers(tokens)
        if (head.size < 3) return null
        val cmd = head[0].substringAfterLast('/').lowercase()
        if (cmd !in setOf("su", "sh", "bash", "ash", "zsh", "dash", "busybox")) return null
        val cIdx = head.indexOfFirst { it == "-c" || it == "-lc" }
        if (cIdx in 1 until head.lastIndex) {
            return head[cIdx + 1]
        }
        return null
    }

    private fun stripEnvAndWrappers(tokens: List<String>): List<String> {
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            val base = t.substringAfterLast('/').lowercase()
            when {
                // 环境变量赋值前缀如 FOO=1
                t.contains('=') && !t.startsWith("-") && !t.startsWith("/") -> i++
                base in setOf("sudo", "nohup", "env", "command", "busybox", "toybox") -> i++
                base == "timeout" -> {
                    i++
                    while (i < tokens.size && tokens[i].startsWith("-")) i++
                    if (i < tokens.size && tokens[i].matches(Regex("^\\d+[smhd]?$"))) i++
                }
                base == "su" && tokens.getOrNull(i + 1) != "-c" -> {
                    i++
                    if (i < tokens.size && tokens[i] in setOf("0", "root", "-")) i++
                }
                else -> break
            }
        }
        return if (i < tokens.size) tokens.subList(i, tokens.size) else emptyList()
    }

    private fun splitShellChain(input: String): List<String> {
        val parts = mutableListOf<String>()
        val cur = StringBuilder()
        var inSingle = false
        var inDouble = false
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            val next = input.getOrNull(i + 1)
            when {
                ch == '\\' && !inSingle && next != null -> {
                    cur.append(ch).append(next)
                    i += 2
                    continue
                }
                ch == '\'' && !inDouble -> inSingle = !inSingle
                ch == '"' && !inSingle -> inDouble = !inDouble
                !inSingle && !inDouble && (ch == ';' || ch == '\n') -> {
                    parts.add(cur.toString())
                    cur.clear()
                    i++
                    continue
                }
                !inSingle && !inDouble && ((ch == '&' && next == '&') || (ch == '|' && next == '|')) -> {
                    parts.add(cur.toString())
                    cur.clear()
                    i += 2
                    continue
                }
                !inSingle && !inDouble && ch == '|' -> {
                    parts.add(cur.toString())
                    cur.clear()
                    i++
                    continue
                }
            }
            cur.append(ch)
            i++
        }
        if (cur.isNotEmpty()) parts.add(cur.toString())
        return parts
    }

    private fun tokenize(input: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inSingle = false
        var inDouble = false
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            val next = input.getOrNull(i + 1)
            when {
                ch == '\\' && !inSingle && next != null -> {
                    cur.append(next)
                    i += 2
                    continue
                }
                ch == '\'' && !inDouble -> {
                    inSingle = !inSingle
                    i++
                    continue
                }
                ch == '"' && !inSingle -> {
                    inDouble = !inDouble
                    i++
                    continue
                }
                !inSingle && !inDouble && ch.isWhitespace() -> {
                    if (cur.isNotEmpty()) {
                        out.add(cur.toString())
                        cur.clear()
                    }
                    i++
                    continue
                }
            }
            cur.append(ch)
            i++
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }

    private val FILE_WRITE_TOOLS = setOf("write_file", "edit_file")

    private val DISK_FORMAT_CMDS = setOf(
        "mkfs", "mke2fs", "mkswap", "wipefs", "fdisk", "gdisk", "sgdisk",
        "parted", "sfdisk", "flash_image", "diskpart", "blkdiscard",
    )

    private val FASTBOOT_DANGEROUS_VERBS = setOf(
        "flash", "erase", "format", "lock", "oem", "flashing",
    )

    private val POWER_CONTROL_CMDS = setOf(
        "reboot", "poweroff", "shutdown", "halt", "stop-computer", "restart-computer",
    )

    private val CRITICAL_SYSTEM_PREFIXES = setOf(
        "/system", "/system_root", "/system_ext", "/vendor", "/product", "/odm",
        "/boot", "/recovery", "/apex", "/persist", "/firmware", "/efs", "/modem", "/metadata",
        "/etc", "/bin", "/sbin", "/usr", "/lib", "/lib64", "/var", "/dev", "/proc", "/sys",
    )

    private val CRITICAL_DATA_ROOTS = setOf(
        "/data/system", "/data/data", "/data/user", "/data/user_de",
        "/data/misc", "/data/property", "/data/adb", "/data/app", "/data/apex",
    )

    private val CORE_ANDROID_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.shell",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "io.gatta.core",
    )

    private val BLOCK_REDIRECT_REGEX = Regex(
        """(?:^|\s)(?:1?>|>>)\s*(/dev/(?:block/\S+|mmcblk\S*|sd[a-z]\S*|nvme\S*|hd[a-z]\S*|vd[a-z]\S*|mtd\S*))""",
    )

    private val FORK_BOMB_REGEX = Regex(
        """:\s*\(\s*\)\s*\{\s*:\s*\|\s*:\s*&\s*\}\s*;\s*:""",
    )
}
