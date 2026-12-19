package io.gatta.core.agent.tool

import org.json.JSONArray
import org.json.JSONObject
import io.gatta.core.agent.context.PersonalSearchTools
import io.gatta.core.agent.privilege.PrivilegeProfile
import io.gatta.core.agent.privilege.PrivilegeRouter
import io.gatta.core.agent.privilege.PrivilegeProfileStore
import io.gatta.core.agent.privilege.PrivilegeTier

internal enum class RootRequirement {
    /** 完全不需要特权。 */
    NONE,
    /** 有 root 用满配，没 root 也能用 App 权限做一部分。 */
    PARTIAL,
    /** 需要 uid 2000（Shizuku / adb）起步，完整 root 也满足。 */
    SHELL,
    /** 需要完整 root。 */
    REQUIRED,

    /**
     * 需要永久 root：写块设备、写系统分区、打非活跃槽分区、装持久 root。
     *
     * 单独一档而不是并进 REQUIRED，是因为这两件事的后果差一个量级：
     * 临时 root 下写 /dev/block/by-name/boot 会留下一个重启即失效的半成品分区，
     * 比直接拒绝更难收拾。
     */
    PERSIST,
}
internal enum class LsposedRequirement { NONE, OPTIONAL, REQUIRED }

internal enum class ToolSystemAccess { NONE, NOTIFICATIONS, USAGE, LOCATION, CALENDAR_READ, CALENDAR_WRITE }

internal data class LocalToolRequirement(
    val rootRequirement: RootRequirement,
    val lsposedRequirement: LsposedRequirement = LsposedRequirement.NONE,
    val accessibility: Boolean = false,
    val systemAccess: ToolSystemAccess = ToolSystemAccess.NONE,
    val colorOs: Boolean = false,
    val gui: Boolean = false,
    val freshObservation: Boolean = false,
)

/** 展示、模型目录与执行边界共同使用的本地工具能力合同。未登记的工具不能发布。 */
internal object AgentToolRequirements {
    private val definitions = buildMap {
        fun register(root: RootRequirement, vararg names: String) {
            names.forEach { name ->
                check(put(name, LocalToolRequirement(root)) == null) { "Duplicate tool: $name" }
            }
        }
        register(
            RootRequirement.NONE,
            "get_current_context", "search_apps", "launch_app", "open_uri", "browser_use",
            "observe_screen", "release_gui", "tap", "tap_area", "tap_element", "long_press",
            "long_press_element", "swipe", "scroll", "scroll_element", "type_text", "input_text",
            "replace_text", "clear_text", "set_clipboard", "get_clipboard", "paste_text",
            "wait", "wait_for_text", "wait_for_package", "open_system_panel",
            "set_alarm", "set_timer", "device_status", "inspect_app", "media_control", "set_volume",
            "search_notification_history", "recent_app_activity", "app_usage_summary",
            "get_current_location", "get_device_environment",
            "character_memory_get", "character_memory_write",
            "skills_list", "skills_read", "skills_read_resource", "skills_list_curated",
            "skills_inspect_github", "skills_install_from_github",
            // 电脑端控制走 HTTP，不需要手机 Root。
            "pc_ping", "pc_act", "pc_file",
            "pc_glob", "pc_grep", "pc_read", "pc_edit", "pc_patch", "pc_exec",
            // 主动会话交接工具：纯运行时协调，不需要 Root。
            "handoff_session",
            // EigenFlux 走 HTTPS，不需要 Root。十个工具必须全部登记：
            // 未登记的会被 AgentToolCapabilities 判成 UNKNOWN_TOOL 并从目录里剔除，
            // 模型根本看不见——2026-11-13 实测：只登记三个，七个写入/关系工具永远不可用。
            "ef_feed", "ef_profile", "ef_console", "ef_publish", "ef_inbox", "ef_msg_send",
            "ef_friends", "ef_relation_apply", "ef_relation_handle", "ef_profile_update",
            "ef_delete_item", "ef_history",
            // Parent Agent may inspect only its own conversation's detached subagent task results.
            "subagent_tasks", "subagent_task_result",
        )
        register(
            RootRequirement.PARTIAL,
            "press_key", "network_info", "get_setting", "recent_notifications",
            "search_personal_orders",
        )
        /*
         * terminal / terminal_job / terminal_daemon / read_file / write_file / list_directory /
         * read_image / edit_file / stat_file / glob_files / grep_files 这 11 个已迁进
         * TerminalFileToolProvider，权限元数据同处声明处，不再在这里重复登记。
         * 重复登记会让 find() 的两路来源（注册表 / 旧表）给出两份可能不一致的答案。
         */
        register(
            RootRequirement.REQUIRED,
            "top_memory_apps", "top_storage_apps", "wifi_credentials", "read_sms_code",
            "get_logcat", "set_setting", "set_device_state", "app_state_control",
            "list_alarms", "list_active_timers", "get_health_summary", "search_clipboard_history",
            "search_media", "search_audio", "search_recordings", "search_files",
            "search_calendar_events", "search_contacts", "search_call_history", "search_messages",
            "search_downloads", "search_notes", "search_coloros_recordings",
            "search_recording_summaries", "search_system_memories", "search_saved_places",
            "search_qq_chat_images", "search_wechat_chat_images",
        )
        PersonalSearchTools.names.forEach { put(it, LocalToolRequirement(RootRequirement.REQUIRED, colorOs = true)) }
        AgentPhoneToolCatalog.entries.forEach { entry ->
            put(entry.name, LocalToolRequirement(entry.root, colorOs = entry.colorOs,
                systemAccess = if (entry.name.contains("calendar")) {
                    if (entry.write) ToolSystemAccess.CALENDAR_WRITE else ToolSystemAccess.CALENDAR_READ
                } else ToolSystemAccess.NONE))
        }
        put("search_calendar_events", LocalToolRequirement(RootRequirement.PARTIAL, systemAccess = ToolSystemAccess.CALENDAR_READ))
        listOf(
            "observe_screen", "tap", "tap_area", "tap_element", "long_press",
            "long_press_element", "swipe", "scroll", "scroll_element", "type_text", "input_text",
            "replace_text", "clear_text", "paste_text", "press_key", "open_system_panel",
            "wait_for_text", "wait_for_package",
        ).forEach { name -> put(name, getValue(name).copy(accessibility = true)) }
        listOf(
            "observe_screen", "launch_app", "open_uri", "open_system_panel",
            "wait", "wait_for_text", "wait_for_package", "set_clipboard", "get_clipboard",
        ).forEach { name -> put(name, getValue(name).copy(gui = true)) }
        listOf(
            "tap", "tap_area", "tap_element", "long_press", "long_press_element", "swipe",
            "scroll", "scroll_element", "type_text", "input_text", "replace_text", "clear_text",
            "paste_text", "press_key",
        ).forEach { name -> put(name, getValue(name).copy(gui = true, freshObservation = true)) }
        mapOf(
            "recent_notifications" to ToolSystemAccess.NOTIFICATIONS,
            "search_notification_history" to ToolSystemAccess.NOTIFICATIONS,
            "search_personal_orders" to ToolSystemAccess.NOTIFICATIONS,
            "recent_app_activity" to ToolSystemAccess.USAGE,
            "app_usage_summary" to ToolSystemAccess.USAGE,
            "get_current_location" to ToolSystemAccess.LOCATION,
        ).forEach { (name, access) -> put(name, getValue(name).copy(systemAccess = access)) }
        listOf(
            "search_notes", "search_coloros_recordings", "search_recording_summaries",
            "search_system_memories", "search_saved_places",
        ).forEach { name -> put(name, getValue(name).copy(colorOs = true)) }
        // 系统记忆优先使用 Hook 桥接，框架失联时仍有独立的 Root 快照来源。
        listOf("search_system_memories", "search_saved_places", "search_personal_orders").forEach { name ->
            put(name, getValue(name).copy(lsposedRequirement = LsposedRequirement.OPTIONAL))
        }
        /*
         * shell 档可用的工具：uid 2000 就能跑，不需要完整 root。
         *
         * 判据只有一条——它们的执行路径走 BoundedRootCommandExecutor / shell 命令，
         * 而命令本身不需要 uid 0：
         *   settings put / cmd / am force-stop / dumpsys / logcat 都是 shell 权限内的。
         * 读私有数据库（search_*）、读 wifi 密码、读短信这类仍然留在 REQUIRED，
         * 它们要的是文件级访问，shell 拿不到。
         *
         * 覆盖放在最后而不是写进 register：这些名字在 AgentPhoneToolCatalog 里也注册过，
         * 先 register 后覆盖容易被 catalog 反向盖掉，位置在末尾才稳定。
         * [实测 2026-11-20] 没有这一档时，shell 与 none 的可见工具目录完全相同（都是 90 个）。
         */
        listOf(
            "get_logcat", "set_setting", "get_device_state", "set_device_state", "app_state_control",
            "get_display_state", "set_brightness", "set_screen_timeout",
            "get_sound_state", "set_sound_mode", "set_do_not_disturb",
        ).forEach { name ->
            /*
             * 只在「原本就要求 REQUIRED」时改判 SHELL，别的一律不动。
             *
             * [实测 2026-11-20] 第一版无条件覆盖，把 get_sound_state（本来 NONE）
             * 和 set_sound_mode（本来 PARTIAL）一起抬到了 SHELL，
             * 结果无 root 无 Shizuku 的设备上这两个反而看不见了——
             * none 档从 90 掉到 88，白丢两个 App 身份就能用的工具。
             */
            val current = getValue(name)
            if (current.rootRequirement == RootRequirement.REQUIRED) {
                put(name, current.copy(rootRequirement = RootRequirement.SHELL))
            }
        }

    }

    val toolNames: Set<String> get() = definitions.keys + AgentToolRegistry.toolNames

    /** Existing metadata remains the compatibility base while modules migrate into Providers. */
    fun findBase(name: String): LocalToolRequirement? = definitions[PersonalSearchTools.canonical(name)]

    fun find(name: String): LocalToolRequirement? =
        AgentToolRegistry.requirements[PersonalSearchTools.canonical(name)] ?: findBase(name)

    fun rootRequirement(name: String): RootRequirement =
        // 未登记的工具按"需要 Root"处理，比 requireNotNull 更安全：
        // 漏登记只会让这个工具被拒，不会抛异常中断整轮对话。
        // 2026-11-11 实测踩过：pc_ping 漏登记导致每轮都抛
        // "Missing tool requirements"，整段对话卡死无法推进。
        (find(name)?.rootRequirement) ?: RootRequirement.REQUIRED

    fun requiresAccessibility(name: String): Boolean = find(name)?.accessibility == true

    fun requiresGuiControl(name: String?): Boolean = name?.let(::find)?.gui == true

    fun requiresFreshObservation(name: String): Boolean = find(name)?.freshObservation == true

    fun hasForegroundIntentFallback(name: String?): Boolean = name == "set_alarm" || name == "set_timer"

    /**
     * 工具名 → 最低可执行档位。
     *
     * 这是 RootRequirement 与 PrivilegeTier 之间唯一的换算点。上层判断一律走 tier，
     * 不再各处置办一个布尔值——布尔值描述不了「能 adb shell 但不能写块设备」这类状态。
     */
    fun requiredTier(name: String): PrivilegeTier = requiredTier(rootRequirement(name))

    fun requiredTier(requirement: RootRequirement): PrivilegeTier = when (requirement) {
        RootRequirement.NONE,
        RootRequirement.PARTIAL,
        -> PrivilegeTier.NONE

        RootRequirement.SHELL -> PrivilegeTier.SHELL

        RootRequirement.REQUIRED -> PrivilegeTier.ROOT_TEMP

        RootRequirement.PERSIST -> PrivilegeTier.ROOT_PERSIST
    }

    /**
     * 参数级的档位抬升：同一个工具，写的路径不同，需要的权限不同。
     *
     * write_file / edit_file 注册在 PARTIAL，因为写沙盒和共享存储只要 App 权限。
     * 但只要落点落在块设备节点上，它实际就是在给分区写数据——那必须有永久 root。
     * 这种区别没法在工具名粒度表达，只能在参数上判。
     */
    private fun pathEscalation(name: String, arguments: JSONObject): PrivilegeTier {
        if (name != "write_file" && name != "edit_file") return PrivilegeTier.NONE
        val path = arguments.optString("path").trim().replace('\\', '/')
        if (path.isEmpty()) return PrivilegeTier.NONE
        val onBlockNode = path.startsWith("/dev/block/") || path.startsWith("/proc/bootconfig")
        // 写系统分区和写块设备后果一样：重启也还在，改错了要重刷。
        // 之前只认 /dev/block 与 /proc/bootconfig，于是 /system 下的写操作被当成普通文件写放过去。
        val onSystemRoot = PrivilegeRouter.isSystemRootPath(path)
        return if (onBlockNode || onSystemRoot) PrivilegeTier.ROOT_PERSIST else PrivilegeTier.NONE
    }

    /**
     * 执行前判定：这次调用是否因为档位不够而被拒。
     *
     * 与旧版的差别只有一条，但很关键：旧版的 shellAvailable 默认绑在 rootAvailable 上，
     * 于是「没 root 但有 Shizuku」的设备上 SHELL 档工具会被整批误拒——
     * 探测层明明报出 SHELL 可用，执行层却按「没 root」处理。
     * 现在判据统一是 profile.tier，SHELL 与 ROOT_TEMP / ROOT_PERSIST 各自独立成立。
     */
    fun rootDenied(name: String, arguments: JSONObject, profile: PrivilegeProfile): Boolean =
        profile.tier.level < effectiveRequiredTier(name, arguments).level

    /**
     * 档位不够时的唯一拒绝体。
     *
     * 以前有两份：AgentLocalTools 的 denialResult 报 PRIVILEGE_INSUFFICIENT，
     * AgentStructuredDeviceTools 把底层 ROOT_REQUIRED 原样透传。
     * 同一个「能力不够」两个码，模型没法统一处理。现在只有这一份。
     *
     * reason 来自 PrivilegeRouter：路由层第一次真正参与执行路径，
     * 不再只是 167 行纸面承诺。
     */
    fun denialJson(name: String, arguments: JSONObject, profile: PrivilegeProfile): String {
        val required = effectiveRequiredTier(name, arguments)
        // 只在路由与注册表给出同一个档位时才采信路由的解释。
        // 两者是两套表：注册表按工具名，路由按操作性质。
        // 实测 2026-11-21：top_memory_apps 注册在 REQUIRED，而 DumpsysRead 归在 SHELL；
        // set_setting(global) 注册在 SHELL，而 SettingWriteGlobal 归在 ROOT_TEMP。
        // 不校对的后果是回执自相矛盾：required_tier 写「临时 Root」，reason 却说「需要 ADB shell」。
        // 宁可退回一句按注册表档位拼的兜底话，也不给出两个不同答案。
        val routed = PrivilegeRouter.operationFor(name, arguments)
            ?.takeIf { PrivilegeRouter.requirementOf(it) == required }
            ?.let { PrivilegeRouter.route(it, profile) as? PrivilegeRouter.Plan.Blocked }
            ?.reason
        return JSONObject()
            .put("ok", false)
            .put("code", "PRIVILEGE_INSUFFICIENT")
            .put("message", "此操作需要" + required.label + "，当前只有" + profile.tier.label + "，本次未执行")
            .put("required_tier", required.id)
            .put("required_tier_label", required.label)
            .put("current_tier", profile.tier.id)
            .put("current_tier_label", profile.tier.label)
            .put("stale", !PrivilegeProfileStore.isFresh())
            .put(
                "reason",
                // 路由与注册表档位一致时，用路由那句更具体的解释；否则退回按注册表档位拼的实话。
                routed ?: ("当前" + profile.tier.label + "不足，需要" + required.label),
            )
            .put("hint", hintFor(name, arguments, profile))
            .toString()
    }

    /**
     * 执行期失败的规范化——P1-3 那条规矩的落地。
     *
     * 前置判据只管「这次该不该做」，它能保证被拒时回 PRIVILEGE_INSUFFICIENT。
     * 但前置判据放行之后，执行层仍可能失败：su 被撕、Shizuku 通道断、
     * 借到的身份不对。此时底层回的是裸的 ROOT_REQUIRED / SHELL_DENIED /
     * SHIZUKU_UNAVAILABLE，字段只有 code + message，没有档位差额。
     *
     * 结果就是同一个「能力不够」在模型那里有四五种形态，模型没法统一处理：
     * 有的能看出差哪一档，有的只看到一句「需要 Root」。
     *
     * 这里把执行期的特权失败码收敛成前置判据那一份形状，差别只有两个字段：
     * - phase = "execution"       说明卡在执行层而不是判据层
     * - execution_code = 原始码    排查时仍能看出是哪一段失败
     *
     * 只认顶层 ok=false。像 searchPersonalOrders 那种「记忆来源不可读、
     * 但通知历史仍有结果」的部分失败，整体 ok 为真，不能被改写。
     */
    private val EXECUTION_DENIAL_CODES = setOf(
        "ROOT_REQUIRED",
        "ROOT_UNAVAILABLE",
        "SHELL_REQUIRED",
        "SHELL_DENIED",
        "SHIZUKU_UNAVAILABLE",
        "ROOT_EXECUTOR_CLOSED",
    )

    /**
     * 把执行期的特权失败改写成统一拒绝体；不该改的返回 null，调用方原样放行。
     */
    fun normalizeExecutionDenial(
        name: String,
        arguments: JSONObject,
        profile: PrivilegeProfile,
        raw: String,
    ): String? {
        if (raw.isBlank() || !raw.trimStart().startsWith("{")) return null
        val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (parsed.optBoolean("ok", true)) return null
        val code = parsed.optString("code")
        if (code !in EXECUTION_DENIAL_CODES) return null
        if (find(name) == null) return null
        val required = effectiveRequiredTier(name, arguments)
        val reported = profile.tier
        /*
         * 措辞不能套用前置判据那一套。
         *
         * 前置判据被拒时，「需要 X、当前只有 Y」一定是真的，因为判据就是拿 Y 去比 X。
         * 执行期不是：判据已经放行了，说明它认为 Y >= X；失败发生在更下游
         * （通道断了、su 被撕、身份不对）。此时 profile 里的 Y 可能是过时的旧结论，
         * 甚至可能比 X 还高。
         *
         * [实测 2026-11-22] 降级演练里就撞到了这个反例：
         * 模拟无 root 期间 RootAccess.isGranted 被强制 false，而 profile 仍报
         * root_persist，于是拼出「此操作需要应用权限，当前只有永久 Root，本次未执行」——
         * 需要 0 档、手上有 3 档、却说没执行，模型读到只会更糊涂。
         *
         * 所以这里分成两种实情分别说：
         * - 报告的档位确实低于要求：说明缓存过时，就是档位不足；
         * - 报告的档位不低于要求：判据说够、执行说不够，这是两套状态分裂，
         *   要如实说成「报告与实际不一致」，而不是编一句差额。
         */
        val shortfall = reported.level < required.level
        val message = if (shortfall) {
            "此操作需要" + required.label + "，报告的当前档位是" + reported.label + "，本次未执行"
        } else {
            "报告的当前档位是" + reported.label + "，前置判据据此放行，但执行时通道拒绝；" +
                "报告档位与实际能力不一致，可能已过时"
        }
        return JSONObject()
            .put("ok", false)
            .put("code", "PRIVILEGE_INSUFFICIENT")
            .put("phase", "execution")
            .put("execution_code", code)
            .put("message", message)
            .put("required_tier", required.id)
            .put("required_tier_label", required.label)
            .put("current_tier", reported.id)
            .put("current_tier_label", reported.label)
            .put("tier_shortfall", shortfall)
            .put("stale", !PrivilegeProfileStore.isFresh())
            .put("reason", parsed.optString("message").ifBlank { message })
            .put(
                "hint",
                if (shortfall) {
                    hintFor(name, arguments, profile)
                } else {
                    "先在权限页点「重新探测」刷新档位，再重试；若仍失败，看 execution_code 判断是哪条通道断了"
                },
            )
            .toString()
    }

// __P13_EXECUTION_DENIAL__

    /**
     * 目录投影把工具藏起来时，模型仍然可能按记忆调用它。
     *
     * 返回 null 表示「不认识这个工具」，那种情况才该报 TOOL_NOT_AVAILABLE；
     * 认识但档位不够，返回带档位差额的拒绝体，让模型知道该补哪一段。
     */
    fun denialFor(name: String, arguments: JSONObject, profile: PrivilegeProfile): String? {
        if (find(name) == null) return null
        return if (rootDenied(name, arguments, profile)) denialJson(name, arguments, profile) else null
    }

    /** 实际生效的档位（工具名 + 参数），用于在拒绝结果里如实回报 required_tier。 */
    fun effectiveRequiredTier(name: String, arguments: JSONObject): PrivilegeTier {
        var required = requiredTier(name)
        val escalated = pathEscalation(name, arguments)
        if (escalated.level > required.level) required = escalated
        // press_key 的 PASTE 走输入命令注入，PARTIAL 档下仍需真实的 shell 身份。
        // set_setting 注册在 SHELL，但 table 里 namespace=global 的项要 root 才能写。
        // 实测 2026-11-21：降级到 shell 前，这条只按工具名判会放行，实际写不进去。
        if (name == "set_setting" && arguments.optString("namespace") == "global") {
            if (PrivilegeTier.ROOT_TEMP.level > required.level) required = PrivilegeTier.ROOT_TEMP
        }
        if (name == "get_device_state") {
            val targetTier = when (arguments.optString("target")) {
                "dark_mode" -> PrivilegeTier.SHELL
                "mobile_data", "night_light" -> PrivilegeTier.ROOT_TEMP
                else -> PrivilegeTier.NONE
            }
            if (targetTier.level > required.level) required = targetTier
        }
        if (name == "press_key" && arguments.optString("button").equals("PASTE", ignoreCase = true)) {
            if (PrivilegeTier.SHELL.level > required.level) required = PrivilegeTier.SHELL
        }
        identityEscalation(name, arguments)?.let { escalated ->
            if (escalated.level > required.level) required = escalated
        }
        return required
    }

    /**
     * 终端三兄弟的 `identity` 参数级抬升。__P02_IDENTITY_ESCALATION__
     *
     * 为什么需要：`terminal`、`terminal_job`、`terminal_daemon` 注册在 PARTIAL，
     * 因为默认那条路（App 自己的 uid）确实不需要特权。但 `identity` 参数是
     * 一个显式的身份请求：填 `root` 就是要 uid 0，填 `shizuku` 就是要 uid 2000。
     *
     * 这个参数原先没有进档位计算，于是出现下面这种两级分裂：
     * - 判据层按工具名看，算 PARTIAL -> NONE，认为不需要任何特权；
     * - 执行层真去跑 `su`，拿不到就失败。
     * 结果模型收到的是「此操作需要应用权限」——它据此判断「那我根本不需要 root」，
     * 然后照着这条路继续撞墙，白烧一轮。
     *
     * [实测 2026-11-22] 降级演练第 2 条就是这个现场：
     * `terminal` + `identity=root` 回 `required_tier=none`、`current_tier=root_persist`。
     *
     * 与 `press_key` 的 PASTE 是同一类问题，那条早就补过，这条漏了。
     *
     * 语义边界：
     * - 不填 identity 或填 `user`：维持注册表原档，不动。
     *   不填时执行层会用 `identityFor()` 按实际可用性挑身份——真有 root 就默认 root，
     *   没有就降成 user。所以「不填」本来就不该在判据层预先要求特权，
     *   否则会给有 root 的设备也平白加一道门槛。
     * - `root`：抬到 ROOT_TEMP。写块设备这类跨重启的事仍归 PERSIST，
     *   由 pathEscalation 与 PERSIST 工具各自兜，不从这里越级。
     *
     * 只认 `root` 一个值：Schema 的 enum 就是 `user` / `root`，
     * `normalizeIdentity()` 也只接受这两个，别的值在 schema 层就进不来。
     *
     * 返回 null 表示「这次不需要额外抬升」，调用方保持原档。
     */
    private fun identityEscalation(name: String, arguments: JSONObject): PrivilegeTier? {
        if (name !in TERMINAL_IDENTITY_TOOLS) return null
        return if (arguments.optString("identity").trim().equals("root", ignoreCase = true)) {
            PrivilegeTier.ROOT_TEMP
        } else {
            null
        }
    }

    /** 带 `identity` 参数的终端工具。名字与 AgentTerminalToolCatalog.names 保持一致。 */
    private val TERMINAL_IDENTITY_TOOLS = setOf("terminal", "terminal_job", "terminal_daemon")

    /** 拒绝时给模型的一句实话：差哪一档、这块设备上最现实的一条路是什么。 */
    fun hintFor(name: String, arguments: JSONObject, profile: PrivilegeProfile): String {
        val required = effectiveRequiredTier(name, arguments)
        return when {
            required == PrivilegeTier.ROOT_PERSIST && profile.tier == PrivilegeTier.ROOT_TEMP ->
                "当前是临时 Root，重启后会失效；这一类操作要求跨重启保持的永久 Root"

            required == PrivilegeTier.ROOT_PERSIST ->
                "这一类操作要求永久 Root（写块设备或 boot 分区）"

            required == PrivilegeTier.ROOT_TEMP && profile.suPresent && !profile.suGranted ->
                "su 存在但未授权；在面具管理器里允许本应用后重新探测一次"

            required == PrivilegeTier.ROOT_TEMP ->
                "需要完整 Root；可先在权限页跑一次探测确认 su 状态"

            required == PrivilegeTier.SHELL && profile.shizukuBinderAlive && !profile.shizukuPermissionGranted ->
                "Shizuku binder 在线但未授权；在权限页点「请求 Shizuku 授权」"

            required == PrivilegeTier.SHELL ->
                "需要 uid 2000 的 shell 通道：装好并启动 Shizuku，或连接 adb"

            else -> "当前档位不足"
        }
    }

    /**
     * 复制后收窄，不能修改下一轮或另一个 run 共用的原始 Schema。
     *
     * [shellAvailable] 默认跟随 [rootAvailable]：root 天然覆盖 shell，
     * 旧调用点只传 root 时行为不变。
     */
    fun project(
        tools: JSONArray,
        rootAvailable: Boolean,
        shellAvailable: Boolean = rootAvailable,
        /** 永久 Root 档。默认 false：没显式声明就别把写分区工具摆到目录里。 */
        persistAvailable: Boolean = false,
    ): JSONArray = JSONArray().also { result ->
        for (index in 0 until tools.length()) {
            val original = tools.getJSONObject(index)
            val name = original.getJSONObject("function").getString("name")
            val requirement = rootRequirement(name)
            if (!rootAvailable && requirement == RootRequirement.REQUIRED) continue
            if (!shellAvailable && requirement == RootRequirement.SHELL) continue
            if (!persistAvailable && requirement == RootRequirement.PERSIST) continue
            val tool = JSONObject(original.toString())
            val function = tool.getJSONObject("function")
            if (!rootAvailable) projectUnprivileged(function)
            if (name == "get_device_state") {
                function.getJSONObject("parameters").optJSONObject("properties")?.optJSONObject("target")
                    ?.let { target ->
                        val choices = target.optJSONArray("enum") ?: return@let
                        target.put("enum", JSONArray().apply {
                            for (i in 0 until choices.length()) {
                                val value = choices.getString(i)
                                if (value == "dark_mode" && !shellAvailable) continue
                                if (value in setOf("mobile_data", "night_light") && !rootAvailable) continue
                                put(value)
                            }
                        })
                    }
            }
            result.put(tool)
        }
    }

    private fun projectUnprivileged(function: JSONObject) {
        val properties = function.getJSONObject("parameters").optJSONObject("properties")
        if (function.getString("name") in AgentFileToolCatalog.names + AgentTerminalToolCatalog.names) {
            properties?.optJSONObject("identity")?.put("enum", JSONArray().put("user"))
                ?.put("description", "显式选择宿主身份；当前可用 user（Gatta Core App UID）。省略时沿用本次运行的默认身份。")
        }
        when (function.getString("name")) {
            "read_image" -> properties?.getJSONObject("path")?.put("description",
                "当前应用有权读取的绝对图片路径、file URI 或已授权的 content URI。")
            "press_key" -> properties?.getJSONObject("button")?.let { button ->
                val values = button.getJSONArray("enum")
                button.put("enum", JSONArray().also { allowed ->
                    for (i in 0 until values.length()) {
                        val value = values.getString(i)
                        if (!value.equals("PASTE", ignoreCase = true)) allowed.put(value)
                    }
                })
                button.put("description", "无障碍支持的系统按键；输入文本请使用 type_text。")
            }
            "search_personal_orders" -> function.put("description",
                "从用户已授权保存的通知历史检索外卖、购物、快递、票券和出行订单。")
        }
    }
}
