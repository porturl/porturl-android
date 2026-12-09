package org.friesoft.porturl.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.friesoft.porturl.data.model.ColorSource
import org.friesoft.porturl.data.model.CustomColors
import org.friesoft.porturl.data.model.ThemeMode
import org.friesoft.porturl.data.model.UserPreferences
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Repository for managing user-configurable settings using Jetpack DataStore.
 */
private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

@Singleton
class SettingsRepository @Inject constructor(@param:ApplicationContext private val context: Context) {

    companion object {
        val BACKEND_URL_KEY = stringPreferencesKey("backend_url")
        val THEME_MODE_KEY = stringPreferencesKey("theme_mode")
        val COLOR_SOURCE_KEY = stringPreferencesKey("color_source")
        val PREDEFINED_COLOR_NAME_KEY = stringPreferencesKey("predefined_color_name")
        val CUSTOM_COLORS_KEY = stringPreferencesKey("custom_colors")
        val TRANSLUCENT_BACKGROUND_KEY = booleanPreferencesKey("translucent_background")
        val TELEMETRY_ENABLED_KEY = booleanPreferencesKey("telemetry_enabled")
        val LAYOUT_MODE_KEY = stringPreferencesKey("layout_mode")

        // Default URL for a local server. For the Android emulator, use 'adb reverse tcp:8080 tcp:8080'
        // to make this localhost URL work seamlessly.
        const val DEFAULT_BACKEND_URL = "http://localhost:8080" // Default if nothing is set
    }

    // Flow that emits the backend URL whenever it changes
    val backendUrl: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[BACKEND_URL_KEY] ?: DEFAULT_BACKEND_URL
    }

    private val themeMode: Flow<ThemeMode> = context.dataStore.data.map { preferences ->
        ThemeMode.valueOf(preferences[THEME_MODE_KEY] ?: ThemeMode.SYSTEM.name)
    }

    private val colorSource: Flow<ColorSource> = context.dataStore.data.map { preferences ->
        ColorSource.valueOf(preferences[COLOR_SOURCE_KEY] ?: ColorSource.SYSTEM.name)
    }

    private val predefinedColorName: Flow<String?> = context.dataStore.data.map { preferences ->
        preferences[PREDEFINED_COLOR_NAME_KEY]
    }

    private val customColors: Flow<CustomColors?> = context.dataStore.data.map { preferences ->
        preferences[CUSTOM_COLORS_KEY]?.let { Json.decodeFromString<CustomColors>(it) }
    }

    private val translucentBackground: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[TRANSLUCENT_BACKGROUND_KEY] ?: false
    }

    val telemetryEnabled: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[TELEMETRY_ENABLED_KEY] ?: true // Enabled by default
    }

    private val layoutMode: Flow<org.friesoft.porturl.data.model.LayoutMode> = context.dataStore.data.map { preferences ->
        org.friesoft.porturl.data.model.LayoutMode.valueOf(preferences[LAYOUT_MODE_KEY] ?: org.friesoft.porturl.data.model.LayoutMode.GRID.name)
    }

    private val hasCustomColorPreference: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences.contains(COLOR_SOURCE_KEY) ||
            preferences.contains(PREDEFINED_COLOR_NAME_KEY) ||
            preferences.contains(CUSTOM_COLORS_KEY)
    }

    val userPreferences: Flow<UserPreferences> = combine(
        themeMode,
        colorSource,
        predefinedColorName,
        customColors,
        translucentBackground,
        telemetryEnabled,
        layoutMode,
        hasCustomColorPreference
    ) { args: Array<Any?> ->
        UserPreferences(
            themeMode = args[0] as ThemeMode,
            colorSource = args[1] as ColorSource,
            predefinedColorName = args[2] as String?,
            customColors = args[3] as CustomColors?,
            translucentBackground = args[4] as Boolean,
            telemetryEnabled = args[5] as Boolean,
            layoutMode = args[6] as org.friesoft.porturl.data.model.LayoutMode,
            hasCustomColorPreference = args[7] as Boolean
        )
    }

    private val cachedBackendUrl = java.util.concurrent.atomic.AtomicReference<String?>(null)

    /**
     * Saves the provided backend URL to the DataStore.
     *
     * @param backendUrl The new backend URL to save.
     */
    suspend fun saveBackendUrl(backendUrl: String) {
        val normalized = backendUrl.trim()
        cachedBackendUrl.set(normalized)
        context.dataStore.edit { settings ->
            settings[BACKEND_URL_KEY] = normalized
        }
    }

    suspend fun saveThemeMode(themeMode: ThemeMode) {
        context.dataStore.edit { settings ->
            settings[THEME_MODE_KEY] = themeMode.name
        }
    }

    suspend fun saveColorSource(colorSource: ColorSource) {
        context.dataStore.edit { settings ->
            settings[COLOR_SOURCE_KEY] = colorSource.name
        }
    }

    suspend fun savePredefinedColorName(colorName: String) {
        context.dataStore.edit { settings ->
            settings[COLOR_SOURCE_KEY] = ColorSource.PREDEFINED.name
            settings[PREDEFINED_COLOR_NAME_KEY] = colorName
        }
    }

    suspend fun saveCustomColors(customColors: CustomColors) {
        context.dataStore.edit { settings ->
            settings[COLOR_SOURCE_KEY] = ColorSource.CUSTOM.name
            settings[CUSTOM_COLORS_KEY] = Json.encodeToString(customColors)
        }
    }

    suspend fun clearColorPreference() {
        context.dataStore.edit { settings ->
            settings.remove(COLOR_SOURCE_KEY)
            settings.remove(PREDEFINED_COLOR_NAME_KEY)
            settings.remove(CUSTOM_COLORS_KEY)
        }
    }

    suspend fun saveTranslucentBackground(translucent: Boolean) {
        context.dataStore.edit { settings ->
            settings[TRANSLUCENT_BACKGROUND_KEY] = translucent
        }
    }

    suspend fun saveTelemetryEnabled(enabled: Boolean) {
        context.dataStore.edit { settings ->
            settings[TELEMETRY_ENABLED_KEY] = enabled
        }
    }

    suspend fun saveLayoutMode(layoutMode: org.friesoft.porturl.data.model.LayoutMode) {
        context.dataStore.edit { settings ->
            settings[LAYOUT_MODE_KEY] = layoutMode.name
        }
    }

    /**
     * A synchronous helper function to get the current backend URL.
     * Uses an in-memory cache kept in sync with [saveBackendUrl] to avoid blocking on every request.
     *
     * @return The current backend URL as a String.
     */
    fun getBackendUrlBlocking(): String {
        cachedBackendUrl.get()?.let { return it }
        return runBlocking {
            backendUrl.first().also { cachedBackendUrl.set(it) }
        }
    }

    fun isTelemetryEnabledBlocking(): Boolean = runBlocking {
        telemetryEnabled.first()
    }

}
