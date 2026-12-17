package io.gatta.core.core.boot

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import io.gatta.core.ui.MainActivity

/**
 * 安装/更新之后的自续接。
 *
 * **要解决什么**：执行 `pm install` 会杀掉当前进程。装完新进程起来了，
 * 但没有任何东西把界面叫回来，只能等用户手动找 App、手动说话。
 *
 * **设计边界（有意为之）**：
 * - 默认**关闭**。自动拉起界面是侵入性行为，必须用户显式打开。
 * - 只把界面拉起来，**不自动发消息**。
 *   自动发消息等于代替用户说话，那是越权，不做。
 * - 续接文本由用户自己填，作为提示放在界面上，用户自己点发送。
 * - 跑在 `MY_PACKAGE_REPLACED` 广播里，**不依赖 root**。
 */
internal object GattaCoreResumeAfterInstall {

    private const val PREFS = "gatta_core_resume"
    private const val ENABLED = "enabled"
    private const val MESSAGE = "message"
    private const val LAST_AT = "last_at"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(ENABLED, false)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(ENABLED, on).apply()
    }

    /** 续接提示文本。留空表示只拉起界面，不显示任何提示。 */
    fun message(context: Context): String = prefs(context).getString(MESSAGE, "").orEmpty()

    fun setMessage(context: Context, value: String) {
        prefs(context).edit().putString(MESSAGE, value.take(MAX_MESSAGE)).apply()
    }

    /** 包被替换后调用：把界面拉回来，并把续接提示带过去。 */
    fun onPackageReplaced(context: Context) {
        if (!isEnabled(context)) return
        // 某些 ROM 会连发两次广播，加最小间隔防抖。
        val last = prefs(context).getLong(LAST_AT, 0L)
        val now = System.currentTimeMillis()
        if (now - last < MIN_INTERVAL_MS) return
        prefs(context).edit().putLong(LAST_AT, now).apply()

        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_RESUME_AFTER_INSTALL)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_RESUME_TEXT, message(context).trim()),
            )
        }
    }

    private const val MAX_MESSAGE = 2000
    private const val MIN_INTERVAL_MS = 15_000L
}
