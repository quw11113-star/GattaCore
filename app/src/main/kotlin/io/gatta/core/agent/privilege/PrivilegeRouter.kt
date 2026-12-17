package io.gatta.core.agent.privilege

import org.json.JSONObject

/**
 * 能力路由：把「要做什么」映射到「用哪种身份做」，并在权限不足时给出降级方案。
 *
 * 这是 L1 + L2 的核心——框架不再问「有没有 root」，
 * 而是问「这件事需要哪一档，我现在在哪一档，差多少，能不能换个做法」。
 */
internal object PrivilegeRouter {

    /** 降级策略。 */
    /**
     * 降级策略。
     *
     * 只有两种结果：能做，或不能做。
     * 曾经有第三种 Degraded——「降一档也能做，只是拿到的信息少一点」——
     * 但底下从来没有一行实现，工具要么按 root 干要么直接失败。
     * 留给模型的假承诺会被当真，模型照着试一遍再回来，白烧一轮。删掉。
     */
    sealed interface Plan {
        /** 当前档位够用，直接执行。 */
        data class Direct(val tier: PrivilegeTier) : Plan

        /** 完全做不了，附原因。 */
        data class Blocked(val required: PrivilegeTier, val current: PrivilegeTier, val reason: String) : Plan
    }

    /**
     * 判断某个操作需要哪一档。
     *
     * 这里看的不是工具名白名单，而是操作性质——同一个工具在不同参数下需要的权限不同
     * （read_file 读自己沙盒 vs 读 /data/data 下别的应用）。
     */
    fun requirementOf(operation: Operation): PrivilegeTier = when (operation) {
        // 只需要 App 自身权限
        Operation.ReadOwnSandbox,
        Operation.ReadSharedStorage,
        Operation.WriteSharedStorage,
        Operation.NetworkAccess,
        Operation.CalendarAccess,
        Operation.NotificationAccess,
        Operation.UiAutomation,
        -> PrivilegeTier.NONE

        // shell 就能做
        Operation.RunShellCommand,
        Operation.PackageQuery,
        Operation.SettingRead,
        Operation.SettingWriteUserScope,
        Operation.DumpsysRead,
        -> PrivilegeTier.SHELL

        // 必须完整 root
        Operation.ReadOtherAppData,
        Operation.ReadProtectedDatabase,
        Operation.SettingWriteGlobal,
        Operation.BlockDeviceRead,
        Operation.KernelModuleLoad,
        Operation.SelinuxContextSwitch,
        Operation.SendSignalToOtherUid,
        -> PrivilegeTier.ROOT_TEMP

        // 必须永久 root
        Operation.BlockDeviceWrite,
        Operation.SystemPartitionWrite,
        Operation.InactiveSlotPatch,
        Operation.PersistRootInstall,
        -> PrivilegeTier.ROOT_PERSIST
    }
    /**
     * 工具名 + 参数到操作性质。
     *
     * 认不出来的返回 null，上层退回档位判据——这里只负责把已经知道属于哪一类的操作
     * 接进路由，不猜没登记的语义。
     */
    fun operationFor(name: String, arguments: JSONObject): Operation? {
        val path = arguments.optString("path").trim().replace("\\", "/")
        return when (name) {
            "write_file", "edit_file" -> when {
                path.startsWith("/dev/block/") -> Operation.BlockDeviceWrite
                isSystemRootPath(path) -> Operation.SystemPartitionWrite
                else -> null
            }
            "read_file", "list_directory" ->
                if (path.startsWith("/data/data/") || path.startsWith("/data/user/")) {
                    Operation.ReadOtherAppData
                } else {
                    null
                }
            "set_setting" ->
                if (arguments.optString("namespace") == "global") {
                    Operation.SettingWriteGlobal
                } else {
                    Operation.SettingWriteUserScope
                }
            "get_logcat", "top_memory_apps" -> Operation.DumpsysRead
            "terminal", "app_state_control" -> Operation.RunShellCommand
            "observe_screen", "tap", "swipe", "type_text" -> Operation.UiAutomation
            else -> null
        }
    }

    /** 系统分区根：写这些位置等于改系统，只有跨重启还在才谈得上「改对了」。 */
    private val systemRoots = listOf(
        "/system", "/system_ext", "/vendor", "/product", "/odm", "/boot", "/apex",
        "/vendor_dlkm", "/odm_dlkm", "/system_dlkm", "/cust",
        "/my_bigball", "/my_stock", "/my_heytap", "/my_carrier", "/my_company", "/my_preload",
    )

    fun isSystemRootPath(path: String): Boolean =
        path == "/proc/bootconfig" || systemRoots.any { path == it || path.startsWith(it + "/") }

    /** 核心入口：给定操作与当前画像，决定怎么做。 */
    fun route(operation: Operation, profile: PrivilegeProfile): Plan {
        val required = requirementOf(operation)
        if (profile.tier.atLeast(required)) return Plan.Direct(profile.tier)
        return blocked(required, profile, reasonFor(operation, profile))
    }

    /**
     * 为什么不够，写清楚。
     *
     * 这段话是给模型看的，目的是让它知道该去补哪一段，而不是反复重试同一个动作。
     * 每一条都说的是「这条路为什么走不通」，不是「你还能怎么绕」——
     * 绕法要么真的存在（那就该实现成工具），要么不存在（那就不该提）。
     */
    private fun reasonFor(operation: Operation, profile: PrivilegeProfile): String {
        val required = requirementOf(operation)
        return when (operation) {
            Operation.ReadOtherAppData ->
                "读取其他应用私有目录需要完整 root；shell 下 run-as 只对 debuggable 目标有效"

            Operation.ReadProtectedDatabase ->
                "受保护数据库需要 root；content provider 只暴露它声明过的字段"

            Operation.SettingWriteGlobal ->
                "写 global 设置项需要 root；shell 只能改其中一部分"

            Operation.BlockDeviceRead ->
                "读块设备需要 root；shell 下多数 by-name 节点仍被 SELinux 拦截"

            Operation.BlockDeviceWrite,
            Operation.SystemPartitionWrite,
            Operation.InactiveSlotPatch,
            Operation.PersistRootInstall ->
                "写块设备与打非活跃槽分区必须永久 root；当前${profile.tier.label}" +
                    if (profile.isTemporaryOnly) "，临时 root 的写入不会跨重启保持" else ""

            Operation.KernelModuleLoad ->
                "加载内核模块需要完整 root；当前${profile.tier.label}"

            Operation.SelinuxContextSwitch ->
                "切换 SELinux 上下文需要完整 root"

            Operation.SendSignalToOtherUid ->
                "向其他 uid 发信号需要完整 root"

            else -> "当前${profile.tier.label}不足，需要${required.label}"
        }
    }

    private fun blocked(
        required: PrivilegeTier,
        profile: PrivilegeProfile,
        reason: String,
    ): Plan = Plan.Blocked(required, profile.tier, reason)

    /** 可执行的操作全集；新增能力时在这里加一项，编译器会逼你在 [requirementOf] 里表态。 */
    internal enum class Operation {
        // App 自身权限
        ReadOwnSandbox,
        ReadSharedStorage,
        WriteSharedStorage,
        NetworkAccess,
        CalendarAccess,
        NotificationAccess,
        UiAutomation,

        // shell 档
        RunShellCommand,
        PackageQuery,
        SettingRead,
        SettingWriteUserScope,
        DumpsysRead,

        // 完整 root
        ReadOtherAppData,
        ReadProtectedDatabase,
        SettingWriteGlobal,
        BlockDeviceRead,
        KernelModuleLoad,
        SelinuxContextSwitch,
        SendSignalToOtherUid,

        // 永久 root
        BlockDeviceWrite,
        SystemPartitionWrite,
        InactiveSlotPatch,
        PersistRootInstall,
        ;
    }
}
