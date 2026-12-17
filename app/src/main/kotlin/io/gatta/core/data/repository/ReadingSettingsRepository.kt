package io.gatta.core.data.repository

import io.gatta.core.data.datastore.SettingsDataStore
import io.gatta.core.data.model.ReadingSettings
import kotlinx.coroutines.flow.Flow

/**
 * 阅读设置读写入口。
 *
 * 与 [AppearanceSettingsRepository] 分开：外观管视觉风格，阅读管可读性，
 * 两者约束不同，分开后也能各自独立演进。
 */
object ReadingSettingsRepository {
    fun settingsFlow(): Flow<ReadingSettings> = SettingsDataStore.readingSettingsFlow()

    suspend fun settings(): ReadingSettings = SettingsDataStore.settings().reading

    suspend fun update(settings: ReadingSettings) {
        SettingsDataStore.setReadingSettings(settings)
    }

    suspend fun update(transform: (ReadingSettings) -> ReadingSettings) {
        SettingsDataStore.updateReadingSettings(transform)
    }
}
