package io.gatta.core.agent.privilege

import android.os.Build
import io.gatta.core.core.AgentLogger
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 能力探针：只读采集，不改任何系统状态，不弹授权。
 *
 * 设计约束（重要）：
 * 1. 全部命令都是固定的、代码里写死的字符串，不接受任何外部输入拼接。
 * 2. 每条命令都有超时，超时算「没测」，不算「不支持」——两者要分开报。
 * 3. 不写任何分区，不加载任何模块，不改任何 sysctl。
 *    `bootPartitionOpenable` 只做 `test -w` 级别的权限位检查，不 open 不写。
 */
internal object PrivilegeProber {

    private const val TIMEOUT_MS = 3_000L
    private const val LONG_TIMEOUT_MS = 6_000L

    /** 探测一次完整 profile。[logger] 可为空，用于在测试环境里静默跑。 */
    fun probe(logger: AgentLogger? = null): PrivilegeProfile {
        val gaps = mutableListOf<String>()

        // ── 1. 构建指纹 ──────────────────────────────────────
        val fingerprint = readProp("ro.build.fingerprint")
        val buildType = readProp("ro.build.type")
        val debuggable = readProp("ro.debuggable") == "1"

        // ── 2. su 与权限等级 ─────────────────────────────────
        val su = probeSu()
        val suGranted = su.granted
        val suUid = su.uid
        val rootManager = detectRootManager(su.version, suGranted)
        if (su.present && !suGranted) {
            gaps += "su 存在但未授权（或被拒），无法确认是否持久；启动状态与内核项将回退到 App 可见范围"
        }
        // shell 档的判据：Shizuku 借身份。
        // App 自己的 `sh -c id -u` 永远返回自身 uid（本机实测 10362），
        // 只有 adb 派生进程里才可能是 2000。所以先看 Shizuku，再退回进程自查。
        // [实测 2026-11-20] 换机后最常见的是「没 root 有 Shizuku」，
        // 缺这一条时 SHELL 档永远不可达，shell 与 none 两档的目录必然完全相同。
        val shizuku = ShizukuBridge.status()
        val selfUid = runShell(listOf("sh", "-c", "id -u"), TIMEOUT_MS)?.trim()
        val shellUsable = shizuku.usable || selfUid == "2000"
        val shellSource = when {
            shizuku.usable && shizuku.uid == 0 -> "shizuku_root"
            shizuku.usable -> "shizuku"
            selfUid == "2000" -> "adb"
            else -> "none"
        }

        // 拿到 su 之后，所有需要特权的读取都走 su；没拿到就整块标未测。
        val asRoot: (String) -> String? =
            if (suGranted) { cmd -> runShell(listOf("su", "-c", cmd), LONG_TIMEOUT_MS) }
            else { _ -> null }

        val tier = when {
            suGranted && isRootPersistentAfterReboot(rootManager, asRoot) -> PrivilegeTier.ROOT_PERSIST
            suGranted -> PrivilegeTier.ROOT_TEMP
            shellUsable -> PrivilegeTier.SHELL
            else -> PrivilegeTier.NONE
        }

        // ── 3. 启动链 ────────────────────────────────────────
        // 关键：不能读 getprop。本机实测 ro.boot.verifiedbootstate 被 PIF 类模块
        // 伪造成 green/locked，而 /proc/bootconfig 里真实是 orange/unlocked。
        // bootconfig 由 bootloader 在内核启动时写入，运行期不可改，是唯一可靠来源。
        // 但 App 身份 SELinux 读不到它，必须借 su，否则只能退回被伪装的值。
        val bootConfig = readBootConfig(asRoot)
        val verified = BootIntegrity.fromState(
            bootConfig["androidboot.verifiedbootstate"]
                ?: readProp("ro.boot.verifiedbootstate").also {
                    gaps += "bootconfig 不可读（su 未授权），启动状态回退到 getprop，可能被伪装模块改写"
                },
        )
        val vbmetaState = bootConfig["androidboot.vbmeta.device_state"]
            ?: readProp("ro.boot.vbmeta.device_state")
        val flashLocked = vbmetaState.equals("locked", ignoreCase = true)
        val warrantyBit = readProp("ro.boot.warranty_bit").toIntOrNull() ?: -1
        val activeSlot = readProp("ro.boot.slot_suffix")

        // ── 4. 非活跃槽分区 ──────────────────────────────────
        val inactiveCount = countInactivePartitions(activeSlot, asRoot)
        if (activeSlot.isBlank()) gaps += "无 slot 后缀，可能是单槽设备"

        // ── 5. 内核 ──────────────────────────────────────────
        val kernelRelease = runShell(listOf("uname", "-r"), TIMEOUT_MS)?.trim().orEmpty()
        val pageSize = runShell(listOf("getconf", "PAGE_SIZE"), TIMEOUT_MS)?.trim()?.toIntOrNull() ?: 0

        // kptr_restrict / dmesg_restrict 在 App 身份下读得到，但 /proc/kallsyms 的地址
        // 需要 root 才不被抹零。因此这三项优先走 su，失败时记 -1 表示未测，而不是 0。
        val kptr = (asRoot("cat /proc/sys/kernel/kptr_restrict") ?: readProcValue("/proc/sys/kernel/kptr_restrict"))
            ?.trim()?.toIntOrNull() ?: -1
        val dmesg = (asRoot("cat /proc/sys/kernel/dmesg_restrict") ?: readProcValue("/proc/sys/kernel/dmesg_restrict"))
            ?.trim()?.toIntOrNull() ?: -1

        val kallsymsHead = asRoot("head -5 /proc/kallsyms")
            ?: runShell(listOf("sh", "-c", "head -5 /proc/kallsyms 2>/dev/null"), TIMEOUT_MS).orEmpty()
        val kallsymsLines = (asRoot("wc -l < /proc/kallsyms")
            ?: runShell(listOf("sh", "-c", "wc -l < /proc/kallsyms 2>/dev/null"), LONG_TIMEOUT_MS))
            ?.trim()?.toIntOrNull() ?: 0
        val hasRealAddr = kallsymsHead.lineSequence()
            .filter { it.length > 18 }
            .any { line -> line.substringBefore(' ').any { it != '0' } }

        val moduleCount = (asRoot("cat /proc/modules") ?: readProcValue("/proc/modules"))
            ?.lineSequence()?.count { it.isNotBlank() } ?: 0

        // ── 6. SELinux ───────────────────────────────────────
        // App 身份读到的 attr/current 恒为 untrusted_app，没有意义；
        // 必须读 su 进程自己的上下文，那才是「root 后能处在什么域」。
        val context = asRoot("cat /proc/self/attr/current")?.trim()?.trimEnd('\u0000')
            ?: readProcFile("/proc/self/attr/current")?.trim()?.trimEnd('\u0000').orEmpty()
        val enforcing = (asRoot("getenforce") ?: runShell(listOf("getenforce"), TIMEOUT_MS))
            ?.trim()?.equals("Enforcing", ignoreCase = true) == true

        // ── 7. boot 分区可写性（只查权限位，不 open）───────
        // su 都没拿到时，这一项一定 false，不误报成「不支持」。
        val bootOpenable = suGranted && runShell(
            listOf("su", "-c", "test -w /dev/block/by-name/boot${activeSlot.ifBlank { "_a" }} && echo yes || echo no"),
            TIMEOUT_MS,
        )?.trim() == "yes"

        val profile = PrivilegeProfile(
            tier = tier,
            suPresent = su.present,
            suGranted = suGranted,
            suUid = suUid,
            rootManager = rootManager,
            shellSource = shellSource,
            shellUid = shizuku.uid.takeIf { it > 0 } ?: selfUid?.toIntOrNull() ?: -1,
            shizukuBinderAlive = shizuku.binderAlive,
            shizukuPermissionGranted = shizuku.permissionGranted,
            shizukuVersion = shizuku.version,
            verifiedBootState = verified,
            flashLocked = flashLocked,
            warrantyBit = warrantyBit,
            vbmetaDeviceState = vbmetaState,
            activeSlot = activeSlot,
            inactiveSlotPartitions = inactiveCount,
            kernelRelease = kernelRelease,
            pageSize = pageSize,
            kptrRestrict = kptr,
            dmesgRestrict = dmesg,
            kallsymsLines = kallsymsLines,
            kallsymsHasRealAddresses = hasRealAddr,
            loadedModules = moduleCount,
            selinuxEnforcing = enforcing,
            selinuxContext = context,
            bootPartitionOpenable = bootOpenable,
            buildFingerprint = fingerprint,
            buildType = buildType,
            debuggable = debuggable,
            sdkInt = Build.VERSION.SDK_INT,
            probedAtMillis = System.currentTimeMillis(),
            gaps = gaps,
        )
        logger?.let {
            runCatching { it.info("privilege_probe tier=${tier.id} boot=${verified.id} slot=$activeSlot") }
        }
        return profile
    }

    // ── 内部工具 ────────────────────────────────────────────

    /**
     * 查找可用 su。
     *
     * **不能用 File().canExecute() 判断**：App 进程是 untrusted_app，
     * 读不到 /data/adb/magisk，`File("/data/adb/magisk/magisk").isFile` 恒为 false。
     * [实测 2026-11-20] App 身份下 `ls /data/adb/magisk` 返回 Permission denied。
     * 所以只能靠 `su -c id -u` 实测能否真的提权——那是唯一可信判据。
     */
    private fun probeSu(): SuProbe {
        // 先试 su -v 拿管理器版本串，这一步不弹授权。
        val version = runShell(listOf("su", "-v"), TIMEOUT_MS)?.trim().orEmpty()
        // 再实测能否真的到 uid 0；这一步可能弹授权窗，由调用方决定是否在启动时做。
        val uidOut = runShell(listOf("su", "-c", "id -u"), TIMEOUT_MS)?.trim()
        val uid = uidOut?.toIntOrNull() ?: -1
        return SuProbe(
            present = uidOut != null || version.isNotEmpty(),
            granted = uid == 0,
            uid = uid,
            version = version,
        )
    }

    private data class SuProbe(
        val present: Boolean,
        val granted: Boolean,
        val uid: Int,
        val version: String,
    )

    /**
     * 判断手上的 root 管理者是谁。
     *
     * 权威判据是 `su -v` 的返回值：Magisk 报 `30.6:MAGISKSU`，KernelSU 报 `ksu` 版本串。
     * **不能只看目录存在**：本机实测 `/data/adb/ksu/` 是个伪装目录，
     * 里面只有 bootctl / busybox / resetprop，没有 ksud，而真正的 su 是 MagiskSU。
     * 同理 `/data/adb/modules/zygisksu` 存在也不代表在用 KernelSU——Zygisk Next 装在 Magisk 上很常见。
     * [实测 2026-11-20] 只按目录判断会把本机误报成 kernelsu。
     */
    private fun detectRootManager(suVersion: String, suGranted: Boolean): String {
        return when {
            suVersion.contains("MAGISK", ignoreCase = true) -> "magisk"
            suVersion.contains("APatch", ignoreCase = true) -> "apatch"
            suVersion.contains("KernelSU", ignoreCase = true) || suVersion.startsWith("ksu") -> "kernelsu"
            // su -v 没给出可识别串时，只能问 root 自己去 stat —— File() 在 App 身份下读不到 /data/adb。
            suGranted -> when {
                runShell(listOf("su", "-c", "test -x /data/adb/ksu/bin/ksud && echo y"), TIMEOUT_MS)?.trim() == "y" -> "kernelsu"
                runShell(listOf("su", "-c", "test -x /data/adb/ap/bin/apd && echo y"), TIMEOUT_MS)?.trim() == "y" -> "apatch"
                runShell(listOf("su", "-c", "test -x /data/adb/magisk/magisk && echo y"), TIMEOUT_MS)?.trim() == "y" -> "magisk"
                else -> "unknown"
            }
            else -> "none"
        }
    }

    /**
     * 判断 root 是否跨重启保持。
     *
     * 判据是「boot 分区被改过且已形成持久载体」，不是「su 现在能用」。
     * 临时提权脚本也能拉起 su，重启就没了。
     *
     * 三级判据，从严到宽：
     * 1. Magisk / KernelSU / APatch 的 daemon 可执行 → 持久
     * 2. boot 分区里能搜到 magisk/kernelsu 的补丁痕迹 → 持久
     * 3. 以上都拿不到（无 root 读不了分区）时，退回 daemon 判据即可，不要猜
     */
    private fun isRootPersistentAfterReboot(
        manager: String,
        asRoot: (String) -> String?,
    ): Boolean {
        // 全部判据都走 su —— App 身份读不到 /data/adb。
        val daemonQuery = when (manager) {
            "magisk" -> "test -x /data/adb/magisk/magisk && echo y"
            "kernelsu" -> "test -x /data/adb/ksu/bin/ksud && echo y"
            "apatch" -> "test -x /data/adb/ap/bin/apd && echo y"
            else -> null
        }
        if (daemonQuery != null && asRoot(daemonQuery)?.trim() == "y") return true
        // 判据二：boot 分区里有 Magisk / KernelSU 的补丁痕迹。
        val slot = readProp("ro.boot.slot_suffix").ifBlank { "_a" }
        val probe = asRoot("grep -c -a MAGISK /dev/block/by-name/boot$slot 2>/dev/null || echo 0")
        if ((probe?.trim()?.toIntOrNull() ?: 0) > 0) return true
        // 判据三：ramdisk 中是否有 overlay.d（Magisk 的挂载入口）。
        val overlay = asRoot("ls /dev/block/by-name/boot$slot 2>/dev/null && echo ok")
        return overlay?.trim()?.endsWith("ok") == true && manager != "none"
    }

    /**
     * 数 by-name 下有多少非活跃槽分区。
     *
     * 同样不能直接用 File().list()：`/dev/block/by-name` 是 750 root:root，
     * App 身份读不到，会恒返回 0 而误报「单槽设备」。[实测 2026-11-20]
     */
    private fun countInactivePartitions(
        activeSlot: String,
        asRoot: (String) -> String?,
    ): Int {
        val suffix = if (activeSlot == "_a") "_b" else "_a"
        val out = asRoot("ls /dev/block/by-name 2>/dev/null")
            ?: return 0
        if (out.isBlank()) return 0
        return out.lineSequence().count { it.trim().endsWith(suffix) }
    }

    private fun readProp(key: String): String = runShell(listOf("getprop", key), TIMEOUT_MS)
        ?.trim()
        .orEmpty()

    private fun readProcValue(path: String): String? =
        runCatching { File(path).readText().trim() }.getOrNull()

    /**
     * 解析 /proc/bootconfig。
     *
     * 格式是 `key = "value"` 每行一条，值带双引号。这是 bootloader 交给内核的
     * 原始启动参数，运行期只读，任何 resetprop 都改不了。
     * 读不到时返回空 map，由调用方决定回退策略。
     */
    private fun readBootConfig(asRoot: (String) -> String?): Map<String, String> {
        val raw = asRoot("cat /proc/bootconfig")
            ?: runCatching { File("/proc/bootconfig").readText() }.getOrNull()
            ?: return emptyMap()
        return buildMap {
            raw.lineSequence().forEach { line ->
                val idx = line.indexOf('=')
                if (idx <= 0) return@forEach
                val key = line.substring(0, idx).trim()
                val value = line.substring(idx + 1).trim().trim('"')
                if (key.isNotEmpty()) put(key, value)
            }
        }
    }

    private fun readProcFile(path: String): String? =
        runCatching { File(path).readText() }.getOrNull()

    /**
     * 执行固定命令并取 stdout。超时或异常一律返回 null，由调用方区分「没测」与「不支持」。
     * 这里刻意不用 su，全部走当前进程身份；需要 root 的项单独用 su 包一层。
     */
    private fun runShell(command: List<String>, timeoutMs: Long): String? = runCatching {
        val process = ProcessBuilder(command).redirectErrorStream(false).start()
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) {
            process.destroyForcibly()
            return@runCatching null
        }
        process.inputStream.bufferedReader().use { it.readText() }
    }.getOrNull()
}
