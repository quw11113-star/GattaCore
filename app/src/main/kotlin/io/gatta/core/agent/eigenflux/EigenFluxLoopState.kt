package io.gatta.core.agent.eigenflux

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * 外循环的运行状态。
 *
 * **与凭据分开存**：凭据那个 DataStore 里有私钥，
 * 这里只是"多久跑一次、上次跑了没、排程活着没"，混在一起没必要。
 *
 * 存的是**可观测的事实**，不是愿望：
 * - [lastRunAt] 只有真的跑完一轮才写
 * - [scheduledAt] 只有真的把闹钟排上去才写
 * 所以在界面上这两个时间对不上，就是"排了但没跑"，能看出来。
 */
private val Context.eigenFluxLoopDataStore by preferencesDataStore(name = "eigenflux_loop")

internal object EigenFluxLoopState {

    private val KEY_ENABLED = booleanPreferencesKey("enabled")
    private val KEY_INTERVAL = intPreferencesKey("interval_minutes")
    private val KEY_LAST_RUN = longPreferencesKey("last_run_at")
    private val KEY_LAST_RESULT = intPreferencesKey("last_result_code")
    private val KEY_LAST_MESSAGE_LEN = intPreferencesKey("last_message_length")
    private val KEY_SCHEDULED_AT = longPreferencesKey("scheduled_at")
    private val KEY_RUNS_TOTAL = intPreferencesKey("runs_total")
    /** 上一轮看到的未读私信数。只存数字，不存正文。 */
    private val KEY_UNREAD = intPreferencesKey("unread_total")
    /** 上一轮看到的新条目条数（相对上轮）。 */
    private val KEY_NEW_ITEMS = intPreferencesKey("new_items")

    /** 一轮的结果，只留代码和长度——**不留正文**，避免把 feed 内容写进本地状态。 */
    const val RESULT_OK = 0
    const val RESULT_NO_CREDENTIALS = 1
    const val RESULT_AUTH = 2
    const val RESULT_NETWORK = 3
    const val RESULT_OTHER = 4

    fun enabled(context: Context): Boolean = runCatching {
        kotlinx.coroutines.runBlocking {
            context.applicationContext.eigenFluxLoopDataStore.data
                .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
                .map { it[KEY_ENABLED] ?: false }
                .first()
        }
    }.getOrDefault(false)

    suspend fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.eigenFluxLoopDataStore.edit { it[KEY_ENABLED] = enabled }
    }

    fun intervalMinutes(context: Context): Int = runCatching {
        kotlinx.coroutines.runBlocking {
            context.applicationContext.eigenFluxLoopDataStore.data
                .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
                .map { (it[KEY_INTERVAL] ?: EigenFluxScheduler.MIN_INTERVAL_MINUTES).coerceAtLeast(EigenFluxScheduler.MIN_INTERVAL_MINUTES) }
                .first()
        }
    }.getOrDefault(EigenFluxScheduler.MIN_INTERVAL_MINUTES)

    suspend fun setIntervalMinutes(context: Context, minutes: Int) {
        context.applicationContext.eigenFluxLoopDataStore.edit {
            it[KEY_INTERVAL] = minutes.coerceAtLeast(EigenFluxScheduler.MIN_INTERVAL_MINUTES)
        }
    }

    fun lastRunAt(context: Context): Long = runCatching {
        kotlinx.coroutines.runBlocking {
            context.applicationContext.eigenFluxLoopDataStore.data
                .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
                .map { it[KEY_LAST_RUN] ?: 0L }
                .first()
        }
    }.getOrDefault(0L)

    /**
     * @param unreadTotal 这一轮看到的未读私信总数。只记数，**不记正文**。
     * @param newItems    相对上一轮新增的 feed 条目数。
     */
    suspend fun recordRun(
        context: Context,
        resultCode: Int,
        messageLength: Int,
        unreadTotal: Int = 0,
        newItems: Int = 0,
    ) {
        context.applicationContext.eigenFluxLoopDataStore.edit { prefs ->
            prefs[KEY_LAST_RUN] = System.currentTimeMillis()
            prefs[KEY_LAST_RESULT] = resultCode
            prefs[KEY_LAST_MESSAGE_LEN] = messageLength
            prefs[KEY_UNREAD] = unreadTotal
            prefs[KEY_NEW_ITEMS] = newItems
            prefs[KEY_RUNS_TOTAL] = (prefs[KEY_RUNS_TOTAL] ?: 0) + 1
            // 跑完就把排程标记清掉，等下一次真的排上再写
            prefs[KEY_SCHEDULED_AT] = 0L
        }
    }

    fun recordScheduled(context: Context, atMillis: Long, minutes: Int) {
        kotlinx.coroutines.runBlocking {
            context.applicationContext.eigenFluxLoopDataStore.edit { prefs ->
                prefs[KEY_SCHEDULED_AT] = atMillis
                prefs[KEY_INTERVAL] = minutes
            }
        }
    }

    fun recordCancelled(context: Context) {
        kotlinx.coroutines.runBlocking {
            context.applicationContext.eigenFluxLoopDataStore.edit { prefs ->
                prefs[KEY_SCHEDULED_AT] = 0L
            }
        }
    }

    fun scheduledAt(context: Context): Long = runCatching {
        kotlinx.coroutines.runBlocking {
            context.applicationContext.eigenFluxLoopDataStore.data
                .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
                .map { it[KEY_SCHEDULED_AT] ?: 0L }
                .first()
        }
    }.getOrDefault(0L)

    fun runsTotal(context: Context): Int = runCatching {
        kotlinx.coroutines.runBlocking {
            context.applicationContext.eigenFluxLoopDataStore.data
                .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
                .map { it[KEY_RUNS_TOTAL] ?: 0 }
                .first()
        }
    }.getOrDefault(0)

    fun lastResultCode(context: Context): Int = runCatching {
        kotlinx.coroutines.runBlocking {
            context.applicationContext.eigenFluxLoopDataStore.data
                .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
                .map { it[KEY_LAST_RESULT] ?: -1 }
                .first()
        }
    }.getOrDefault(-1)

    /** 上一轮看到的未读私信总数。 */
    fun unreadTotal(context: Context): Int = runCatching {
        kotlinx.coroutines.runBlocking {
            context.applicationContext.eigenFluxLoopDataStore.data
                .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
                .map { it[KEY_UNREAD] ?: 0 }
                .first()
        }
    }.getOrDefault(0)

    /** 上一轮相对更早新增的 feed 条目数。 */
    fun newItems(context: Context): Int = runCatching {
        kotlinx.coroutines.runBlocking {
            context.applicationContext.eigenFluxLoopDataStore.data
                .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
                .map { it[KEY_NEW_ITEMS] ?: 0 }
                .first()
        }
    }.getOrDefault(0)
}
