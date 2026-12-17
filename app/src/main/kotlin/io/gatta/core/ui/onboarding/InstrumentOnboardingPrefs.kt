package io.gatta.core.ui.onboarding

import android.content.Context

/**
 * Gatta Core 首次启动引导状态持久化。
 * 遵循 GNU GPL-3.0 开源协议，衍生自 Mangi-11/Eta (Copyright © 2026 蛮吉)。
 */
object InstrumentOnboardingPrefs {
    private const val PREF_NAME = "gatta_core_onboarding_prefs"
    private const val KEY_COMPLETED = "onboarding_completed_v1"
    private const val KEY_GPL_ACK = "gpl3_acknowledged_v1"
    private const val KEY_RUNTIME_MODE = "runtime_mode"
    private const val KEY_LINUX_DISTRO = "linux_distro"

    fun isCompleted(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_COMPLETED, false)
    }

    fun getRuntimeMode(context: Context): String {
        return prefs(context).getString(KEY_RUNTIME_MODE, "proot") ?: "proot"
    }

    fun getDistro(context: Context): String {
        return prefs(context).getString(KEY_LINUX_DISTRO, "debian") ?: "debian"
    }

    fun markCompleted(
        context: Context,
        runtimeMode: String,
        distro: String,
    ) {
        prefs(context).edit()
            .putBoolean(KEY_COMPLETED, true)
            .putBoolean(KEY_GPL_ACK, true)
            .putString(KEY_RUNTIME_MODE, runtimeMode)
            .putString(KEY_LINUX_DISTRO, distro)
            .apply()
    }

    fun reset(context: Context) {
        prefs(context).edit()
            .putBoolean(KEY_COMPLETED, false)
            .apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
}
