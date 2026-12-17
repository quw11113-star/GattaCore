package io.gatta.core.data.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.gatta.core.data.model.AppearanceAccentColor
import io.gatta.core.data.model.AppearancePaletteStyle
import io.gatta.core.data.model.AppearanceSettings
import io.gatta.core.data.model.AppearanceThemeMode
import io.gatta.core.data.model.AppearanceTopBarBlurStyle
import io.gatta.core.data.model.BackgroundImageSettings
import io.gatta.core.data.model.DEFAULT_BODY_FONT_SIZE
import io.gatta.core.data.model.DEFAULT_BODY_LETTER_SPACING
import io.gatta.core.data.model.DEFAULT_BODY_LINE_HEIGHT
import io.gatta.core.data.model.DEFAULT_MESSAGE_MAX_WIDTH
import io.gatta.core.data.model.DEFAULT_PARAGRAPH_SPACING
import io.gatta.core.data.model.ImageGenerationSettings
import io.gatta.core.data.model.EigenFluxSettings
import io.gatta.core.data.model.PcControlSettings
import io.gatta.core.data.model.ReadingPreset
import io.gatta.core.data.model.ReadingSettings
import io.gatta.core.data.model.SpeechSettings
import io.gatta.core.data.model.SubagentSettings
import io.gatta.core.data.model.WebToolsSettings
import kotlinx.serialization.json.Json
import io.gatta.core.data.model.Settings
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

internal object SettingsDataStore {
    private val SPEECH_SETTINGS = stringPreferencesKey("speech_settings_v1")
    private val WEB_TOOLS_SETTINGS = stringPreferencesKey("web_tools_settings_v1")
    private val SUBAGENT_SETTINGS = stringPreferencesKey("subagent_settings_v1")
    private val SUBAGENT_MAX_CONCURRENCY = intPreferencesKey("subagent_max_concurrency_v1")
    private val IMAGE_GENERATION_SETTINGS = stringPreferencesKey("image_generation_settings_v1")
    private val PC_CONTROL_SETTINGS = stringPreferencesKey("pc_control_settings_v1")
    private val EIGENFLUX_SETTINGS = stringPreferencesKey("eigenflux_settings_v1")
    private val speechJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun speechSettingsFlow(): Flow<SpeechSettings> {
        ensureInitialized()
        return dataStore.data.map { prefs ->
            prefs[SPEECH_SETTINGS]?.let { speechJson.decodeFromString<SpeechSettings>(it) }
                ?: SpeechSettings()
        }
    }

    suspend fun speechSettings() = speechSettingsFlow().first()

    suspend fun setSpeechSettings(settings: SpeechSettings) {
        ensureInitialized()
        dataStore.edit { it[SPEECH_SETTINGS] = speechJson.encodeToString(settings) }
    }

    fun webToolsSettingsFlow(): Flow<WebToolsSettings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { prefs ->
                prefs[WEB_TOOLS_SETTINGS]?.let { raw ->
                    runCatching { speechJson.decodeFromString<WebToolsSettings>(raw) }.getOrNull()
                } ?: WebToolsSettings()
            }
    }

    suspend fun webToolsSettings(): WebToolsSettings = webToolsSettingsFlow().first()

    suspend fun setWebToolsSettings(settings: WebToolsSettings) {
        ensureInitialized()
        dataStore.edit { it[WEB_TOOLS_SETTINGS] = speechJson.encodeToString(settings) }
    }

    fun pcControlSettingsFlow(): Flow<PcControlSettings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { prefs ->
                prefs[PC_CONTROL_SETTINGS]?.let { raw ->
                    runCatching { speechJson.decodeFromString<PcControlSettings>(raw) }.getOrNull()
                } ?: PcControlSettings()
            }
    }

    suspend fun pcControlSettings(): PcControlSettings = pcControlSettingsFlow().first()

    suspend fun setPcControlSettings(settings: PcControlSettings) {
        ensureInitialized()
        dataStore.edit { it[PC_CONTROL_SETTINGS] = speechJson.encodeToString(settings) }
    }

    fun eigenFluxSettingsFlow(): Flow<EigenFluxSettings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { prefs ->
                prefs[EIGENFLUX_SETTINGS]?.let { raw ->
                    runCatching { speechJson.decodeFromString<EigenFluxSettings>(raw) }.getOrNull()
                } ?: EigenFluxSettings()
            }
    }

    suspend fun eigenFluxSettings(): EigenFluxSettings = eigenFluxSettingsFlow().first()

    suspend fun setEigenFluxSettings(settings: EigenFluxSettings) {
        ensureInitialized()
        dataStore.edit { it[EIGENFLUX_SETTINGS] = speechJson.encodeToString(settings) }
    }

    fun subagentSettingsFlow(): Flow<SubagentSettings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { prefs ->
                prefs[SUBAGENT_SETTINGS]?.let { raw ->
                    runCatching { speechJson.decodeFromString<SubagentSettings>(raw) }.getOrNull()
                } ?: SubagentSettings()
            }
    }

    suspend fun subagentSettings(): SubagentSettings = subagentSettingsFlow().first()

    fun subagentMaxConcurrencyFlow(): Flow<Int> {
        ensureInitialized()
        return dataStore.data
            .catch { cause -> if (cause is IOException) emit(emptyPreferences()) else throw cause }
            .map { prefs -> (prefs[SUBAGENT_MAX_CONCURRENCY] ?: 3).coerceIn(1, 8) }
    }

    suspend fun setSubagentMaxConcurrency(value: Int) {
        ensureInitialized()
        dataStore.edit { it[SUBAGENT_MAX_CONCURRENCY] = value.coerceIn(1, 8) }
    }
    suspend fun setSubagentSettings(settings: SubagentSettings) {
        ensureInitialized()
        dataStore.edit { it[SUBAGENT_SETTINGS] = speechJson.encodeToString(settings) }
    }

    fun imageGenerationSettingsFlow(): Flow<ImageGenerationSettings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { prefs ->
                prefs[IMAGE_GENERATION_SETTINGS]?.let { raw ->
                    runCatching { speechJson.decodeFromString<ImageGenerationSettings>(raw) }.getOrNull()
                } ?: ImageGenerationSettings()
            }
    }

    suspend fun imageGenerationSettings(): ImageGenerationSettings = imageGenerationSettingsFlow().first()

    suspend fun setImageGenerationSettings(settings: ImageGenerationSettings) {
        ensureInitialized()
        dataStore.edit { it[IMAGE_GENERATION_SETTINGS] = speechJson.encodeToString(settings) }
    }

    private const val STORE_NAME = "gatta_settings"

    private val SELECTED_PROVIDER_ID = stringPreferencesKey("selected_provider_id")
    private val SELECTED_MODEL_ID = stringPreferencesKey("selected_model_id")
    private val OFFICIAL_MODEL_CATALOG_REVISION = intPreferencesKey("official_model_catalog_revision")
    private val MEMORY_ENABLED = booleanPreferencesKey("memory_enabled")
    private val LINUX_DISTRIBUTION = stringPreferencesKey("linux_distribution")
    private val APPEARANCE_THEME_MODE = stringPreferencesKey("appearance_theme_mode")
    private val APPEARANCE_MONET_ENABLED = booleanPreferencesKey("appearance_monet_enabled")
    private val APPEARANCE_PALETTE_STYLE = stringPreferencesKey("appearance_palette_style")
    private val APPEARANCE_ACCENT_COLOR = stringPreferencesKey("appearance_accent_color")
    private val APPEARANCE_PURE_BLACK_ENABLED = booleanPreferencesKey("appearance_pure_black_enabled")
    private val APPEARANCE_BLUR_ENABLED = booleanPreferencesKey("appearance_blur_enabled")
    private val APPEARANCE_TOP_BAR_BLUR_STYLE = stringPreferencesKey("appearance_top_bar_blur_style")
    private val APPEARANCE_SWIPE_DISMISS_ENABLED =
        booleanPreferencesKey("appearance_swipe_dismiss_enabled")
    private val APPEARANCE_PREDICTIVE_BACK_ENABLED =
        booleanPreferencesKey("appearance_predictive_back_enabled")
    private val APPEARANCE_INTERFACE_SCALE = floatPreferencesKey("appearance_interface_scale")
    // 背景图相关持久化键
    private val APPEARANCE_BG_ENABLED = booleanPreferencesKey("appearance_bg_enabled")
    private val APPEARANCE_BG_IMAGE_PATH = stringPreferencesKey("appearance_bg_image_path")
    private val APPEARANCE_BG_SCRIM_OPACITY = floatPreferencesKey("appearance_bg_scrim_opacity")
    // 阅读设置持久化键：与外观分开命名，方便将来独立迁移或导出
    private val READING_BODY_FONT_SIZE = floatPreferencesKey("reading_body_font_size")
    private val READING_BODY_LINE_HEIGHT = floatPreferencesKey("reading_body_line_height")
    private val READING_BODY_LETTER_SPACING = floatPreferencesKey("reading_body_letter_spacing")
    private val READING_PARAGRAPH_SPACING = floatPreferencesKey("reading_paragraph_spacing")
    private val READING_MESSAGE_MAX_WIDTH = intPreferencesKey("reading_message_max_width")
    private val READING_CODE_MONOSPACE = booleanPreferencesKey("reading_code_monospace")
    private val READING_CONTRAST_BOOST = booleanPreferencesKey("reading_contrast_boost")
    private val READING_PRESET = stringPreferencesKey("reading_preset")
    private const val SELECTED_MODEL_BY_PROVIDER_PREFIX = "selected_model_id_by_provider."

    private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = STORE_NAME)

    @Volatile
    private lateinit var dataStore: DataStore<Preferences>

    fun init(context: Context) {
        if (!::dataStore.isInitialized) {
            dataStore = context.applicationContext.dataStore
        }
    }

    fun settingsFlow(): Flow<Settings> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) {
                    emit(emptyPreferences())
                } else {
                    throw cause
                }
            }
            .map { preferences -> preferences.toSettings() }
    }

    suspend fun settings(): Settings = settingsFlow().first()

    suspend fun officialModelCatalogRevision(): Int {
        ensureInitialized()
        return dataStore.data.first()[OFFICIAL_MODEL_CATALOG_REVISION] ?: 0
    }

    suspend fun setOfficialModelCatalogRevision(revision: Int) {
        ensureInitialized()
        dataStore.edit { preferences ->
            preferences[OFFICIAL_MODEL_CATALOG_REVISION] = revision
        }
    }

    suspend fun updateSettings(transform: (Settings) -> Settings) {
        ensureInitialized()
        dataStore.edit { prefs ->
            val current = prefs.toSettings()
            val updated = transform(current)
            prefs.putOrRemove(SELECTED_PROVIDER_ID, updated.selectedProviderId)
            prefs.putOrRemove(SELECTED_MODEL_ID, updated.selectedModelId)
            prefs[MEMORY_ENABLED] = updated.memoryEnabled
            prefs.putAppearance(updated.appearance.normalized())
            prefs.putReading(updated.reading.normalized())
        }
    }

    fun selectedProviderIdFlow(): Flow<String?> =
        settingsFlow().map { it.selectedProviderId }

    fun selectedModelIdFlow(): Flow<String?> =
        settingsFlow().map { it.selectedModelId }

    suspend fun selectedModelIdForProvider(providerId: String): String? {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) {
                    emit(emptyPreferences())
                } else {
                    throw cause
                }
            }
            .map { prefs -> prefs[selectedModelByProviderKey(providerId)] }
            .first()
    }

    fun memoryEnabledFlow(): Flow<Boolean> =
        settingsFlow().map { it.memoryEnabled }

    fun linuxDistributionFlow(): Flow<String?> {
        ensureInitialized()
        return dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .map { preferences -> preferences[LINUX_DISTRIBUTION] }
    }

    fun linuxBackendFlow(distribution: String): Flow<String?> {
        ensureInitialized()
        return dataStore.data.catch { cause ->
            if (cause is IOException) emit(emptyPreferences()) else throw cause
        }.map { it[stringPreferencesKey("linux_backend.$distribution")] }
    }

    suspend fun setLinuxBackend(distribution: String, backend: String?) {
        ensureInitialized()
        dataStore.edit { preferences ->
            val key = stringPreferencesKey("linux_backend.$distribution")
            if (backend == null) preferences.remove(key) else preferences[key] = backend
        }
    }

    fun appearanceSettingsFlow(): Flow<AppearanceSettings> =
        settingsFlow().map { it.appearance }

    suspend fun setSelectedProviderId(id: String?) {
        updateSettings { it.copy(selectedProviderId = id) }
    }

    suspend fun setSelectedModelId(id: String?) {
        updateSettings { it.copy(selectedModelId = id) }
    }

    suspend fun setSelection(providerId: String?, modelId: String?) {
        ensureInitialized()
        dataStore.edit { prefs ->
            val previousProviderId = prefs[SELECTED_PROVIDER_ID]
            val previousModelId = prefs[SELECTED_MODEL_ID]
            if (previousProviderId != null && previousModelId != null) {
                prefs[selectedModelByProviderKey(previousProviderId)] = previousModelId
            }

            prefs.putOrRemove(SELECTED_PROVIDER_ID, providerId)
            prefs.putOrRemove(SELECTED_MODEL_ID, modelId)
            if (providerId != null && modelId != null) {
                prefs[selectedModelByProviderKey(providerId)] = modelId
            }
        }
    }

    suspend fun clearSelectedModelIdForProvider(providerId: String) {
        ensureInitialized()
        dataStore.edit { prefs ->
            prefs.remove(selectedModelByProviderKey(providerId))
        }
    }

    suspend fun setMemoryEnabled(enabled: Boolean) {
        updateSettings { it.copy(memoryEnabled = enabled) }
    }

    suspend fun setLinuxDistribution(value: String?) {
        ensureInitialized()
        dataStore.edit { preferences -> preferences.putOrRemove(LINUX_DISTRIBUTION, value) }
    }

    suspend fun setAppearanceSettings(settings: AppearanceSettings) {
        updateSettings { it.copy(appearance = settings.normalized()) }
    }

    suspend fun updateAppearanceSettings(transform: (AppearanceSettings) -> AppearanceSettings) {
        updateSettings { settings ->
            settings.copy(appearance = transform(settings.appearance).normalized())
        }
    }

    fun readingSettingsFlow(): Flow<ReadingSettings> =
        settingsFlow().map { it.reading }

    suspend fun setReadingSettings(settings: ReadingSettings) {
        updateSettings { it.copy(reading = settings.normalized()) }
    }

    suspend fun updateReadingSettings(transform: (ReadingSettings) -> ReadingSettings) {
        updateSettings { settings ->
            settings.copy(reading = transform(settings.reading).normalized())
        }
    }

    private fun ensureInitialized() {
        check(::dataStore.isInitialized) {
            "SettingsDataStore.init(context) must be called in Application.onCreate()"
        }
    }

    private fun selectedModelByProviderKey(providerId: String): Preferences.Key<String> =
        stringPreferencesKey("$SELECTED_MODEL_BY_PROVIDER_PREFIX$providerId")

    private fun MutablePreferences.putOrRemove(key: Preferences.Key<String>, value: String?) {
        if (value.isNullOrBlank()) {
            remove(key)
        } else {
            this[key] = value
        }
    }

    private fun Preferences.toSettings(): Settings = Settings(
        selectedProviderId = this[SELECTED_PROVIDER_ID],
        selectedModelId = this[SELECTED_MODEL_ID],
        memoryEnabled = this[MEMORY_ENABLED] ?: true,
        appearance = AppearanceSettings(
            themeMode = AppearanceThemeMode.fromPersistedValue(this[APPEARANCE_THEME_MODE]),
            monetEnabled = this[APPEARANCE_MONET_ENABLED] ?: false,
            paletteStyle = AppearancePaletteStyle.fromPersistedValue(this[APPEARANCE_PALETTE_STYLE]),
            accentColor = AppearanceAccentColor.fromPersistedValue(this[APPEARANCE_ACCENT_COLOR]),
            pureBlackEnabled = this[APPEARANCE_PURE_BLACK_ENABLED] ?: false,
            blurEnabled = this[APPEARANCE_BLUR_ENABLED] ?: true,
            topBarBlurStyle = AppearanceTopBarBlurStyle.fromPersistedValue(
                this[APPEARANCE_TOP_BAR_BLUR_STYLE],
            ),
            swipeDismissEnabled = this[APPEARANCE_SWIPE_DISMISS_ENABLED] ?: true,
            predictiveBackEnabled = this[APPEARANCE_PREDICTIVE_BACK_ENABLED] ?: true,
            interfaceScale = this[APPEARANCE_INTERFACE_SCALE] ?: 1f,
            backgroundImage = BackgroundImageSettings(
                enabled = this[APPEARANCE_BG_ENABLED] ?: false,
                imagePath = this[APPEARANCE_BG_IMAGE_PATH],
                scrimOpacity = this[APPEARANCE_BG_SCRIM_OPACITY] ?: -1f,
            ),
        ).normalized(),
        reading = ReadingSettings(
            bodyFontSize = this[READING_BODY_FONT_SIZE] ?: DEFAULT_BODY_FONT_SIZE,
            bodyLineHeight = this[READING_BODY_LINE_HEIGHT] ?: DEFAULT_BODY_LINE_HEIGHT,
            bodyLetterSpacing = this[READING_BODY_LETTER_SPACING] ?: DEFAULT_BODY_LETTER_SPACING,
            paragraphSpacing = this[READING_PARAGRAPH_SPACING] ?: DEFAULT_PARAGRAPH_SPACING,
            messageMaxWidth = this[READING_MESSAGE_MAX_WIDTH] ?: DEFAULT_MESSAGE_MAX_WIDTH,
            codeMonospace = this[READING_CODE_MONOSPACE] ?: true,
            contrastBoost = this[READING_CONTRAST_BOOST] ?: false,
            preset = ReadingPreset.fromPersisted(this[READING_PRESET]),
        ).normalized(),
    )

    private fun MutablePreferences.putAppearance(settings: AppearanceSettings) {
        this[APPEARANCE_THEME_MODE] = settings.themeMode.persistedValue
        this[APPEARANCE_MONET_ENABLED] = settings.monetEnabled
        this[APPEARANCE_PALETTE_STYLE] = settings.paletteStyle.persistedValue
        this[APPEARANCE_ACCENT_COLOR] = settings.accentColor.persistedValue
        this[APPEARANCE_PURE_BLACK_ENABLED] = settings.pureBlackEnabled
        this[APPEARANCE_BLUR_ENABLED] = settings.blurEnabled
        this[APPEARANCE_TOP_BAR_BLUR_STYLE] = settings.topBarBlurStyle.persistedValue
        this[APPEARANCE_SWIPE_DISMISS_ENABLED] = settings.swipeDismissEnabled
        this[APPEARANCE_PREDICTIVE_BACK_ENABLED] = settings.predictiveBackEnabled
        this[APPEARANCE_INTERFACE_SCALE] = settings.interfaceScale
        // 背景图
        this[APPEARANCE_BG_ENABLED] = settings.backgroundImage.enabled
        putOrRemove(APPEARANCE_BG_IMAGE_PATH, settings.backgroundImage.imagePath)
        this[APPEARANCE_BG_SCRIM_OPACITY] = settings.backgroundImage.scrimOpacity
    }

    private fun MutablePreferences.putReading(settings: ReadingSettings) {
        val normalized = settings.normalized()
        this[READING_BODY_FONT_SIZE] = normalized.bodyFontSize
        this[READING_BODY_LINE_HEIGHT] = normalized.bodyLineHeight
        this[READING_BODY_LETTER_SPACING] = normalized.bodyLetterSpacing
        this[READING_PARAGRAPH_SPACING] = normalized.paragraphSpacing
        this[READING_MESSAGE_MAX_WIDTH] = normalized.messageMaxWidth
        this[READING_CODE_MONOSPACE] = normalized.codeMonospace
        this[READING_CONTRAST_BOOST] = normalized.contrastBoost
        this[READING_PRESET] = normalized.preset.persistedValue
    }
}
