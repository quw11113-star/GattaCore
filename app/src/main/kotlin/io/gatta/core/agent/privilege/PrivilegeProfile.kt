package io.gatta.core.agent.privilege

/**
 * 权限等级。框架里所有「能不能做」的判断最终都落到这一档上，
 * 而不是布尔值 `hasRoot`。
 *
 * 为什么必须是四档而不是布尔：换机后最常见的状态不是「有 root / 没 root」，
 * 而是「能跑 adb shell 但不能写 block 设备」「能临时 root 但重启就掉」。
 * 用一个布尔值描述这些状态，上层只能二选一，要么把能做十件事当成能做一百件事，
 * 要么把能做五件事当成只能做零件事。
 */
internal enum class PrivilegeTier(
    val level: Int,
    val id: String,
    val label: String,
) {
    /** App 自己的 uid，只能碰自己沙盒与已授权共享存储。 */
    NONE(0, "none", "应用权限"),

    /** adb shell（uid 2000）或等价的 shell 权限来源，如 Shizuku 授权。 */
    SHELL(1, "shell", "ADB shell"),

    /** 完整 root，但只在本次启动内有效，重启丢失。 */
    ROOT_TEMP(2, "root_temp", "临时 Root"),

    /** 完整 root 且可跨重启保持。 */
    ROOT_PERSIST(3, "root_persist", "永久 Root"),
    ;

    fun atLeast(other: PrivilegeTier): Boolean = level >= other.level

    companion object {
        fun fromId(id: String): PrivilegeTier =
            entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) } ?: NONE
    }
}

/** 启动链的校验状态，直接读 ro.boot.* 与 vbmeta 头，不做推断。 */
internal enum class BootIntegrity(val id: String, val label: String) {
    GREEN("green", "已锁定，AVB 强校验"),
    YELLOW("yellow", "已锁定，自定义密钥"),
    ORANGE("orange", "已解锁，AVB 宽松"),
    RED("red", "校验失败"),
    UNKNOWN("unknown", "未知"),
    ;

    val isUnlocked: Boolean get() = this == ORANGE || this == RED

    companion object {
        fun fromState(raw: String): BootIntegrity =
            entries.firstOrNull { it.id.equals(raw.trim(), ignoreCase = true) } ?: UNKNOWN
    }
}

/**
 * 一次能力探测的完整结果。
 *
 * 全部字段只读采集，不改任何系统状态。模块化写在同一个 data class 里，
 * 是为了让「计划」与「能不能做」用同一个对象判断，避免上层各处重新 getprop。
 */
internal data class PrivilegeProfile(
    /** 最终认定的权限等级，由 su 实测与 shell 可用性联合得出。 */
    val tier: PrivilegeTier = PrivilegeTier.NONE,

    // ── su 来源 ──────────────────────────────────────────────
    val suPresent: Boolean = false,
    val suGranted: Boolean = false,
    /** 实测 su 拿到的 uid，-1 表示未测或失败。 */
    val suUid: Int = -1,
    /** Root 管理器的名字，如 magisk / kernelsu / apatch / unknown。 */
    val rootManager: String = "none",

    // ── shell 来源 ───────────────────────────────────────────
    /**
     * shell 档是谁给的：shizuku / adb / none。
     *
     * 单独记这一项，是因为「有 shell」和「有 root」是两条独立的路。
     * 换机后最多的情况是：没 root，但有 Shizuku。
     */
    val shellSource: String = "none",
    /** 实测 shell 通道拿到的 uid，2000 才算真的借到了 shell，-1 表示未测。 */
    val shellUid: Int = -1,
    val shizukuBinderAlive: Boolean = false,
    val shizukuPermissionGranted: Boolean = false,
    val shizukuVersion: Int = 0,

    // ── 启动与校验 ────────────────────────────────────────────
    val verifiedBootState: BootIntegrity = BootIntegrity.UNKNOWN,
    val flashLocked: Boolean = false,
    val warrantyBit: Int = -1,
    val vbmetaDeviceState: String = "",
    val activeSlot: String = "",
    /** by-name 下存在的 _b 分区数，0 表示单槽设备或无 A/B。 */
    val inactiveSlotPartitions: Int = 0,

    // ── 内核 ──────────────────────────────────────────────────
    val kernelRelease: String = "",
    val pageSize: Int = 0,
    /** kptr_restrict，2 表示 /proc/kallsyms 里地址全被抹成 0。 */
    val kptrRestrict: Int = -1,
    val dmesgRestrict: Int = -1,
    val kallsymsLines: Int = 0,
    val kallsymsHasRealAddresses: Boolean = false,
    val loadedModules: Int = 0,

    // ── SELinux 与可写性 ──────────────────────────────────────
    val selinuxEnforcing: Boolean = false,
    val selinuxContext: String = "",
    /** 能否以当前身份打开活跃槽 boot 分区写入；只做 open 探测，不写数据。 */
    val bootPartitionOpenable: Boolean = false,

    // ── 构建 ──────────────────────────────────────────────────
    val buildFingerprint: String = "",
    val buildType: String = "",
    val debuggable: Boolean = false,
    val sdkInt: Int = 0,

    val probedAtMillis: Long = 0L,
    /** 探测过程中失败或跳过的项，用于报告时区分「不支持」与「没测」。 */
    val gaps: List<String> = emptyList(),
) {
    /** 完整 root：能写块设备、能改系统分区。 */
    val hasFullRoot: Boolean get() = tier.atLeast(PrivilegeTier.ROOT_TEMP)

    /** 至少能跑 shell 命令（root 或 Shizuku/adb 均可）。 */
    val hasShell: Boolean get() = shellSource != "none" || tier.atLeast(PrivilegeTier.SHELL)

    /** 能碰非活跃槽分区的前提：完整 root + A/B 双槽。 */
    val canTouchInactiveSlot: Boolean
        get() = hasFullRoot && inactiveSlotPartitions > 0

    /** 能否尝试写 boot 分区（等价于安装持久 root 的前提）。 */
    val canWriteBootPartition: Boolean
        get() = hasFullRoot && bootPartitionOpenable

    /** 能否尝试加载内核模块；kptr 受限时成功率显著降低但不为零。 */
    val canAttemptKernelModule: Boolean
        get() = hasFullRoot

    /** 临时 root 是否只能靠重启后重新提权维持。 */
    val isTemporaryOnly: Boolean
        get() = tier == PrivilegeTier.ROOT_TEMP

    /** 一句话摘要，给界面和日志用。 */
    /**
     * 把现场通道状态合进来，重算档位。
     *
     * 缓存里的 tier 是「上次探测那一刻的结论」。Shizuku 是在 App 之外被启动和授权的，
     * 用户随时可能在我们探测完之后打开它。这时缓存说 NONE，现场却已经有 uid 2000 的通道。
     * [实测 2026-11-21] 只关 Magisk 授权、只给 Shizuku ADB 通道，status 报 shizuku/uid=2000，
     * 而 tier 依然是 none，get_logcat 直接被判成 PRIVILEGE_INSUFFICIENT 拒掉。
     *
     * 合并只往上抬、不往下掉：root 段的结论保留，因为 su 的实际授权状态只能由探测拿到；
     * 往下掉会让缓存里的 ROOT_PERSIST 在 Shizuku 停掉时被误降，而 root 其实还在。
     */
    fun mergedWithLive(shizuku: ShizukuBridge.Status): PrivilegeProfile {
        val liveSource = when {
            shizuku.usable && shizuku.uid == 0 -> "shizuku_root"
            shizuku.usable -> "shizuku"
            else -> "none"
        }
        val nextTier = when {
            tier.atLeast(PrivilegeTier.SHELL) -> tier
            // shizuku root 模式借的是 uid 0，等价于临时 root 的通道能力。
            liveSource == "shizuku_root" -> PrivilegeTier.ROOT_TEMP
            liveSource == "shizuku" -> PrivilegeTier.SHELL
            else -> tier
        }
        return copy(
            tier = nextTier,
            shellSource = if (liveSource != "none") {
                liveSource
            } else if (shellSource.startsWith("shizuku")) {
                // 缓存说是 Shizuku 给的身份，现在拿不到了，就如实降回 none。
                "none"
            } else {
                shellSource
            },
            shellUid = if (shizuku.usable) shizuku.uid else shellUid,
            shizukuBinderAlive = shizuku.binderAlive,
            shizukuPermissionGranted = shizuku.permissionGranted,
            shizukuVersion = shizuku.version,
        )
    }

    /**
     * 把受管提权通道叠到画像上。
     *
     * 漏洞提权拿到的身份多半既没有 su 也没有 Shizuku：探测层看不见它，
     * 于是「手上确实有 uid 0」和「所有需要 root 的工具都被拒」可以同时成立。
     * 这里读台账，把校验通过且租约未过期的通道折算成档位抬上去。
     *
     * 三条纪律：
     * - 只抬不降：探测到的东西比台账更权威，台账没有资格把 su 的结论降下去；
     * - 只认已校验：登记过但没 verify 的通道不抬档，避免「写进表里就当自己有 root」；
     * - 来源写进 rootManager=escalation，报告里一眼能看出这个档不是 su 给的。
     */
    fun withEscalation(context: android.content.Context?): PrivilegeProfile {
        if (context == null) return this
        val managed = runCatching {
            io.gatta.core.agent.privilege.escalation.EscalationLedger.activeTier(context)
        }.getOrNull() ?: return this
        if (managed.level <= tier.level) return this
        return copy(
            tier = managed,
            rootManager = if (rootManager == "none") "escalation" else rootManager,
            suGranted = true,
            suUid = if (managed == PrivilegeTier.SHELL) 2000 else 0,
        )
    }

    fun summary(): String = buildString {
        append(tier.label)
        when {
            rootManager != "none" -> append("（$rootManager）")
            shellSource != "none" -> append("（$shellSource）")
        }
        append(" · ")
        append(verifiedBootState.label)
        if (isTemporaryOnly) append(" · 重启失效")
    }

    companion object {
        val UNKNOWN = PrivilegeProfile()
    }
}
