package io.gatta.core.trucksim

import android.content.Context

/** 副驾驶连哪一个 PC。 */
data class TruckSimEndpoint(val host: String, val port: Int)

object TruckSimPrefs {

    private const val FILE = "truck_sim_prefs"
    private const val KEY_HOST = "host"
    private const val KEY_PORT = "port"
    private const val KEY_MAP = "map_enabled"

    const val DEFAULT_HOST = "192.168.1.10"
    const val DEFAULT_PORT = 8080

    fun read(context: Context): TruckSimEndpoint {
        val sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val host = sp.getString(KEY_HOST, DEFAULT_HOST)?.takeIf { it.isNotBlank() } ?: DEFAULT_HOST
        val port = sp.getInt(KEY_PORT, DEFAULT_PORT).takeIf { it in 1..65535 } ?: DEFAULT_PORT
        return TruckSimEndpoint(host, port)
    }

    fun save(context: Context, endpoint: TruckSimEndpoint) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HOST, endpoint.host.trim())
            .putInt(KEY_PORT, endpoint.port)
            .apply()
    }

    /** 有没有被用户（或自动查找）真正保存过地址。首次进入时用来决定要不要直接扫。 */
    fun hasSaved(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).contains(KEY_HOST)

    fun mapEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_MAP, true)

    fun setMapEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MAP, enabled)
            .apply()
    }
}
