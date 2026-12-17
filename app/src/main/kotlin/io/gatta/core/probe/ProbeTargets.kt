package io.gatta.core.probe

/**
 * 已声明的检查点清单。
 *
 * 新增组件时，在这里登记一行，再到它的代码里用 [ProbeRuntime.run] 包住要观测的那一句，
 * 界面上就会自动出现这个检查点——UI 不需要改。
 */
internal object ProbeTargets {

    val frameworkRootShell = ProbeTarget(
        id = "framework.root_shell",
        label = "Root 命令",
        description = "框架管理页每次执行 Root 命令时经过这里，可观察退出码与耗时",
        params = listOf("脚本长度", "超时"),
    )

    val magiskScan = ProbeTarget(
        id = "framework.magisk_scan",
        label = "Magisk 扫描",
        description = "读取 /data/adb/modules 的整轮扫描",
        params = listOf("超时"),
    )

    val lsposedSnapshot = ProbeTarget(
        id = "framework.lsposed_snapshot",
        label = "LSPosed 快照",
        description = "把 LSPosed 数据库读成副本的过程",
        params = listOf("超时"),
    )

    val all: List<ProbeTarget> = listOf(
        frameworkRootShell,
        magiskScan,
        lsposedSnapshot,
    )

    fun byId(id: String): ProbeTarget? = all.firstOrNull { it.id == id }
}
