package io.gatta.core.agent.tool

import android.content.Context
import io.gatta.core.agent.privilege.PrivilegeProfile
import io.gatta.core.agent.privilege.PrivilegeProfileStore
import io.gatta.core.agent.privilege.PrivilegeTier
import io.gatta.core.agent.privilege.ShizukuBridge
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.core.AgentLogger
import org.json.JSONObject

/** Common privilege guard; used before dispatch and when normalizing provider denials. */
internal class ToolExecutionPrivilegeBoundary(
    private val context: Context,
    private val logger: AgentLogger,
) {
    /**
     * 执行期特权失败的统一改写（P1-3 那条规矩的落点之一）。
     *
     * 前置判据能保证「被拒时」形状一致，但判据放行之后执行层仍会失败：
     * su 被撕、Shizuku 通道断、借到的身份不对。底层回的是裸的
     * ROOT_REQUIRED / SHELL_DENIED / SHIZUKU_UNAVAILABLE，只有 code + message，
     * 没有 required_tier / current_tier / hint。模型拿到这种回执，
     * 既看不出差哪一档，也没法决定是该换个做法还是该等授权。
     *
     * 这里不改判定，只改说法：判据仍然由 rootDenied 决定，
     * 被改写的只是「已经失败了，怎么把失败讲清楚」。
     * __P13_EXEC_NORMALIZE__
     */
    fun normalizeExecutionPrivilegeDenial(
        toolCall: AgentModelClient.ToolCall,
        result: AgentModelClient.ToolResult,
    ): AgentModelClient.ToolResult {
        if (result.content.isBlank()) return result
        val arguments = runCatching {
            JSONObject(toolCall.argumentsJson.ifBlank { "{}" })
        }.getOrDefault(JSONObject())
        val profile = runCatching { resolvePrivilegeProfile(toolCall.name, arguments) }
            .getOrDefault(PrivilegeProfileStore.current)
        val rewritten = AgentToolRequirements.normalizeExecutionDenial(
            name = toolCall.name,
            arguments = arguments,
            profile = profile,
            raw = result.content,
        ) ?: return result
        return result.copy(content = rewritten)
    }

    /**
     * 执行边界用的实时权限画像。
     *
     * 三段拼起来，各有各的理由：
     * 1. root 段读缓存。探测要跑 su，在未授权设备上会弹面具窗；每轮对话都探会把整轮拖死。
     * 2. Shizuku 段每次现查。用户随时可能在 Shizuku 应用里把授权关掉，缓存里那句
     *    「已授权」就成了谎话——这种谎话比慢更贵。
     * 3. 只有 ROOT_TEMP / ROOT_PERSIST 级的工具、且缓存已过期时，才真的重探一次。
     *    这一类工具重探失败就是确定的失败，不做一次实测等于拿十分钟前的旧结论下判断。
     */
    fun resolvePrivilegeProfile(toolName: String, arguments: JSONObject): PrivilegeProfile {
        val cached = PrivilegeProfileStore.current
        val required = AgentToolRequirements.effectiveRequiredTier(toolName, arguments)
        val needsRoot = required.level >= PrivilegeTier.ROOT_TEMP.level

        // App 权限级的工具与 tier 无关，不必为了它去 ping binder。
        if (required == PrivilegeTier.NONE && cached.tier != PrivilegeTier.NONE) return cached

        // 两个重探入口，缺一不可：
        // 1. 本次工具需要的档位缓存里不够（isFreshFor）——面向「这次要干活」。
        // 2. 缓存比本进程见过的最高档低（shouldRetryDegraded）——面向「整体掉档了」。
        // 第 2 条是必须的：降级后 REQUIRED 工具会从工具目录消失，模型连调用机会都没有，
        // 只剩 PARTIAL 工具还会被调用，而它们的 required 恒为 NONE、永远算达标。
        // 只留第 1 条时，自愈入口被目录投影掐死，只能靠用户手点「重新探测」。
        val needsProbe = PrivilegeProfileStore.shouldRetryDegraded() ||
            (needsRoot && !PrivilegeProfileStore.isFreshFor(required))
        val base = if (needsProbe) {
            runCatching { PrivilegeProfileStore.probeNow(logger) }.getOrDefault(cached)
        } else {
            cached
        }

        val live = runCatching { ShizukuBridge.status() }.getOrNull()
        // 通道信息与档位一起合。以前只合 shell 描述字段，tier 仍是缓存值，
        // 于是「Shizuku 已给 uid 2000」而档位停在下一次探测那一刻的 none，
        // 判据按 none 走，SHELL 档工具整批被误拒。
        val merged = if (live != null) base.mergedWithLive(live) else base
        return merged.withEscalation(context)
    }

}
