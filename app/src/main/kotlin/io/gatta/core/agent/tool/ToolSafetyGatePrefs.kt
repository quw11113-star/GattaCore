package io.gatta.core.agent.tool

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.gatta.core.agent.runtime.AgentAppContext
import io.gatta.core.config.Prefs

/**
 * 高危系统命令 0.6s 物理放行门控的跨进程持久化开关（默认开启，仅作用于对话模式）。
 */
internal object ToolSafetyGatePrefs {
    private const val PREF_KEY = "agent_tool_safety_gate_dialog_enabled"
    private const val FALLBACK_PREFS = "gatta_tool_safety_gate"

    var enabledState by mutableStateOf(true)
        private set

    fun isDialogGateEnabled(context: Context? = null): Boolean {
        val prefs = Prefs.localAgentPreferences()
            ?: (context ?: AgentAppContext.resolve())
                ?.applicationContext
                ?.getSharedPreferences(FALLBACK_PREFS, Context.MODE_PRIVATE)
        val value = runCatching { prefs?.getBoolean(PREF_KEY, true) }.getOrNull() ?: true
        if (enabledState != value) enabledState = value
        return value
    }

    fun setDialogGateEnabled(context: Context, enabled: Boolean) {
        enabledState = enabled
        val prefs = Prefs.localAgentPreferences()
            ?: context.applicationContext.getSharedPreferences(FALLBACK_PREFS, Context.MODE_PRIVATE)
        runCatching { prefs.edit().putBoolean(PREF_KEY, enabled).apply() }
    }
}
