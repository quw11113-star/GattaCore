package io.gatta.core.agent.privilege

import android.content.Context
import android.provider.Settings
import io.gatta.core.agent.device.BoundedRootCommandExecutor

/**
 * 权限中枢（Privilege Hub）的侦查与提权机会评估器。
 *
 * 设计约束沿用 [PrivilegeProber]（完整理由见那篇注释）：
 * 1. 命令全部写死在本文件，不接受外部输入拼接；
 * 2. 每条命令带超时，超时算「没测」不算「不支持」，两者分开报；
 * 3. 只读采集，不写任何分区；写操作由 GUI 走 [PersistPartitionTools] 的完整约束链
 *    （白名单、强制备份、dry_run 默认开、活动槽保护）。
 *
 * 侦查里的 `su -c id -u` 可能弹 Magisk 授权窗，因此 [recon] 只能由用户点击触发，
 * 与 PermissionHealthStore.refreshPrivilege 同一条纪律。
 *
 * 「可利用漏洞」在这里的准确含义是「提权路径」：这不是漏洞数据库，没有任何 0day。
 * 它评估的是这台机器当前状态下已知且合理的提权通道（放行 su、拉起 Shizuku、
 * 解锁 BL、patch 非活跃槽 boot、SELinux 宽松提示等），每一条都标注来自哪些
 * 探测字段（basis），被什么挡住也写清楚（blocker）。全部 BLOCKED 时 GUI 落回
 * 分区手动操作，不让页面变成死胡同。
 *
 * 漏洞匹配不在本类：vulndb/VulnDb 拿同一份 [ReconReport] 的设备画像字段
 * （SDK / 补丁级别 / 厂商 / SoC / 内核）与漏洞库逐条比对。
 */
internal class OpportunityScanner(
    private val context: Context,
    private val exec: (String, Long, Int) -> BoundedRootCommandExecutor.Result,
) {

    /** 侦查报告：框架缓存画像 + 补充探测项。 */
    internal data class ReconReport(
        val profile: PrivilegeProfile,
        /** adb_enabled；null=未测。 */
        val adbEnabled: Boolean?,
        /** adb_wifi_enabled（无线调试）；null=未测。 */
        val wirelessDebugging: Boolean?,
        /** oem_unlock_allowed；null=未测。 */
        val oemUnlockAllowed: Boolean?,
        /** 安全补丁级别（ro.build.version.security_patch，yyyy-MM-dd）；null=未测。 */
        val securityPatch: String?,
        /** ro.product.manufacturer；null=未测。漏洞库厂商匹配用。 */
        val manufacturer: String?,
        /** ro.soc.manufacturer；null=未测。 */
        val socManufacturer: String?,
        /** ro.soc.model；null=未测。 */
        val socModel: String?,
        /** ro.board.platform；null=未测。 */
        val boardPlatform: String?,
        /** /dev/block/by-name 名单；空=没读到（原因见 gaps）。 */
        val partitions: List<String>,
        val gaps: List<String>,
        val probedAtMillis: Long,
    )

    internal enum class Feasibility(val label: String) {
        READY("可执行"),
        PARTIAL("有条件"),
        BLOCKED("被阻断"),
        DONE("已达成"),
    }

    internal enum class RiskLevel(val label: String) {
        LOW("低风险"),
        MEDIUM("中风险"),
        HIGH("高风险"),
    }

    internal data class ExploitOpportunity(
        val id: String,
        val title: String,
        val detail: String,
        /** 依据哪些探测字段推出这条结论，供核对与调试。 */
        val basis: String,
        val feasibility: Feasibility,
        val blocker: String?,
        val risk: RiskLevel,
        /** GUI 一键动作的文案；null 表示纯信息项。 */
        val actionLabel: String?,
    )

    internal data class PartitionEntry(
        val name: String,
        /** by-name 节点指向的真实设备；没有箭头时与 name 相同。 */
        val node: String,
        val onActiveSlot: Boolean,
        val onInactiveSlot: Boolean,
    )

    /**
     * 侦查一次。包含 su 实测与画像重探，可能弹 Magisk 授权窗。
     * 探测结果会经 probeNow 写回框架缓存，GUI 卡片与工具档位同步更新。
     */
    fun recon(): ReconReport {
        val profile = PrivilegeProfileStore.probeNow()
        val gaps = profile.gaps.toMutableList()

        val adbEnabled = readGlobalSetting("adb_enabled")
        val wirelessDebugging = readGlobalSetting("adb_wifi_enabled")
        val oemUnlock = readGlobalSetting("oem_unlock_allowed")

        // 设备画像补充：SDK 之外漏洞库还要厂商 / SoC / 补丁级别。
        // 一条命令拿五个属性，避免五次 exec；任一段为空或读不到即未测，
        // 漏洞匹配器把未测算 POSSIBLE，不会静默漏报。
        val getpropResult = exec(
            "getprop ro.build.version.security_patch; getprop ro.product.manufacturer; " +
                "getprop ro.soc.manufacturer; getprop ro.soc.model; getprop ro.board.platform",
            TIMEOUT_MS,
            4 * 1024,
        )
        val propLines: List<String?> = if (getpropResult.ok) {
            val lines = getpropResult.stdout.lineSequence().take(5).toList()
            List(5) { i -> lines.getOrNull(i)?.trim()?.takeIf { it.isNotBlank() } }
        } else {
            gaps += "getprop 读不到（${getpropResult.errorCode.ifBlank { "exit=${getpropResult.exitCode}" }}）；厂商/补丁级别按未测处理"
            List(5) { null }
        }

        // 分区名单：root → Shizuku 通道自动降级，全失败就如实报告读不到。
        val lsPartitions = exec("ls /dev/block/by-name", TIMEOUT_MS, 32 * 1024)
        val partitions: List<String> = if (lsPartitions.ok) {
            lsPartitions.stdout.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != "." && it != ".." }
                .filter { PARTITION_NAME.matches(it) }
                .sorted()
                .toList()
        } else {
            gaps += "分区列表读不到（${lsPartitions.errorCode.ifBlank { "exit=${lsPartitions.exitCode}" }}）；" +
                "by-name 目录通常要 root 或 shell 身份才可见"
            emptyList()
        }

        return ReconReport(
            profile = profile,
            adbEnabled = adbEnabled,
            wirelessDebugging = wirelessDebugging,
            oemUnlockAllowed = oemUnlock,
            securityPatch = propLines[0],
            manufacturer = propLines[1],
            socManufacturer = propLines[2],
            socModel = propLines[3],
            boardPlatform = propLines[4],
            partitions = partitions,
            gaps = gaps,
            probedAtMillis = profile.probedAtMillis,
        )
    }

    /** 详细分区列表：名称 + 真实节点 + 槽位标记。第二项非空表示读取失败原因。 */
    fun listPartitions(): Pair<List<PartitionEntry>, String?> {
        val result = exec("ls -l /dev/block/by-name", TIMEOUT_MS, 64 * 1024)
        if (!result.ok) {
            return emptyList<PartitionEntry>() to result.errorCode.ifBlank { "exit=${result.exitCode}" }
        }
        val slot = PrivilegeProfileStore.current.activeSlot
        val inactiveSuffix = if (slot == "_b") "_a" else "_b"
        val entries = result.stdout.lineSequence().mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            val arrow = trimmed.indexOf(" -> ")
            val name: String
            val node: String
            if (arrow > 0) {
                name = trimmed.substring(0, arrow).trim().split(WHITESPACE).lastOrNull()
                    ?: return@mapNotNull null
                node = trimmed.substring(arrow + 4).trim()
            } else {
                val tokens = trimmed.split(WHITESPACE)
                if (tokens.size < 7) return@mapNotNull null
                name = tokens.last()
                node = name
            }
            if (!PARTITION_NAME.matches(name)) return@mapNotNull null
            PartitionEntry(
                name = name,
                node = node,
                onActiveSlot = slot.isNotBlank() && name.endsWith(slot),
                onInactiveSlot = slot.isNotBlank() && name.endsWith(inactiveSuffix),
            )
        }.sortedBy { it.name }.toList()
        return entries to null
    }

    /** 最近可用的镜像文件（备份目录优先），供写分区时快速填充路径。 */
    fun recentImages(): List<String> {
        val result = exec(
            "ls -t /data/local/tmp/_partition-backup/*.img /data/local/tmp/*.img 2>/dev/null",
            TIMEOUT_MS,
            16 * 1024,
        )
        if (!result.ok) return emptyList()
        return result.stdout.lineSequence()
            .map { it.trim() }
            .filter { it.endsWith(".img") }
            .distinct()
            .take(8)
            .toList()
    }

    /** 读 Settings.Global；键不存在或读取异常返回 null 表示未测。 */
    private fun readGlobalSetting(key: String): Boolean? = runCatching {
        Settings.Global.getInt(context.contentResolver, key)
    }.getOrNull()?.let { it == 1 }

    /** 把侦查结果评成提权机会列表。规则全部静态，每条给来源依据。 */
    fun evaluate(report: ReconReport): List<ExploitOpportunity> {
        val p = report.profile
        val out = mutableListOf<ExploitOpportunity>()

        // ── 1. su 授权 ────────────────────────────────────────
        if (p.suGranted) {
            val persistence = when (p.tier) {
                PrivilegeTier.ROOT_PERSIST -> "持久 root，跨重启保持。"
                PrivilegeTier.ROOT_TEMP -> "属临时 root，重启后失效；持久性要看 boot 是否带补丁。"
                else -> ""
            }
            out += ExploitOpportunity(
                id = "su_grant",
                title = "su 已授权（${p.rootManager}）",
                detail = "实测 uid=${p.suUid}。$persistence",
                basis = "suPresent=${p.suPresent} suGranted=true manager=${p.rootManager}",
                feasibility = Feasibility.DONE,
                blocker = null,
                risk = RiskLevel.LOW,
                actionLabel = null,
            )
        } else if (p.suPresent) {
            out += ExploitOpportunity(
                id = "su_grant",
                title = "放行 su 授权",
                detail = "检测到 su（${p.rootManager.ifBlank { "管理器未知" }}）但本应用未获授权。" +
                    "在管理器中放行后立即升到 ${PrivilegeTier.ROOT_TEMP.label} 或更高档。",
                basis = "suPresent=${p.suPresent} suGranted=false",
                feasibility = Feasibility.READY,
                blocker = null,
                risk = RiskLevel.LOW,
                actionLabel = "打开管理器",
            )
        }

        // ── 2. Shizuku 通道 ───────────────────────────────────
        when {
            p.shizukuBinderAlive && p.shizukuPermissionGranted && p.shellSource.startsWith("shizuku") ->
                out += ExploitOpportunity(
                    id = "shizuku",
                    title = if (p.shellSource == "shizuku_root") "Shizuku root 模式运行中" else "Shizuku ADB 模式运行中",
                    detail = "实测 uid=${p.shellUid}。" + if (p.shellSource == "shizuku_root") {
                        "root 模式借到 uid 0，等价临时 root 通道。"
                    } else {
                        "这是 shell 档：日志、应用控制、系统设置解锁；写分区等 root 操作仍会被拒。"
                    },
                    basis = "shellSource=${p.shellSource} shellUid=${p.shellUid}",
                    feasibility = Feasibility.DONE,
                    blocker = null,
                    risk = RiskLevel.LOW,
                    actionLabel = null,
                )
            p.shizukuBinderAlive && !p.shizukuPermissionGranted ->
                out += ExploitOpportunity(
                    id = "shizuku",
                    title = "授予 Shizuku 权限",
                    detail = "Shizuku 服务在跑但还没授权给本应用。授权后立即获得 ADB shell（uid 2000）档：" +
                        "get_logcat、应用控制、用户级系统设置等 SHELL 档工具全部解锁。",
                    basis = "binderAlive=true permissionGranted=false",
                    feasibility = Feasibility.READY,
                    blocker = null,
                    risk = RiskLevel.LOW,
                    actionLabel = "请求授权",
                )
            !p.shizukuBinderAlive && report.wirelessDebugging == true ->
                out += ExploitOpportunity(
                    id = "shizuku",
                    title = "用无线调试拉起 Shizuku",
                    detail = "无线调试已开启。adb 配对连接后执行 Shizuku 的启动指令即可获得 shell 通道，全程不需要 root。",
                    basis = "binderAlive=false wirelessDebugging=true",
                    feasibility = Feasibility.READY,
                    blocker = null,
                    risk = RiskLevel.LOW,
                    actionLabel = "打开开发者选项",
                )
            !p.shizukuBinderAlive ->
                out += ExploitOpportunity(
                    id = "shizuku",
                    title = "开启无线调试后拉起 Shizuku",
                    detail = "Shizuku 服务未运行，无线调试也${if (report.wirelessDebugging == false) "未开启" else "状态未知"}。" +
                        "在开发者选项里打开无线调试，用配对码连接后执行启动指令。",
                    basis = "binderAlive=false wirelessDebugging=${report.wirelessDebugging}",
                    feasibility = Feasibility.PARTIAL,
                    blocker = "需要先开无线调试",
                    risk = RiskLevel.LOW,
                    actionLabel = "打开开发者选项",
                )
        }

        // ── 3. BL / 非活跃槽 boot patch（持久 root 的完整路径）──
        when {
            p.flashLocked && report.oemUnlockAllowed == true ->
                out += ExploitOpportunity(
                    id = "boot_patch",
                    title = "解锁 Bootloader → 修补 boot",
                    detail = "OEM 解锁已允许（oem_unlock_allowed=1）但 BL 仍锁定。解锁后可把 Magisk 修补过的 boot 镜像" +
                        "写入非活跃槽（${p.inactiveSlotPartitions} 个分区可用）实现持久 root。" +
                        "三星设备解锁会清空数据并永久熔断 Knox，慎重考虑。",
                    basis = "flashLocked=true oemUnlockAllowed=true inactiveSlots=${p.inactiveSlotPartitions}",
                    feasibility = Feasibility.PARTIAL,
                    blocker = "解锁 BL 会清数据并触发 Knox 熔断（不可逆）",
                    risk = RiskLevel.HIGH,
                    actionLabel = "打开开发者选项",
                )
            p.flashLocked ->
                out += ExploitOpportunity(
                    id = "boot_patch",
                    title = "Bootloader 锁定",
                    detail = "AVB 锁定中" + if (report.oemUnlockAllowed == false) {
                        "，且 OEM 解锁未开放（常见于运营商版）。"
                    } else {
                        "。"
                    } + "刷机/写 boot 的路被 bootloader 挡死，这不是软件层能绕过的，属于硬件级阻断。",
                    basis = "flashLocked=true oemUnlockAllowed=${report.oemUnlockAllowed}",
                    feasibility = Feasibility.BLOCKED,
                    blocker = "BL 锁定（硬件级）",
                    risk = RiskLevel.HIGH,
                    actionLabel = null,
                )
            !p.flashLocked && p.canWriteBootPartition && p.inactiveSlotPartitions > 0 ->
                out += ExploitOpportunity(
                    id = "boot_patch",
                    title = "修补 boot 写入非活跃槽（持久 root）",
                    detail = "BL 已解锁、boot 可写、非活跃槽有 ${p.inactiveSlotPartitions} 个分区。" +
                        "完整路径：导出当前 boot → Magisk 修补 → 写入非活跃槽 → 切槽重启。" +
                        "完成后本应用升到永久 Root 档，全部 PERSIST 工具解锁。",
                    basis = "flashLocked=false bootOpenable=true inactiveSlots=${p.inactiveSlotPartitions}",
                    feasibility = Feasibility.READY,
                    blocker = null,
                    risk = RiskLevel.HIGH,
                    actionLabel = "导出当前 boot",
                )
            !p.flashLocked && p.inactiveSlotPartitions > 0 ->
                out += ExploitOpportunity(
                    id = "boot_patch",
                    title = "BL 已解锁，boot 可写性未确认",
                    detail = "boot 可写性探测需要 root 身份。拿到任意 root（临时也算）后回来重新侦查，" +
                        "即可确认持久 root 路径是否走得通。",
                    basis = "flashLocked=false bootOpenable=${p.bootPartitionOpenable} tier=${p.tier.id}",
                    feasibility = Feasibility.PARTIAL,
                    blocker = "boot 可写性需要 root 才能测",
                    risk = RiskLevel.HIGH,
                    actionLabel = null,
                )
        }

        // ── 4. 兜底侦察：导出镜像 ─────────────────────────────
        if (p.hasShell && !p.hasFullRoot) {
            out += ExploitOpportunity(
                id = "boot_dump",
                title = "导出 boot 镜像离线分析",
                detail = "没有 root，但 by-name 的可读性因设备而异。在下方分区区对 boot 分区试一次「备份」：" +
                    "读得到就能把镜像拉到 /data/local/tmp，交给电脑端分析修补。",
                basis = "tier=${p.tier.id} shellSource=${p.shellSource}",
                feasibility = Feasibility.PARTIAL,
                blocker = "by-name 节点可读性因设备而异",
                risk = RiskLevel.LOW,
                actionLabel = null,
            )
        }

        // ── 5. SELinux 宽松提示 ───────────────────────────────
        if (!p.selinuxEnforcing && p.hasFullRoot) {
            out += ExploitOpportunity(
                id = "selinux",
                title = "SELinux 处于宽容模式",
                detail = "当前 permissive：所有进程的 SELinux 拒绝都消失，等于少一层防线。" +
                    "这本身不是漏洞，但完成调试后建议在下方 SELinux 区切回 enforcing。",
                basis = "selinuxEnforcing=false tier=${p.tier.id}",
                feasibility = Feasibility.READY,
                blocker = null,
                risk = RiskLevel.MEDIUM,
                actionLabel = null,
            )
        }

        // ── 6. 全阻断兜底 ─────────────────────────────────────
        if (out.none { it.feasibility == Feasibility.READY || it.feasibility == Feasibility.PARTIAL }) {
            out += ExploitOpportunity(
                id = "manual",
                title = "没有可自动推进的提权路径",
                detail = "su 未安装、Shizuku 未运行、BL 锁定。这不是死胡同：下方分区区列出全部 by-name 分区，" +
                    "可手动备份/检查；若有可利用的本地条件（如镜像文件），手动操作依然可用。",
                basis = "综合以上全部评估",
                feasibility = Feasibility.BLOCKED,
                blocker = "所有已知路径都被阻断",
                risk = RiskLevel.LOW,
                actionLabel = null,
            )
        }
        return out
    }

    internal companion object {
        /** by-name 分区名白名单：不含路径分隔符，杜绝拼接注入。 */
        internal val PARTITION_NAME = Regex("[A-Za-z0-9_.@+-]{1,64}")
        internal const val TIMEOUT_MS = 6_000L
        private val WHITESPACE = Regex("\\s+")
    }
}
