package io.gatta.core.bus

/** 总线事件基类。全部为进程内事件，不跨进程传播。 */
internal sealed interface BusEvent {

    /** 单模块在某目标包内安装成功。 */
    data class ModuleInstalled(
        val moduleId: String,
        val targetPackage: String,
    ) : BusEvent

    /** 单模块安装抛异常。其它模块继续处理。 */
    data class ModuleFailed(
        val moduleId: String,
        val targetPackage: String,
        val errorType: String,
        val message: String?,
    ) : BusEvent

    /** 单模块被跳过：依赖缺失、版本不符或用户关闭。 */
    data class ModuleSkipped(
        val moduleId: String,
        val targetPackage: String,
        val reason: String,
    ) : BusEvent

    /** 某进程内全部模块处理完毕。 */
    data class BusReady(
        val targetPackage: String,
        val installed: Int,
        val failed: Int,
        val skipped: Int,
    ) : BusEvent
}
