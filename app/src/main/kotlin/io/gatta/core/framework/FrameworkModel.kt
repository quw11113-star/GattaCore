package io.gatta.core.framework

import android.content.Context

/**
 * 系统框架管理层的公共模型。
 *
 * 界面只认识这里的类型，不认识 Magisk 或 LSPosed：
 * 新增一种框架（KernelSU、APatch……）只需实现 [FrameworkProvider] 并登记到
 * [FrameworkRegistry]，界面、筛选、确认、重启提示都不用改。
 */

/** 一次扫描得到的某个框架的完整状态。 */
internal data class FrameworkSnapshot(
    val providerId: String,
    val displayName: String,
    val installed: Boolean,
    /** 守护进程是否在运行；无法判断时按 false 处理并在 [error] 里说明。 */
    val running: Boolean,
    val version: String,
    val modules: List<FrameworkModule>,
    /** 非空表示这个框架只能看、不能改，并说明原因。 */
    val readOnlyReason: String? = null,
    /** 非空表示该框架有官方管理器可跳转，值为按钮文字。 */
    val externalManagerLabel: String? = null,
    /** 非空表示扫描失败或不完整。 */
    val error: String? = null,
    val scannedAt: Long = System.currentTimeMillis(),
)

/** 框架下的一个模块。 */
internal data class FrameworkModule(
    /** 在所属框架内唯一，用于下发操作。 */
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val enabled: Boolean,
    val flags: Set<ModuleFlag>,
    /** 当前状态下允许的操作。界面只展示这里列出的，不自行推断。 */
    val actions: List<ModuleAction>,
    /** 作用域（目前仅 LSPosed 有）；null 表示该框架没有这个概念。 */
    val scope: List<String>? = null,
)

/** 模块的附加状态。 */
internal enum class ModuleFlag(val label: String) {
    REMOVE_PENDING("重启后删除"),
    UPDATE_PENDING("待重启更新"),
    INSTALL_PENDING("待重启安装"),
    SKIP_MOUNT("不挂载"),
    WEB_UI("网页界面"),
    HAS_ACTION("操作脚本"),
    ZYGISK("Zygisk"),
    /** 停用或删除可能导致无法开机、丢失 Root 或本应用失效。 */
    CRITICAL("核心"),
}

/** 模块操作。[destructive] 为 true 的操作在界面上需要再点一次确认。 */
internal enum class ModuleAction(
    val label: String,
    val doneText: String,
    val destructive: Boolean,
) {
    ENABLE("启用", "已启用", destructive = false),
    DISABLE("停用", "已停用", destructive = false),
    MARK_REMOVE("重启后删除", "已标记为重启后删除", destructive = true),
    UNDO_REMOVE("撤销删除", "已撤销删除", destructive = false),
}

/** 一次操作的结果。 */
internal data class FrameworkActionOutcome(
    val success: Boolean,
    val message: String,
    /** 操作后重新读取并确认了目标状态。success 且 verified 才算真正完成。 */
    val verified: Boolean = false,
    val requiresReboot: Boolean = false,
    /** 操作后重新读到的模块；用于界面原地更新，不必整页重扫。 */
    val updatedModule: FrameworkModule? = null,
)

/**
 * 一种框架的接入点。
 *
 * 约定：
 * - [scan] 与 [perform] 都是阻塞调用，调用方负责放到 IO 线程。
 * - [perform] 必须在执行后重新读取状态，并在 [FrameworkActionOutcome.verified] 里如实报告；
 *   「命令返回 0」不等于「状态已改变」。
 * - 实现不得把界面传入的字符串直接拼进 Shell；模块 id 必须先经过白名单校验。
 */
internal interface FrameworkProvider {
    val id: String
    val displayName: String

    fun scan(context: Context): FrameworkSnapshot

    fun perform(context: Context, moduleId: String, action: ModuleAction): FrameworkActionOutcome

    /** 跳转到框架自己的管理器。没有管理器的框架保持默认实现。 */
    fun openExternalManager(context: Context): FrameworkActionOutcome =
        FrameworkActionOutcome(success = false, message = "$displayName 没有可跳转的管理器")
}

/** 已接入的框架。新增框架只改这里。 */
internal object FrameworkRegistry {
    val providers: List<FrameworkProvider> = listOf(
        MagiskFrameworkProvider,
        LsposedFrameworkProvider,
    )

    fun byId(id: String): FrameworkProvider? = providers.firstOrNull { it.id == id }
}
