package io.gatta.core.data.repository

import io.gatta.core.data.datastore.SettingsDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/** Persisted scheduler settings. The UI may observe the clamped value and update it without touching task records. */
internal object SubagentTaskSettingsRepository {
    const val DEFAULT_MAX_CONCURRENCY = 3
    const val MIN_MAX_CONCURRENCY = 1
    const val MAX_MAX_CONCURRENCY = 8

    fun maxConcurrencyFlow(): Flow<Int> = SettingsDataStore.subagentMaxConcurrencyFlow()

    suspend fun maxConcurrency(): Int = maxConcurrencyFlow().first()

    suspend fun setMaxConcurrency(value: Int) {
        SettingsDataStore.setSubagentMaxConcurrency(value.coerceIn(MIN_MAX_CONCURRENCY, MAX_MAX_CONCURRENCY))
    }
}
