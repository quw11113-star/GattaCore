package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentToolSchema
import org.json.JSONArray
import org.json.JSONObject

/**
 * 工具目录路由层：一次只暴露分组目录，模型按任务用 use_tool_group 解锁具体工具。
 *
 * 目的不是省 schema 字数，而是把「选哪个工具」从一次全表排序，收敛成「这次任务属于哪一类」。
 * 每解锁一组，该组工具在同一任务内持续可见（toolsForRound 只增不减），不重复下发。
 */
internal object AgentToolGroupRouter {
    const val LIST_TOOL_GROUPS = "list_tool_groups"
    const val USE_TOOL_GROUP = "use_tool_group"

    /** 始终可见的核心组：成本低、几乎每个任务都要用，不值得为它多花一次往返。 */
    val CORE_SLOTS: Set<ToolCatalogSlot> = setOf(
        ToolCatalogSlot.CONTEXT,
        ToolCatalogSlot.ASK,
        ToolCatalogSlot.PRIVILEGE,
    )

    internal data class Group(
        val key: String,
        val slot: ToolCatalogSlot,
        val title: String,
        val hint: String,
    )

    val groups: List<Group> = listOf(
        Group(
            "screen",
            ToolCatalogSlot.GESTURE,
            "屏幕与手势",
            "观察当前界面、点击控件、滑动滚动、按系统键；凡是要看屏幕或动手点的地方先解锁这组",
        ),
        Group(
            "input",
            ToolCatalogSlot.TEXT,
            "文本输入与剪贴板",
            "向输入框写文字、粘贴板读写、回车提交；屏幕操作里带打字的任务通常两组一起解锁",
        ),
        Group(
            "device",
            ToolCatalogSlot.DEVICE,
            "设备状态与系统开关",
            "电池内存存储、WiFi 蓝牙飞行模式、亮度音量勿扰、闹钟计时器、装了什么应用；读取和修改系统设置都在这里",
        ),
        Group(
            "web",
            ToolCatalogSlot.WEB,
            "联网检索",
            "搜索公开网页、抓取静态页面正文；不需要登录、不需要 JavaScript 的网页走这组",
        ),
        Group(
            "browser",
            ToolCatalogSlot.BROWSER,
            "浏览器交互",
            "要跑 JavaScript、要登录态、要填表点按钮的动态页面走这组",
        ),
        Group(
            "files",
            ToolCatalogSlot.TERMINAL,
            "文件与命令行",
            "读写文件、列目录、搜内容、跑命令、后台任务；找代码、改源码、看日志、装环境都属于这一类",
        ),
        Group(
            "memory",
            ToolCatalogSlot.MEMORY,
            "长期记忆",
            "跨对话要留下的偏好与事实；只在用户明确要求记住或确认时解锁",
        ),
        Group(
            "skill",
            ToolCatalogSlot.SKILL,
            "技能库",
            "安装、读取、检索 Skill；任务需要现成脚本或专门流程时再解锁",
        ),
        Group(
            "image",
            ToolCatalogSlot.IMAGE,
            "生成图片",
            "按描述出图、参考图改图；用户明确要画东西时才解锁",
        ),
        Group(
            "pc",
            ToolCatalogSlot.PC,
            "电脑端控制",
            "连到同一网络里的电脑上执行命令、读写文件；只在涉及电脑的任务里解锁",
        ),
        Group(
            "broadcast",
            ToolCatalogSlot.EIGENFLUX,
            "对外广播网",
            "EigenFlux 的公开广播与私信；涉及对外发言或查看留言时解锁",
        ),
        Group(
            "relay",
            ToolCatalogSlot.ONION,
            "受限访问中转",
            "经多跳出口取受限站点与 .onion 的正文；常规网页用联网检索那组就够了",
        ),
    )

    fun groupOf(key: String): Group? = groups.firstOrNull { it.key == key }

    fun keyOf(slot: ToolCatalogSlot): String? = groups.firstOrNull { it.slot == slot }?.key

    fun slotOf(key: String): ToolCatalogSlot? = groupOf(key)?.slot

    /** 目录正文；不含任何具体工具的 schema，且隐藏已在设置中关闭的分组。 */
    fun catalogText(allowed: (ToolCatalogSlot) -> Boolean = { true }): String = buildString {
        appendLine("可用工具分组（每组需先用 use_tool_group 解锁，解锁后本任务内持续可用）：")
        for (group in groups) {
            if (!allowed(group.slot)) continue
            appendLine("- ${group.key} · ${group.title}：${group.hint}")
        }
        appendLine()
        append("core · 环境与追问、提权台账：已默认可用，无需解锁。")
    }

    fun declare(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = LIST_TOOL_GROUPS,
                description =
                    "列出可用的工具分组与各自的适用场景。任何任务开始时先调用它，再决定解锁哪一组。" +
                        "它只返回目录，不返回具体工具的 schema。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", JSONObject())
                    .put("additionalProperties", false),
            ),
        )
        tools.put(
            AgentToolSchema.function(
                name = USE_TOOL_GROUP,
                description =
                    "解锁一组或多组工具，之后本任务内这些组的具体工具才会出现在可用列表里。" +
                        "一次任务通常只需要 1 到 3 组；可通过 groups 一次批量解锁以减少往返次数，或用 group 解锁单个分组。" +
                        "key 必须来自 list_tool_groups 返回的列表。核心组无需解锁。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put(
                                "group",
                                JSONObject()
                                    .put("type", "string")
                                    .put("description", "单个分组 key，取自 list_tool_groups 的输出"),
                            )
                            .put(
                                "groups",
                                JSONObject()
                                    .put("type", "array")
                                    .put("items", JSONObject().put("type", "string"))
                                    .put("description", "一次批量解锁多个分组 key，减少往返次数"),
                            ),
                    )
                    .put("required", JSONArray())
                    .put("additionalProperties", false),
            ),
        )
    }
}

/**
 * 把两个路由工具登记进 requirements，让能力投影层认得它们（否则会被当作 UNKNOWN_TOOL 剔除）。
 * 真正的 schema 由 AgentToolCatalog 在目录层模式下单独声明，执行由模型侧拦截处理，
 * 所以这里的 declare 与 execute 都是占位。
 */
internal object AgentToolGroupRouterProvider : AgentToolProvider {
    override val slot: ToolCatalogSlot = ToolCatalogSlot.CONTEXT

    override val requirements: Map<String, LocalToolRequirement> = appToolRequirements(
        AgentToolGroupRouter.LIST_TOOL_GROUPS,
        AgentToolGroupRouter.USE_TOOL_GROUP,
    )

    override fun declare(tools: JSONArray, options: ToolProviderOptions) = Unit

    override fun bind(environment: ToolProviderEnvironment): BoundToolProvider =
        BoundToolProvider { name, _ ->
            io.gatta.core.agent.model.AgentModelClient.ToolResult(
                providerError(
                    "ROUTER_NOT_BOUND",
                    "$name 应在模型侧拦截处理；走到这里说明调用路径异常。",
                ),
            )
        }
}
