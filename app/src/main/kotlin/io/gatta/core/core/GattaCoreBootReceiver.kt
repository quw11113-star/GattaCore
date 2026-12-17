package io.gatta.core.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.gatta.core.core.boot.GattaCoreAnchorService
import io.gatta.core.core.boot.GattaCoreResumeAfterInstall

/** User-space boot boundary; never implies system_server, SystemUI, Zygote, or kernel integration. */
class GattaCoreBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return
        runCatching { GattaCoreAnchorService.start(context, action) }
            .onFailure {
                AndroidAgentLogger.warn(
                    "Gatta Core boot anchor start failed: type=${it.javaClass.simpleName}",
                )
            }
        // EigenFlux 外循环：闹钟不跨重启存活，开机 / 解锁 / 升级后必须补排一次。
        // 三个 action 都覆盖，因为 USER_UNLOCKED 才是真正能跑网络的时候。
        runCatching {
            if (io.gatta.core.agent.eigenflux.EigenFluxLoopState.enabled(context)) {
                io.gatta.core.agent.eigenflux.EigenFluxScheduler.schedule(
                    context,
                    io.gatta.core.agent.eigenflux.EigenFluxLoopState.intervalMinutes(context),
                )
            }
        }.onFailure {
            AndroidAgentLogger.warn("EigenFlux 开机补排失败：${it.javaClass.simpleName}")
        }
        // 包被替换（安装/更新）之后，把界面拉回来续上之前的任务。
        // 只在 MY_PACKAGE_REPLACED 时做，开机不拉界面——用户不需要被强制弹窗。
        if (action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            runCatching { GattaCoreResumeAfterInstall.onPackageReplaced(context) }
                .onFailure {
                    AndroidAgentLogger.warn(
                        "Gatta Core resume after install failed: type=${it.javaClass.simpleName}",
                    )
                }
        }
        context.sendBroadcast(
            Intent(ACTION_CORE_BOOT_COMPLETED)
                .setPackage(context.packageName)
                .putExtra("source", action),
        )
    }

    companion object {
        const val ACTION_CORE_BOOT_COMPLETED = "io.gatta.core.GATTA_CORE_BOOT_COMPLETED"
        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_USER_UNLOCKED,
        )
    }
}
