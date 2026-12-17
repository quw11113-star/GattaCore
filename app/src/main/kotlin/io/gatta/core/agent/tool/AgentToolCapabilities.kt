package io.gatta.core.agent.tool

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import io.gatta.core.GattaApp
import io.gatta.core.agent.accessibility.AgentAccessibilityService
import io.gatta.core.agent.accessibility.AccessibilityProtectionClient
import io.gatta.core.agent.device.AgentNotificationHistoryService
import io.gatta.core.agent.device.RootAccessState
import io.gatta.core.agent.device.RootAccess
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** 每轮冻结的运行条件；不包含用户开关，也不触发授权请求。 */
internal data class AgentToolCapabilities(
    /** 保留布尔入口以兼容全部既有调用点；等价于 [tier] 至少为 ROOT_TEMP。 */
    val rootAvailable: Boolean,
    val rootState: RootAccessState? = null,
    /** 本轮冻结的权限档位。旧调用点只传 rootAvailable 时，由它推导。 */
    val tier: io.gatta.core.agent.privilege.PrivilegeTier =
        if (rootAvailable) {
            io.gatta.core.agent.privilege.PrivilegeTier.ROOT_TEMP
        } else {
            io.gatta.core.agent.privilege.PrivilegeTier.NONE
        },
    val lsposedAvailable: Boolean = false,
    val accessibilityAvailable: Boolean = true,
    val accessibilityRecoveryAvailable: Boolean = false,
    val notificationsAllowed: Boolean = true,
    val usageAllowed: Boolean = true,
    val locationAllowed: Boolean = true,
    val colorOs: Boolean = true,
    val calendarReadable: Boolean = true,
    val calendarWritable: Boolean = true,
    val flashlightAvailable: Boolean = true,
    val hotspotAvailable: Boolean = true,
    val nfcAvailable: Boolean = true,
    val nightLightAvailable: Boolean = true,
    /** 渗透模式：关闭时漏洞库与尝试会话工具从目录消失，提权通道管理（escalation_*）保留。 */
    val penetrationMode: Boolean = false,
) {
    private val shellAvailable: Boolean
        get() = tier.atLeast(io.gatta.core.agent.privilege.PrivilegeTier.SHELL)

    /**
     * root 状态在外部发生变化时，同步修正 [rootAvailable] 与 [tier]。
     *
     * **不要用 `copy(rootAvailable = x)` 代替**：`tier` 的默认值只在构造时按当时的
     * `rootAvailable` 求值，`copy` 不会重算它。于是会造出「rootAvailable=true 但
     * tier=NONE」这种自相矛盾的对象，而 `unavailableCode` 第 55 行判的是 tier——
     * 结果就是权限卡片对一个已经拿到 root 的设备报「需要 Root」，
     * 用户点进去也找不到该怎么修。
     *
     * 反过来同样坏：root 被撤销后 rootAvailable=false 而 tier 仍为 ROOT_TEMP，
     * 卡片显示可用，一点就失败。
     *
     * 规则：
     * - 已经到 ROOT_PERSIST 的（探针给出的真值）不动，那是比 root 授权更强的证据；
     * - 已授权且 tier 已经不低于 ROOT_TEMP 的保持原样，避免把 PERSIST 之外的更高档降掉；
     * - 已授权但 tier 只有 NONE / SHELL 的，抬到 ROOT_TEMP；
     * - 未授权且 tier 恰好是 ROOT_TEMP（由 root 推出）的，降回 NONE；
     * - 未授权且 tier 是 SHELL 的保留——那是 Shizuku 借来的身份，与 root 无关。
     *
     * `rootAvailable` 一律由修正后的 tier 反推，与 [capture] 的语义保持一致。
     */
    fun withRootState(granted: Boolean): AgentToolCapabilities {
        val persist = io.gatta.core.agent.privilege.PrivilegeTier.ROOT_PERSIST
        val rootTemp = io.gatta.core.agent.privilege.PrivilegeTier.ROOT_TEMP
        val none = io.gatta.core.agent.privilege.PrivilegeTier.NONE
        val next = when {
            tier.atLeast(persist) -> tier
            granted && tier.atLeast(rootTemp) -> tier
            granted -> rootTemp
            tier == rootTemp -> none
            else -> tier
        }
        return copy(
            rootAvailable = next.atLeast(rootTemp),
            tier = next,
        )
    }

    fun unavailableCode(name: String, arguments: JSONObject = JSONObject()): String? {
        if (name in setOf("get_flashlight", "set_flashlight") && !flashlightAvailable) return "DEVICE_UNSUPPORTED"
        if (name in setOf("get_hotspot", "set_hotspot") && !hotspotAvailable) return "DEVICE_UNSUPPORTED"
        val requirement = AgentToolRequirements.find(name) ?: return "UNKNOWN_TOOL"
        // 判据统一走 effectiveRequiredTier，不再用 rootAvailable 布尔：
        // 布尔把 ROOT_TEMP 当成「root 齐全」，PERSIST 工具在临时 root 下会被误判成可用。
        val required = AgentToolRequirements.effectiveRequiredTier(name, arguments)
        if (required.level > tier.level) {
            return when (required) {
                io.gatta.core.agent.privilege.PrivilegeTier.SHELL -> "SHELL_REQUIRED"
                else -> "ROOT_REQUIRED"
            }
        }
        if (requirement.lsposedRequirement == LsposedRequirement.REQUIRED && !lsposedAvailable) return "LSPOSED_REQUIRED"
        if (requirement.colorOs && !colorOs) return "DEVICE_UNSUPPORTED"
        if (requirement.accessibility && !accessibilityAvailable && !accessibilityRecoveryAvailable) {
            return "ACCESSIBILITY_UNAVAILABLE"
        }
        return when (requirement.systemAccess) {
            ToolSystemAccess.CALENDAR_READ -> if (rootAvailable || calendarReadable) null else "CALENDAR_PERMISSION_REQUIRED"
            ToolSystemAccess.CALENDAR_WRITE -> if (rootAvailable || calendarWritable) null else "CALENDAR_PERMISSION_REQUIRED"
            ToolSystemAccess.NONE -> null
            ToolSystemAccess.NOTIFICATIONS -> if (notificationsAllowed ||
                (rootAvailable && (name == "recent_notifications" ||
                    (name == "search_personal_orders" && colorOs)))
            ) null else "NOTIFICATION_ACCESS_REQUIRED"
            ToolSystemAccess.USAGE -> if (usageAllowed) null else "APP_USAGE_ACCESS_REQUIRED"
            ToolSystemAccess.LOCATION -> if (locationAllowed) null else "LOCATION_PERMISSION_REQUIRED"
        }
    }

    fun project(tools: JSONArray): JSONArray {
        val rootProjected = AgentToolRequirements.project(
            tools,
            rootAvailable,
            shellAvailable,
            persistAvailable = tier.atLeast(io.gatta.core.agent.privilege.PrivilegeTier.ROOT_PERSIST),
        )
        return JSONArray().also { visible ->
            for (index in 0 until rootProjected.length()) {
                val tool = rootProjected.getJSONObject(index)
                val name = tool.getJSONObject("function").getString("name")
                if (!penetrationMode && name in PENETRATION_ONLY_TOOLS) continue
                if (unavailableCode(name) == null) {
                    if (name in setOf("get_device_state", "set_device_state") && (!nfcAvailable || !nightLightAvailable)) {
                        val target = tool.getJSONObject("function").getJSONObject("parameters").getJSONObject("properties").getJSONObject("target")
                        val projectedTargets = target.getJSONArray("enum")
                        target.put("enum", JSONArray().apply {
                            for (i in 0 until projectedTargets.length()) {
                                val value = projectedTargets.getString(i)
                                if (value == "nfc" && !nfcAvailable || value == "night_light" && !nightLightAvailable) continue
                                put(value)
                            }
                        })
                    }
                    visible.put(tool)
                }
            }
        }
    }

    companion object {
        /** 只在渗透模式（带漏洞库）下可见：漏洞库读写与单洞尝试会话。提权通道管理不属于这里。 */
        private val PENETRATION_ONLY_TOOLS: Set<String> = setOf(
            "vulndb_list", "vulndb_get", "vulndb_upsert", "vulndb_delete", "vulndb_match",
            "vuln_attempt_start", "vuln_attempt_probe", "vuln_attempt_exec", "vuln_attempt_finish",
            "vuln_attempt_status", "vuln_attempt_list", "vuln_attempt_abort",
            "vuln_chain_start", "vuln_chain_plan", "vuln_chain_stage", "vuln_chain_finish",
        )

        fun isColorOsDevice(): Boolean = Build.MANUFACTURER.lowercase(Locale.ROOT) in
            setOf("oppo", "oneplus", "realme")

        fun capture(context: Context): AgentToolCapabilities {
            val root = RootAccess.state.value
            // 权限档位来自探针缓存；缓存缺失时退化为「有 su = ROOT_TEMP」，
            // 不在这里触发新探测——探测会执行 su，可能在每轮对话里弹授权窗。
            // 缓存里的档位可能落后于现场：Shizuku 在 App 之外被启动或授权，
            // 探测不会因此重跑。这里把现场通道合进来再算档位，否则目录投影会按 none 把
            // SHELL 档工具也藏起来，模型连调用机会都没有。
            val profile = io.gatta.core.agent.privilege.PrivilegeProfileStore.current
                .mergedWithLive(io.gatta.core.agent.privilege.ShizukuBridge.status())
            val tier = when {
                profile.tier != io.gatta.core.agent.privilege.PrivilegeTier.NONE -> profile.tier
                root.isGranted -> io.gatta.core.agent.privilege.PrivilegeTier.ROOT_TEMP
                else -> io.gatta.core.agent.privilege.PrivilegeTier.NONE
            }
            return AgentToolCapabilities(
                rootAvailable = tier.atLeast(io.gatta.core.agent.privilege.PrivilegeTier.ROOT_TEMP),
                rootState = root,
                tier = tier,
                lsposedAvailable = GattaApp.serviceInstance != null,
                accessibilityAvailable = AgentAccessibilityService.isAvailable(),
                accessibilityRecoveryAvailable = GattaApp.serviceInstance != null &&
                    AccessibilityProtectionClient.isEnabled(context),
                notificationsAllowed = AgentNotificationHistoryService.isEnabled(context),
                usageAllowed = AgentPersonalContextTools.hasUsageAccess(context),
                locationAllowed = context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED &&
                    (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED),
                colorOs = isColorOsDevice(),
                calendarReadable = io.gatta.core.agent.device.CalendarPermissions.granted(context, false),
                calendarWritable = io.gatta.core.agent.device.CalendarPermissions.granted(context, true),
                flashlightAvailable = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH),
                hotspotAvailable = Build.VERSION.SDK_INT >= 36,
                nfcAvailable = context.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC),
                nightLightAvailable = context.resources.getIdentifier("config_nightDisplayAvailable", "bool", "android").let { it != 0 && context.resources.getBoolean(it) },
            )
        }
    }
}
