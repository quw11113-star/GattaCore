package io.gatta.core.bus

/** 模块在当前目标包内的处理结果。 */
internal enum class BusModuleStatus {
    INSTALLED,
    FAILED,
    SKIPPED,
    /** 已被用户关闭，未尝试安装。 */
    DISABLED,
}

/** 单个模块在单个目标包内的结果。 */
internal data class BusModuleResult(
    val moduleId: String,
    val displayName: String,
    val version: String,
    val targetPackage: String,
    val status: BusModuleStatus,
    val detail: String? = null,
)

/** 一次完整安装的汇总。 */
internal data class BusInstallReport(
    val targetPackage: String,
    val results: List<BusModuleResult>,
) {
    val installedCount: Int get() = results.count { it.status == BusModuleStatus.INSTALLED }
    val failedCount: Int get() = results.count { it.status == BusModuleStatus.FAILED }
    val skippedCount: Int get() = results.count { it.status == BusModuleStatus.SKIPPED }
    val disabledCount: Int get() = results.count { it.status == BusModuleStatus.DISABLED }

    fun summary(): String =
        "bus[$targetPackage] installed=$installedCount failed=$failedCount " +
            "skipped=$skippedCount disabled=$disabledCount"
}

/**
 * 供管理界面消费的只读快照。
 *
 * [moduleEnabled] 为 null 表示该模块未显式配置，按 manifest 的默认值处理。
 */
internal data class BusSnapshot(
    val results: List<BusModuleResult>,
    val moduleEnabled: Map<String, Boolean>,
)
