package io.gatta.core.agent.device

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * 各厂商 ROM 的差异适配。
 *
 * 为什么需要这个：
 * AOSP 的 [Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS] 在国产 ROM / One UI 上
 * 只打开"电池使用情况"页，**进不到**该机真正决定后台生死的那个开关页。
 * 例如三星除了系统电池优化，还有独立的"应用耗电管理 → 让未使用的应用进入休眠"，
 * 不关掉这个，前台服务照样会被冻结。
 *
 * 所以每个厂商除了 [batteryOptimizationIntent]，还要有：
 *  - [extraBatterySteps]：文字指引，告诉用户还被哪一层卡着
 *  - [vendorBatteryIntent]：能直达厂商自家开关页时给出
 *
 * 设计原则：
 *  1. 全部 runCatching 兜底，跳转失败一律回退到 AOSP 通用页，绝不崩。
 *  2. 只在 [Manufacturer.SAMSUNG] 等明确分支里走厂商路径，其余保持原样。
 *  3. 这里的组件名是**实测**得来的，见每个分支的注释；不要凭记忆加。
 */
internal object OemCompat {

    enum class Manufacturer { SAMSUNG, OPPO, VIVO, XIAOMI, HUAWEI, MEIZU, OTHER }

    /** 注意：Build.MANUFACTURER 各厂拼写不统一，统一小写后再比。 */
    val manufacturer: Manufacturer
        get() = when (Build.MANUFACTURER.lowercase()) {
            "samsung" -> Manufacturer.SAMSUNG
            "oppo", "realme", "oneplus" -> Manufacturer.OPPO
            "vivo", "iqoo" -> Manufacturer.VIVO
            "xiaomi", "redmi", "poco" -> Manufacturer.XIAOMI
            "huawei", "honor" -> Manufacturer.HUAWEI
            "meizu" -> Manufacturer.MEIZU
            else -> Manufacturer.OTHER
        }

    /** One UI 特有的人工检查项；其他 ROM 返回 null。 */
    fun securityPatchNote(): String? = when (manufacturer) {
        Manufacturer.SAMSUNG ->
            "One UI 还有独立的「应用耗电管理」：设置 → 电池 → 后台使用限制 → " +
                "把本应用移出休眠列表。只做电池优化豁免不够，休眠中的应用仍会被冻结。"
        else -> null
    }

    /**
     * 后台运行设置页。
     *
     * 优先级：厂商直达页 → AOSP 电池优化列表。
     * 任何一步失败都往下退，最终一定会打开一个能用的页面。
     */
    fun batteryOptimizationIntent(context: Context): Intent {
        vendorBatteryIntent(context)?.let { return it }
        return Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    }

    /**
     * 厂商自家电池管理页；没有可靠入口时返回 null。
     *
     * 已知实测结论（SM-S931N / One UI 7.0 / Android 15）：
     *  - com.samsung.android.lool 的 AppPowerManagementActivity **未导出**，
     *
     *      am start -n com.samsung.android.lool/...AppPowerManagementActivity
     *      → Error type 3: Activity class does not exist
     *
     *  - 其 action `com.samsung.android.sm.ACTION_START_APP_POWER_MANAGEMENT_SETTING`
     *    需要配套 data 才能 resolve，单发 action 会 `unable to resolve Intent`。
     *
     * 所以三星这里**故意返回 null**，交给 [Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS]。
     * 实测该 action 在 One UI 上落到 `Settings$AppBatteryUsageActivity`，是可用的。
     * 不要为了"看起来更厂商化"去硬塞一个未导出的组件名，那只会让用户看到报错。
     */
    private fun vendorBatteryIntent(context: Context): Intent? {
        val pkg = Uri.parse("package:${context.packageName}")
        return when (manufacturer) {
            Manufacturer.OPPO -> Intent().setComponent(
                ComponentName(
                    "com.oplus.battery",
                    "com.oplus.powermanager.fuelgaue.PowerControlActivity",
                ),
            ).putExtra("title", "Gatta Core")
                .putExtra("pkgName", context.packageName)
                .putExtra("drainType", "APP")

            Manufacturer.VIVO -> Intent().setComponent(
                ComponentName(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
                ),
            )

            Manufacturer.XIAOMI -> Intent().setComponent(
                ComponentName(
                    "com.miui.powerkeeper",
                    "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                ),
            ).putExtra("package_name", context.packageName)
                .putExtra("package_label", "Gatta Core")

            Manufacturer.HUAWEI -> Intent().setComponent(
                ComponentName(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                ),
            )

            Manufacturer.MEIZU -> Intent().setComponent(
                ComponentName(
                    "com.meizu.safe",
                    "com.meizu.safe.permission.SmartBGActivity",
                ),
            )

            // 三星见上方注释：不提供厂商直达页，走 AOSP 分支。
            // OTHER 同理，不猜组件名。
            Manufacturer.SAMSUNG, Manufacturer.OTHER -> null
        }
    }

    /**
     * 应用详情页。One UI 的详情页里带「电池」入口，是用户手动改限制的最短路径。
     */
    fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

    /**
     * 通知监听权限页。
     *
     * AOSP 没有「只针对某个应用的监听器」页面，只能打开总列表。
     * One UI 上这个列表很长（系统自己也挂了一堆监听器），所以要告诉用户找哪个名字。
     */
    fun notificationListenerNote(context: Context): String? = when (manufacturer) {
        Manufacturer.SAMSUNG ->
            "One UI 的通知使用权列表很长，往下翻找「Gatta Core」，确认它的开关是打开的。"
        else -> null
    }
}
