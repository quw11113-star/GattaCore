package io.gatta.core.agent.privilege

import io.gatta.core.agent.tool.AgentToolCatalog
import io.gatta.core.agent.tool.AgentToolCapabilities
import io.gatta.core.agent.tool.AgentToolRequirements
import io.gatta.core.agent.tool.RootRequirement
import org.json.JSONArray
import org.json.JSONObject

/**
 * 降级链审计：把四档权限下的工具目录真实展开一遍，对比差异。
 *
 * 为什么要这个：`project()` 是纯函数，但它依赖的开关有十几个，
 * 光看代码推不出「无 root 时模型到底还能看到几个工具」。
 * 这里直接用当前的真实配置构造四份 capabilities，各 build 一次，
 * 拿到的是运行时同一份逻辑的输出，不是估算。
 *
 * 边界：只读，不执行任何工具，不改系统状态。
 */
internal object DegradeAuditor {

    /** 一次审计的结果。 */
    data class Report(
        val byTier: Map<PrivilegeTier, TierSlice>,
        /** 在某个档位下仍可见、但被声明为需要 root 的工具——这类是漏网，必须为 0。 */
        val leaks: Map<PrivilegeTier, List<String>>,
        /** 执行路径上会直接调用 su 的工具，即使目录里看不到，被硬调用时也要能干净拒绝。 */
        val hardCallRisk: List<String>,

        /**
         * 可见集合完全相同的档位分组。
         *
         * 每组超过一个档位，说明这几档在目录层面根本没有被区分——
         * 模型看到的是同一份工具清单，权限档位只是标签。
         * [实测 2026-11-20] 3.11.75 上 root_temp/root_persist 一组、shell/none 一组。
         */
        val indistinguishable: List<List<PrivilegeTier>> = emptyList(),
    ) {
        data class TierSlice(
            val total: Int,
            val byRequirement: Map<RootRequirement, Int>,
            val hiddenNames: List<String>,
        )
    }

    /**
     * 跑一次审计。
     *
     * [baseCapabilities] 提供除 root 之外的设备条件（无障碍、通知、定位等），
     * 让四档之间的差异只来自权限档位本身。
     */
    fun audit(baseCapabilities: AgentToolCapabilities): Report {
        val tiers = PrivilegeTier.entries
        val slices = linkedMapOf<PrivilegeTier, Report.TierSlice>()
        val leaks = linkedMapOf<PrivilegeTier, List<String>>()

        // 先拿最大集合（永久 root）作为对照基准。
        val full = buildFor(PrivilegeTier.ROOT_PERSIST, baseCapabilities)
        val fullNames = full.names()
        val seenByTier = linkedMapOf<PrivilegeTier, Set<String>>()

        for (tier in tiers.reversed()) {
            val tools = buildFor(tier, baseCapabilities)
            val names = tools.names()
            seenByTier[tier] = names.toSet()
            val byRequirement = names.groupingBy { AgentToolRequirements.rootRequirement(it) }.eachCount()
            slices[tier] = Report.TierSlice(
                total = names.size,
                byRequirement = byRequirement,
                hiddenNames = (fullNames - names).sorted(),
            )
            // 漏网检查：只查「本档拿不到 root，却仍看见 REQUIRED 工具」。
            // 两个历史误报都在这里：
            //   1. 把 PARTIAL 算成泄漏——PARTIAL 的定义就是「有 root 用满配、没 root 用一部分」，
            //      它在无 root 档位出现是设计意图。第一次跑误报 24 条。
            //   2. 对 root_temp / root_persist 也做同一判断——这两档本来就该看见 REQUIRED，
            //      [实测 2026-11-20] 3.11.75 把 27 个 REQUIRED 全标成泄漏，leak_total=54。
            // 正确条件只有一个：该档不具备 root。
            leaks[tier] = when {
                tier.atLeast(PrivilegeTier.ROOT_PERSIST) -> emptyList()
                // 临时 root 看得见 REQUIRED 是设计意图，但看得见 PERSIST 工具就是漏了：
                // 写分区在临时 root 下做，重启就没，比直接拒更难收拾。
                tier.atLeast(PrivilegeTier.ROOT_TEMP) -> names.filter { name ->
                    AgentToolRequirements.rootRequirement(name) == RootRequirement.PERSIST
                }.sorted()
                else -> names.filter { name ->
                    val requirement = AgentToolRequirements.rootRequirement(name)
                    requirement == RootRequirement.REQUIRED || requirement == RootRequirement.PERSIST
                }.sorted()
            }
        }

        return Report(
            byTier = slices,
            leaks = leaks,
            hardCallRisk = HARD_SU_CALLERS,
            indistinguishable = seenByTier.entries
                .groupBy({ it.value }, { it.key })
                .values
                .filter { it.size > 1 }
                .map { it.toList() },
        )
    }

    /** 用指定档位构造一份 capabilities，其余条件沿用 [base]。 */
    private fun buildFor(
        tier: PrivilegeTier,
        base: AgentToolCapabilities,
    ): JSONArray = AgentToolCatalog.build(
        terminalTools = true,
        browserTools = true,
        deviceDirectTools = true,
        deviceSensitiveReadTools = true,
        deviceSensitiveActionTools = true,
        skillGitHubDiscovery = true,
        skillGitHubInstall = true,
        memoryTools = true,
        memoryWritable = true,
        capabilities = base.copy(
            rootAvailable = tier.atLeast(PrivilegeTier.ROOT_TEMP),
            tier = tier,
        ),
        localWebSearch = true,
        pcTools = true,
        eigenFluxTools = true,
    )

    private fun JSONArray.names(): List<String> = buildList {
        for (index in 0 until length()) {
            runCatching {
                add(getJSONObject(index).getJSONObject("function").getString("name"))
            }
        }
    }

    /**
     * 执行路径上直接依赖 su 的工具名。
     *
     * 这些即使不在目录里，只要 history 里残留旧的 tool_call 就可能被重新发起，
     * 所以它们必须有一条「无 root 时干净返回错误码」的路径，不能抛异常。
     * 清单来源：AgentLocalTools.executeLocal 的 when 分支 + RootShellDeviceController 内部调用。
     */
    private val HARD_SU_CALLERS = listOf(
        "terminal", "terminal_job", "terminal_daemon",
        "read_file", "write_file", "edit_file", "list_directory", "stat_file",
        "glob_files", "grep_files", "read_image",
        "observe_screen", "tap", "tap_area", "tap_element",
        "long_press", "long_press_element", "swipe", "scroll", "scroll_element",
        "type_text", "press_key", "open_system_panel",
        "get_logcat", "set_setting", "set_device_state", "app_state_control",
        "top_memory_apps", "top_storage_apps", "wifi_credentials",
    )

    /** 跑一次审计并直接返回 JSON，避免扩展函数跨作用域调用的问题。 */
    fun auditJson(baseCapabilities: AgentToolCapabilities): String =
        audit(baseCapabilities).toJson()

    /** 把报告转成可直接交给模型的 JSON。 */
    fun Report.toJson(): String {
        val root = JSONObject()
        byTier.forEach { (tier, slice) ->
            root.put(
                tier.id,
                JSONObject()
                    .put("visible_tools", slice.total)
                    .put(
                        "by_requirement",
                        JSONObject().also { obj ->
                            slice.byRequirement.forEach { (req, count) -> obj.put(req.name, count) }
                        },
                    )
                    .put("hidden_count", slice.hiddenNames.size)
                    .put("hidden_sample", JSONArray(slice.hiddenNames.take(40))),
            )
        }
        val leakObj = JSONObject()
        leaks.forEach { (tier, names) ->
            leakObj.put(tier.id, JSONArray(names))
        }
        return JSONObject()
            .put("ok", true)
            .put("tiers", root)
            .put("leaks", leakObj)
            .put("leak_total", leaks.values.sumOf { it.size })
            .put(
                "indistinguishable",
                JSONArray(indistinguishable.map { group -> JSONArray(group.map { it.id }) }),
            )
            .put("hard_su_callers", JSONArray(hardCallRisk))
            .put(
                "note",
                "visible_tools 是该档位下模型真实能看到的工具数；hidden 是相对永久 root 少掉的；" +
                    "leaks 只在拿不到 root 的档位统计，非空表示 REQUIRED 工具漏进了目录；" +
                    "indistinguishable 是权限档位没有真正分层的证据。",
            )
            .toString()
    }
}
