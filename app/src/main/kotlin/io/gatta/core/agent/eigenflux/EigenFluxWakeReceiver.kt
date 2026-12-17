package io.gatta.core.agent.eigenflux

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.gatta.core.core.AndroidAgentLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * 闹钟落地后的入口。
 *
 * **必须做三件事，一件都不能省：**
 *
 * 1. **先排下一次**——万一下面哪步崩了，链子还在。
 *    反过来（先跑再排）只要跑的时候抛异常，外循环就永久断了，
 *    而且没有任何人会发现。
 * 2. **跑一轮**：刷新令牌 → 同步 control-context → 拉 feed。
 * 3. **记录结果**：成功/失败原因都要落盘，界面上要能看见。
 *
 * 整个过程有硬超时：[RUN_TIMEOUT_MS]。广播接收器有 ~10 秒的系统预算，
 * 这里用 goAsync 撑开，但**不能无限期**，否则系统会当成卡死。
 */
internal class EigenFluxWakeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != EigenFluxScheduler.ACTION_TICK) return
        val app = context.applicationContext

        // ① 先续上链子。哪怕下面全失败，下一次闹钟还在。
        runCatching {
            EigenFluxScheduler.schedule(app, EigenFluxLoopState.intervalMinutes(app))
        }.onFailure {
            AndroidAgentLogger.warn("EigenFlux 续排失败：${it.javaClass.simpleName}")
        }

        if (!EigenFluxLoopState.enabled(app)) return

        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeout(RUN_TIMEOUT_MS) { runOneCycle(app) }
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                AndroidAgentLogger.warn("EigenFlux 外循环超时（${RUN_TIMEOUT_MS / 1000}s）")
                EigenFluxLoopState.recordRun(app, EigenFluxLoopState.RESULT_OTHER, 0)
            } catch (failure: Throwable) {
                AndroidAgentLogger.error("EigenFlux 外循环异常：${failure.javaClass.simpleName}", failure)
                EigenFluxLoopState.recordRun(app, EigenFluxLoopState.RESULT_OTHER, 0)
            } finally {
                pending.finish()
            }
        }
    }

    /**
     * 一轮实际做的事。
     *
     * **刻意只做「读」**：拉 feed、看有没有人找你。
     * **不发广播、不自动回私信、不加好友**——
     * 即便 `control_context` 里 `auto_comment` 是 true，那是控制台对人的授权，
     * 不是让这台手机在无人看管的时候替人说话。
     */
    private suspend fun runOneCycle(context: Context) {
        val credentials = EigenFluxCredentialStore.load(context)
        if (!credentials.isConfigured) {
            EigenFluxLoopState.recordRun(context, EigenFluxLoopState.RESULT_NO_CREDENTIALS, 0)
            return
        }
        val (_, result) = EigenFluxRepository.loadFeed(context, limit = 5, automated = true)

        // 顺手数一下未读私信。**只看会话列表里的 unread_count，不调 /pm/fetch**：
        // 那个接口一拉就把消息标记为已读，无人值守时替用户“看过”是不对的。
        val unread = runCatching {
            val latest = EigenFluxCredentialStore.load(context)
            val (rotated, convResult) = EigenFluxV2Api.conversations(latest)
            if (rotated.isConfigured && !EigenFluxCredentials.same(latest, rotated)) {
                EigenFluxCredentialStore.save(context, rotated)
            }
            (convResult as? EigenFluxClient.Result.Ok)?.value?.sumOf { it.unreadCount } ?: 0
        }.getOrDefault(0)

        when (result) {
            is EigenFluxClient.Result.Ok -> {
                EigenFluxLoopState.recordRun(
                    context,
                    EigenFluxLoopState.RESULT_OK,
                    result.value.page.items.size,
                    unreadTotal = unread,
                    newItems = result.value.page.items.size,
                )
            }
            is EigenFluxClient.Result.Failure -> {
                val code = when {
                    result.code.contains("AUTH", true) || result.message.contains("401") ->
                        EigenFluxLoopState.RESULT_AUTH
                    result.code.contains("NETWORK", true) -> EigenFluxLoopState.RESULT_NETWORK
                    else -> EigenFluxLoopState.RESULT_OTHER
                }
                EigenFluxLoopState.recordRun(context, code, result.message.length)
            }
        }
    }

    private companion object {
        const val RUN_TIMEOUT_MS = 45_000L
    }
}
