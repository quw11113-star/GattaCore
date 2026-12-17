package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentToolSchema
import io.gatta.core.agent.privilege.DegradeAuditor
import io.gatta.core.agent.privilege.PrivilegeProfile
import io.gatta.core.agent.privilege.PrivilegeProfileStore
import io.gatta.core.agent.privilege.PrivilegeTier
import io.gatta.core.agent.privilege.escalation.EscalationLedger
import io.gatta.core.agent.privilege.vulndb.VulnAttemptRunner
import io.gatta.core.agent.privilege.vulndb.VulnTools
import io.gatta.core.agent.tool.AgentToolCapabilities
import org.json.JSONArray
import org.json.JSONObject

private object PrivilegeSchemas {
    const val PRIVILEGE_STATUS = "privilege_status"
    const val PRIVILEGE_DEGRADE_AUDIT = "privilege_degrade_audit"
    const val PRIVILEGE_DEGRADE_DRILL = "privilege_degrade_drill"


    const val PERSIST_PARTITION_BACKUP = "persist_partition_backup"
    const val PERSIST_WRITE_PARTITION = "persist_write_partition"
    const val PERSIST_SET_SELINUX = "persist_set_selinux"

    val names: Set<String> = setOf(
        PRIVILEGE_STATUS, PRIVILEGE_DEGRADE_AUDIT, PRIVILEGE_DEGRADE_DRILL,
        PERSIST_PARTITION_BACKUP, PERSIST_WRITE_PARTITION, PERSIST_SET_SELINUX,
    )

    fun appendTo(tools: JSONArray) {
        val backupProperties = JSONObject()
            .put("partition", JSONObject()
                .put("type", "string")
                .put("description", "by-name 下的分区名，如 boot_a、init_boot_b；只接受字母数字下划线连字符"))
        val writeProperties = JSONObject()
            .put("partition", JSONObject().put("type", "string")
                .put("description", "by-name 下的分区名"))
            .put("source_path", JSONObject().put("type", "string")
                .put("description", "镜像文件的绝对路径，手机本地"))
            .put("dry_run", JSONObject().put("type", "boolean")
                .put("description", "默认 true，只校验与回报计划"))
            .put("allow_active", JSONObject().put("type", "boolean")
                .put("description", "默认 false，写当前活动槽需要显式放行"))
        val selinuxProperties = JSONObject()
            .put("mode", JSONObject()
                .put("type", "string")
                .put("enum", JSONArray().put("enforcing").put("permissive"))
                .put("description", "enforcing 或 permissive"))
        tools.put(
            AgentToolSchema.function(
                name = PERSIST_PARTITION_BACKUP,
                description =
                    "把 /dev/block/by-name 下的某个分区 dd 备份到 /data/local/tmp/_partition-backup。" +
                        "备份是读操作，但仍需 root 身份才能碰 by-name 节点。" +
                        "返回备份路径、分区容量与还原命令；写分区前必须先有这一步。" +
                        "属于永久 Root 档：改完重启还在，所以只在确认要动手时才调。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", backupProperties)
                    .put("required", JSONArray().put("partition")),
            ),
        )
        tools.put(
            AgentToolSchema.function(
                name = PERSIST_WRITE_PARTITION,
                description =
                    "向指定分区写入镜像。要求永久 Root 档，按顺序校验：镜像大小必须与分区容量完全相等、" +
                        "自动先备份、dd 写入后回读前 4 字节比对。" +
                        "默认 dry_run=true 只回报计划，要真写必须显式传 dry_run=false。" +
                        "写当前活动槽会被拒绝，除非同时传 allow_active=true 且确认后果。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", writeProperties)
                    .put("required", JSONArray().put("partition").put("source_path")),
            ),
        )
        tools.put(
            AgentToolSchema.function(
                name = PERSIST_SET_SELINUX,
                description =
                    "切换 SELinux 模式（setenforce 1/0），随后 getenforce 回读确认。" +
                        "要求永久 Root 档。返回 requested 与 now 两个字段；两者不一致说明内核没接受这次切换。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", selinuxProperties)
                    .put("required", JSONArray().put("mode")),
            ),
        )
        tools.put(
            AgentToolSchema.function(
                name = PRIVILEGE_DEGRADE_DRILL,
                description =
                    "执行层降级演练：把 RootAccess.isGranted 临时强制为 false（模拟「这台机器没有 root」），" +
                        "然后真实执行六个探针（terminal 跑 echo、terminal 以 root 身份跑 id -u 验证 Shizuku 通道、read_file、list_directory、get_setting、top_memory_apps），" +
                        "返回每个的 ok / 错误码 / 耗时 / 输出摘要。" +
                        "用于验证无 root 分支到底是干净拒绝、自动降成 user 身份、还是抛异常。" +
                        "只跑只读或幂等操作，不改系统状态，结束后自动恢复 real root 状态。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", JSONObject())
                    .put("required", JSONArray()),
            ),
        )
        tools.put(
            AgentToolSchema.function(
                name = PRIVILEGE_DEGRADE_AUDIT,
                description =
                    "降级链审计：把 none / shell / root_temp / root_persist 四档下模型能看到的工具目录" +
                        "各展开一遍，返回每档的可见工具数、按 root 需求分组的分布、以及相对永久 root 少掉的工具清单。" +
                        "leaks 字段列出「在无 root 档位下仍然出现在目录里」的工具，正常应为空；" +
                        "非空说明目录过滤有漏洞，那些工具会被模型看到但执行时被拒。" +
                        "只读，不执行任何工具。用于判断换到无 root 设备后框架还剩多少能力。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", JSONObject())
                    .put("required", JSONArray()),
            ),
        )
        tools.put(
            AgentToolSchema.function(
                name = PRIVILEGE_STATUS,
                description =
                    "读取当前设备的权限档位报告。返回四档之一：none（应用权限）、shell（ADB shell）、" +
                        "root_temp（临时 root，重启失效）、root_persist（永久 root）。" +
                        "同时返回启动链真实状态（读 /proc/bootconfig，不是 getprop，getprop 可能被伪装修复模块改写）、" +
                        "内核信息、SELinux 状态、非活跃槽分区数量、boot 分区可写性。" +
                        "shell 段单独报 shell 通道来源：shizuku、adb、none，以及 binder 是否在线、授权是否拿到、" +
                        "实测拿到的 uid 是不是 2000——临时 root 与 shell 能做的事不一样，不能混着看。" +
                        "执行需要权限的操作前先查一次，按返回的 tier 决定能不能做；" +
                        "不要假设自己有 root，也不要把「工具不存在」当成「设备不支持」。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put("properties", JSONObject())
                    .put("required", JSONArray()),
            ),
        )
    }

    /** 执行查询，返回可直接交给模型的 JSON 字符串。 */
    fun degradeAudit(context: android.content.Context): String =
        DegradeAuditor.auditJson(AgentToolCapabilities.capture(context))

    /** 执行查询，返回可直接交给模型的 JSON 字符串。 */
    fun status(context: android.content.Context): String {
        /*
         * Shizuku 段不读缓存。
         *
         * 用户随时可能在 Shizuku 应用里改授权，而 root 探测（跑 su、可能弹授权窗）
         * 不能频繁做——两件事的代价差一个量级。所以 root 段继续用缓存，
         * Shizuku 段每次现查：pingBinder + checkSelfPermission + 一次 id -u。
         * [实测 2026-11-20] 缓存里留着 shizuku_permission_granted=false，
         * 而界面上授权开关已经打开，报告因此在说谎。
         */
        val cached = PrivilegeProfileStore.current
        val live = io.gatta.core.agent.privilege.ShizukuBridge.status()
        // 合并现场通道并重算档位。以前这里只更新 shell 描述字段，tier 仍是缓存值，
        // 于是「Shizuku 已授权 uid=2000」和「tier=none」同时出现在一份报告里。
        // 台账里校验过的通道也要叠进报告，否则「台账有 root、报告说没有」会同时出现。
        val profile = cached.mergedWithLive(live).withEscalation(context)
        val body = JSONObject()
            .put("ok", true)
            .put("tier", profile.tier.id)
            .put("tier_label", profile.tier.label)
            .put("tier_level", profile.tier.level)
            .put("has_full_root", profile.hasFullRoot)
            .put("summary", profile.summary())
            .put(
                "root",
                JSONObject()
                    .put("su_present", profile.suPresent)
                    .put("granted", profile.suGranted)
                    .put("uid", profile.suUid)
                    .put("manager", profile.rootManager)
                    .put("temporary_only", profile.isTemporaryOnly),
            )
            .put(
                "shell",
                JSONObject()
                    .put("source", profile.shellSource)
                    .put("uid", profile.shellUid)
                    .put("mode", live.mode)
                    // available 只报「有独立的 shell 通道」，不把 root 算进去：
                    // root 设备上 source=none、available=false、via_root=true 才是准确读法。
                    .put("available", profile.shellSource != "none")
                    .put("via_root", profile.hasFullRoot)
                    .put("shizuku_binder_alive", profile.shizukuBinderAlive)
                    .put("shizuku_permission_granted", profile.shizukuPermissionGranted)
                    .put("shizuku_version", profile.shizukuVersion),
            )
            .put(
                "boot_chain",
                JSONObject()
                    .put("verified_boot_state", profile.verifiedBootState.id)
                    .put("verified_boot_label", profile.verifiedBootState.label)
                    .put("flash_locked", profile.flashLocked)
                    .put("vbmeta_device_state", profile.vbmetaDeviceState)
                    .put("warranty_bit", profile.warrantyBit)
                    .put("active_slot", profile.activeSlot)
                    .put("inactive_slot_partitions", profile.inactiveSlotPartitions)
                    .put("can_touch_inactive_slot", profile.canTouchInactiveSlot)
                    .put("boot_partition_openable", profile.bootPartitionOpenable),
            )
            .put(
                "kernel",
                JSONObject()
                    .put("release", profile.kernelRelease)
                    .put("page_size", profile.pageSize)
                    .put("kptr_restrict", profile.kptrRestrict)
                    .put("dmesg_restrict", profile.dmesgRestrict)
                    .put("kallsyms_lines", profile.kallsymsLines)
                    .put("kallsyms_real_addresses", profile.kallsymsHasRealAddresses)
                    .put("loaded_modules", profile.loadedModules),
            )
            .put(
                "selinux",
                JSONObject()
                    .put("enforcing", profile.selinuxEnforcing)
                    .put("context", profile.selinuxContext),
            )
            .put(
                "build",
                JSONObject()
                    .put("fingerprint", profile.buildFingerprint)
                    .put("type", profile.buildType)
                    .put("debuggable", profile.debuggable)
                    .put("sdk_int", profile.sdkInt),
            )
            .put("probed_at_millis", profile.probedAtMillis)
            .put("stale", !PrivilegeProfileStore.isFresh())
        /*
         * 提权台账并进同一份报告。
         *
         * 分开报会让模型拿到两个互相矛盾的档位：探测说 root_temp，台账说没有受管通道。
         * profile 回答「现在能做什么」，台账回答「这个权限怎么来的、还剩多久、掉权怎么拉起来」，
         * 两者必须在同一次返回里对齐，否则模型只能挑一个信。
         */
        body.put(
            "escalation",
            io.gatta.core.agent.privilege.escalation.EscalationLedger.activeSummary(context),
        )
        if (profile.gaps.isNotEmpty()) {
            body.put("gaps", JSONArray(profile.gaps))
        }
        if (profile.tier == PrivilegeTier.NONE && profile.probedAtMillis == 0L) {
            body.put("hint", "从未完成过探测。请让用户在界面上刷新一次权限状态，或先执行一次需要权限的操作以触发探测。")
        }
        return body.toString()
    }
}

private object VulnSchemas {

    val names: Set<String> = VulnTools.names + VulnAttemptRunner.names + EscalationLedger.names

    fun appendTo(tools: JSONArray) {
        // ── 漏洞库读写 ────────────────────────────────────────
        tools.put(
            fn(
                VulnTools.LIST,
                "查漏洞库：三层（builtin 内置精选 / fetched 网络更新 / manual 手动与 AI 写入）合并成一份，" +
                    "可按来源、严重级、关键词过滤，也支持只看本机验证过的条目。" +
                    "每条返回 id、标题、前提、利用材料摘要——拿 id 再去 vulndb_get 看全文。",
                props(
                    "source" to str("builtin / fetched / manual；留空不限"),
                    "severity" to enumOf("严重级过滤", "critical", "high", "medium", "low", "info"),
                    "query" to str("关键词，匹配 id、标题、前提、说明与备注"),
                    "confirmed_only" to bool("只要在本机实机验证过可用的条目"),
                    "limit" to num("返回条数，默认 20，最多 100"),
                    "offset" to num("跳过条数，用于翻页"),
                ),
                emptyList(),
            ),
        )
        tools.put(
            fn(
                VulnTools.GET,
                "按 id 取一条漏洞的全部字段（含受影响条件、参考链接、备注）。",
                props("id" to str("漏洞 id，如 CVE-2024-1086")),
                listOf("id"),
            ),
        )
        tools.put(
            fn(
                VulnTools.UPSERT,
                "写入或更新 manual 层的漏洞条目——这是 AI 自动写库的接口，与界面表单写同一个文件。" +
                    "按字段合并：只传要改的字段，没传的沿用旧值；同 id 再写一次即更新，不会产生重复条目。" +
                    "挖到新洞、跑出验证结果、补充利用细节都走这里。写入后立刻能被 vulndb_list 与匹配看到。" +
                    "builtin 与 fetched 层不可改写（前者在 APK 里，后者每次拉取整层替换）。",
                props(
                    "id" to str("必填。CVE 编号或自定义标识，只接受字母数字与 . _ -，长度 2~64"),
                    "title" to str("标题；新建时必填，更新时可省"),
                    "type" to enumOf(
                        "类型",
                        "kernel_escalation", "driver_escalation", "bluetooth_entry",
                        "sandbox_escape", "logic", "other",
                    ),
                    "severity" to enumOf("严重级", "critical", "high", "medium", "low", "info"),
                    "prerequisites" to str("人话版前提条件，界面上直接展示"),
                    "description" to str("漏洞说明：成因、影响范围、触发面"),
                    "exploit_hint" to str("利用材料的获取方式与用法；没有公开 PoC 就写清需要自研"),
                    "references" to arrayOf("参考链接；传了就整体替换，不传保留旧值"),
                    "notes" to str("备注：本机验证现象、失败原因、注意事项"),
                    "confirmed_working" to bool("本机实机验证过确实可用才置 true"),
                    "affected" to obj(
                        "受影响条件，全部可选；缺失字段表示不限",
                        props(
                            "manufacturers" to arrayOf("厂商关键字（小写包含匹配），如 samsung"),
                            "soc_platforms" to arrayOf("SoC / 平台关键字，如 exynos、sm8750"),
                            "kernel_prefixes" to arrayOf("内核版本前缀，如 6.6.30"),
                            "sdk_min" to num("最低 Android SDK"),
                            "sdk_max" to num("最高 Android SDK"),
                            "patch_before" to str("补丁级别早于此日期（yyyy-MM-dd）才受影响"),
                            "requires_shell" to bool("利用时需要 shell 身份（Shizuku/adb）"),
                            "requires_root" to bool("利用时需要已有 root"),
                            "requires_bootloader_unlocked" to bool("利用时需要 BL 解锁"),
                        ),
                    ),
                ),
                listOf("id"),
            ),
        )
        tools.put(
            fn(
                VulnTools.DELETE,
                "从 manual 层删除一条。只删得动 manual：builtin 与 fetched 是只读层。",
                props("id" to str("manual 条目的 id")),
                listOf("id"),
            ),
        )
        tools.put(
            fn(
                VulnTools.MATCH,
                "拿当前设备跑一次侦查（含 su 实测，可能弹 Root 授权窗），再与全库逐条比对。" +
                    "返回命中条目、匹配依据（哪些条件对上、哪些未测），结果缓存两分钟。" +
                    "想知道这台机器「可能吃哪些洞」，先调它，再用 vuln_attempt_start 挑一条试。",
                props(),
                emptyList(),
            ),
        )

        // ── 尝试会话 ──────────────────────────────────────────
        tools.put(
            fn(
                VulnAttemptRunner.START,
                "为一条命中的漏洞开一个尝试会话：核对条目是否存在，按前提与利用材料生成分步计划，" +
                    "返回 session_id。会话状态落盘，换一轮对话也接着推进。一个会话只对应一条漏洞。",
                props(
                    "vuln_id" to str("漏洞 id，来自 vulndb_match / vulndb_list"),
                    "notes" to str("本次尝试的目标或已知线索，可省"),
                ),
                listOf("vuln_id"),
            ),
        )
        tools.put(
            fn(
                VulnAttemptRunner.PROBE,
                "在会话内跑只读探测：身份、SELinux、内核版本、补丁级别、启动链、kptr_restrict、" +
                    "dmesg_restrict、ASLR、perf 限制、kallsyms 可读性、模块数、su 是否存在、by-name 是否可枚举、" +
                    "可写暂存目录、user namespace、system 挂载方式。命令由框架固定，不接受自定义。" +
                    "不传 checks 就是全跑一遍。",
                props(
                    "session_id" to str("尝试会话 id"),
                    "checks" to arrayOf("只跑指定项，如 [\"selinux\",\"kptr\",\"su\"]；留空跑全部"),
                ),
                listOf("session_id"),
            ),
        )
        tools.put(
            fn(
                VulnAttemptRunner.EXEC,
                "在会话内执行一条命令并记录结果（退出码、stdout 尾部）。默认 30 秒超时，最长 180 秒。" +
                    "拒绝写块设备——那要走 persist_write_partition，那里有备份、容量校验与回读比对。" +
                    "一次 exit 0 不等于提权成功，别拿它当结论。",
                props(
                    "session_id" to str("尝试会话 id"),
                    "command" to str("要执行的命令，不超过 2000 字符"),
                    "timeout_ms" to num("超时毫秒，默认 30000，范围 1000~180000"),
                ),
                listOf("session_id", "command"),
            ),
        )
        tools.put(
            fn(
                VulnAttemptRunner.FINISH,
                "给尝试会话收尾。success=true 才会把该条目标成「本机验证过可用」，并按参数自动在提权台账里" +
                    "登记一条通道（默认开启登记）；success=false 必须写 outcome，说清断在哪一步。" +
                    "登记完记得 escalation_verify 实测 uid——没校验的通道不参与档位合成。",
                props(
                    "session_id" to str("尝试会话 id"),
                    "success" to bool("是否真的拿到了预期身份"),
                    "outcome" to str("结论：成功拿到了什么，或失败断在哪一步、看到什么现象"),
                    "register_escalation" to bool("成功后是否自动登记提权通道，默认 true"),
                    "source" to enumOf(
                        "提权来源，默认 vuln_exploit",
                        "vuln_exploit", "magisk", "kernelsu", "apatch", "shizuku_root", "shell_borrow",
                    ),
                    "tier" to enumOf("通道档位，默认 root_temp", "shell", "root_temp", "root_persist"),
                    "health_command" to str("健康检查命令，能打印 uid 数字的，默认 id -u"),
                    "rearm_command" to str("掉权/重启后重新拉起的命令；漏洞提权想维持就必须给"),
                    "cleanup_commands" to arrayOf("撤销时要执行的清理命令，最多 6 条"),
                ),
                listOf("session_id", "success"),
            ),
        )
        tools.put(
            fn(
                VulnAttemptRunner.STATUS,
                "看单个尝试会话的全部细节：计划、每次探测输出、每条命令与退出码、结论。",
                props("session_id" to str("尝试会话 id")),
                listOf("session_id"),
            ),
        )
        tools.put(
            fn(
                VulnAttemptRunner.LIST,
                "列出最近的尝试会话（默认 10 条），按更新时间倒序。",
                props("limit" to num("返回条数，默认 10")),
                emptyList(),
            ),
        )
        tools.put(
            fn(
                VulnAttemptRunner.ABORT,
                "中止一个尝试会话：只改状态并写原因，系统里的改动一概不动。" +
                    "真要回滚，用 escalation_release 跑该通道登记的清理命令。",
                props(
                    "session_id" to str("尝试会话 id"),
                    "reason" to str("中止原因"),
                ),
                listOf("session_id"),
            ),
        )

        // ── 提权通道管理 ──────────────────────────────────────
        tools.put(
            fn(
                EscalationLedger.STATUS,
                "提权通道台账：列出所有登记过的提权来源、档位、租约剩余、是否可用，" +
                    "以及台账当前合成的有效档位。回答「现在这个 root 是什么路来的、还剩多久、还算不算数」。",
                props(),
                emptyList(),
            ),
        )
        tools.put(
            fn(
                EscalationLedger.BEGIN,
                "登记一条受管提权通道。提权成功后第一时间调用：写清来源、档位、健康检查命令、" +
                    "掉权后如何重新拉起（rearm）、不想留了如何清理（cleanup）。" +
                    "登记本身不抬档——必须再 escalation_verify 实测 uid 通过才生效。",
                props(
                    "source" to enumOf(
                        "权限是怎么来的",
                        "vuln_exploit", "magisk", "kernelsu", "apatch", "shizuku_root", "shell_borrow", "unknown",
                    ),
                    "tier" to enumOf("档位，留空按来源默认", "shell", "root_temp", "root_persist"),
                    "vuln_id" to str("如果是漏洞提权，对应漏洞 id"),
                    "health_command" to str("能打印 uid 数字的检查命令，默认 id -u"),
                    "rearm_command" to str("重新拉起的命令；重启即失的通道必须给"),
                    "cleanup_commands" to arrayOf("撤销时的清理命令，最多 6 条"),
                    "lease_minutes" to num("租约分钟数，默认 60；0 表示不过期（仅永久档有意义）"),
                    "notes" to str("备注"),
                ),
                emptyList(),
            ),
        )
        tools.put(
            fn(
                EscalationLedger.VERIFY,
                "实测一条通道现在是否还有权：跑健康检查命令，比对拿到的 uid 与预期（root 档 0、shell 档 2000）。" +
                    "一致才算 active；能跑但 uid 不对记 failed，跑不动记 expired。只有 active 且租约内的通道参与档位合成。",
                props(
                    "channel_id" to str("通道 id"),
                    "command" to str("临时替换健康检查命令，可省"),
                    "expected_uid" to num("预期 uid，默认按档位推断"),
                ),
                listOf("channel_id"),
            ),
        )
        tools.put(
            fn(
                EscalationLedger.RENEW,
                "续期：执行该通道登记的 rearm 命令把权限重新拉起来，随后立刻复验。" +
                    "没有登记 rearm 的通道会直接拒绝——这正是「漏洞提权怎么跨重启维持」的落点。",
                props(
                    "channel_id" to str("通道 id"),
                    "command" to str("临时替换 rearm 命令，可省"),
                ),
                listOf("channel_id"),
            ),
        )
        tools.put(
            fn(
                EscalationLedger.RELEASE,
                "撤销：按顺序执行登记的清理命令，把提权留下的改动回滚，状态置为 released。" +
                    "没登记清理命令的通道会被标记已撤销但给出警告——系统里的东西没人替你擦。",
                props(
                    "channel_id" to str("通道 id"),
                    "commands" to arrayOf("额外附加的清理命令，最多与登记的一起 6 条"),
                ),
                listOf("channel_id"),
            ),
        )
        tools.put(
            fn(
                EscalationLedger.POLICY,
                "读写提权管理策略：是否自动续期、新通道默认租约分钟数、是否强制先校验再使用。" +
                    "不传参数就是读当前策略。",
                props(
                    "auto_renew" to bool("租约快到期时是否自动 rearm"),
                    "default_lease_minutes" to num("新通道默认租约分钟，0~1440"),
                    "require_verify_before_use" to bool("是否要求先 verify 才能参与档位合成"),
                ),
                emptyList(),
            ),
        )
    }

    // ── schema 拼装小工具 ────────────────────────────────────

    private fun fn(
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String>,
    ): JSONObject = AgentToolSchema.function(
        name = name,
        description = description,
        parameters = JSONObject()
            .put("type", "object")
            .put("properties", properties)
            .put("required", JSONArray().also { array -> required.forEach { array.put(it) } }),
    )

    private fun props(vararg pairs: Pair<String, JSONObject>): JSONObject {
        val obj = JSONObject()
        pairs.forEach { (key, value) -> obj.put(key, value) }
        return obj
    }

    private fun str(description: String): JSONObject =
        JSONObject().put("type", "string").put("description", description)

    private fun num(description: String): JSONObject =
        JSONObject().put("type", "integer").put("description", description)

    private fun bool(description: String): JSONObject =
        JSONObject().put("type", "boolean").put("description", description)

    private fun enumOf(description: String, vararg values: String): JSONObject {
        val array = JSONArray()
        values.forEach { array.put(it) }
        return JSONObject().put("type", "string").put("enum", array).put("description", description)
    }

    private fun arrayOf(description: String): JSONObject = JSONObject()
        .put("type", "array")
        .put("description", description)
        .put("items", JSONObject().put("type", "string"))

    private fun obj(description: String, properties: JSONObject): JSONObject = JSONObject()
        .put("type", "object")
        .put("description", description)
        .put("properties", properties)
}

/**
 * 权限画像、永久 Root 分区操作、漏洞库与提权台账。
 *
 * 这三组工具此前留在 `AgentLocalTools` 的 `when` 分支里，schema 也分散在
 * `AgentPrivilegeToolCatalog` / `AgentVulnToolCatalog` 两个旧声明类中：
 * 加一个工具要改四个文件，权限元数据还得去 `AgentToolRequirements` 的旧表里补一行。
 * 现在声明、权限、执行都在这一处，注册表是唯一入口。
 */
internal object PrivilegeToolProvider : AgentToolProvider {
    override val slot: ToolCatalogSlot = ToolCatalogSlot.PRIVILEGE

    override val requirements: Map<String, LocalToolRequirement> = buildMap {
        listOf(
            PrivilegeSchemas.PRIVILEGE_STATUS,
            PrivilegeSchemas.PRIVILEGE_DEGRADE_AUDIT,
            PrivilegeSchemas.PRIVILEGE_DEGRADE_DRILL,
        ).forEach { name -> check(put(name, LocalToolRequirement(RootRequirement.NONE)) == null) }
        listOf(
            PrivilegeSchemas.PERSIST_PARTITION_BACKUP,
            PrivilegeSchemas.PERSIST_WRITE_PARTITION,
            PrivilegeSchemas.PERSIST_SET_SELINUX,
        ).forEach { name -> check(put(name, LocalToolRequirement(RootRequirement.PERSIST)) == null) }
        VulnSchemas.names.forEach { name ->
            check(put(name, LocalToolRequirement(RootRequirement.PARTIAL)) == null) { "Duplicate vuln tool: $name" }
        }
    }

    override fun declare(tools: JSONArray, options: ToolProviderOptions) {
        PrivilegeSchemas.appendTo(tools)
        VulnSchemas.appendTo(tools)
    }

    override fun bind(environment: ToolProviderEnvironment): BoundToolProvider = object : BoundToolProvider {
        private fun exec(): (String, Long, Int) -> io.gatta.core.agent.device.BoundedRootCommandExecutor.Result =
            { command, timeout, maxOutput -> environment.rootCommandExecutor.execute(command, timeout, maxOutput) }

        private val persistTools by lazy { io.gatta.core.agent.privilege.PersistPartitionTools(exec()) }
        private val vulnTools by lazy { io.gatta.core.agent.privilege.vulndb.VulnTools(environment.context, exec()) }
        private val vulnAttempts by lazy { io.gatta.core.agent.privilege.vulndb.VulnAttemptRunner(environment.context, exec()) }
        private val drill by lazy { PrivilegeDegradeDrill { call -> environment.reentrant(call) } }

        override fun execute(name: String, args: JSONObject): AgentModelClient.ToolResult {
            val content = when (name) {
                PrivilegeSchemas.PRIVILEGE_STATUS -> PrivilegeSchemas.status(environment.context)
                PrivilegeSchemas.PRIVILEGE_DEGRADE_AUDIT -> PrivilegeSchemas.degradeAudit(environment.context)
                PrivilegeSchemas.PRIVILEGE_DEGRADE_DRILL -> drill.run()
                PrivilegeSchemas.PERSIST_PARTITION_BACKUP -> persistTools.backup(args)
                PrivilegeSchemas.PERSIST_WRITE_PARTITION -> persistTools.writePartition(args)
                PrivilegeSchemas.PERSIST_SET_SELINUX -> persistTools.setSelinux(args)
                in io.gatta.core.agent.privilege.vulndb.VulnTools.names -> vulnTools.execute(name, args)
                in io.gatta.core.agent.privilege.vulndb.VulnAttemptRunner.names -> vulnAttempts.execute(name, args)
                else -> io.gatta.core.agent.privilege.escalation.EscalationLedger.execute(
                    environment.context, name, args, exec(),
                )
            }
            return AgentModelClient.ToolResult(content)
        }
    }
}
