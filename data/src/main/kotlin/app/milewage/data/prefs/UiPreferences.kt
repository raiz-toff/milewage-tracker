package app.milewage.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.uiFile: DataStore<Preferences> by preferencesDataStore(name = "ui")

enum class AppTheme(val stored: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
    ;

    companion object {
        fun of(stored: String?): AppTheme = entries.firstOrNull { it.stored == stored } ?: SYSTEM
    }
}

enum class Accent(val stored: String) {
    LANE("lane"),
    BLUE("blue"),
    TEAL("teal"),
    VIOLET("violet"),
    ;

    companion object {
        fun of(stored: String?): Accent = entries.firstOrNull { it.stored == stored } ?: LANE
    }
}

class UiPreferences(context: Context) {
    private val file = context.applicationContext.uiFile

    val useWallpaperColours: Flow<Boolean> = file.data.map { it[WALLPAPER_COLOURS] ?: false }
    val theme: Flow<AppTheme> = file.data.map { AppTheme.of(it[THEME]) }
    val accent: Flow<Accent> = file.data.map { Accent.of(it[ACCENT]) }

    suspend fun setUseWallpaperColours(on: Boolean) {
        file.edit { it[WALLPAPER_COLOURS] = on }
    }

    suspend fun setTheme(theme: AppTheme) {
        file.edit { it[THEME] = theme.stored }
    }

    suspend fun setAccent(accent: Accent) {
        file.edit { it[ACCENT] = accent.stored }
    }

    private companion object {
        val WALLPAPER_COLOURS = booleanPreferencesKey("use_wallpaper_colours")
        val THEME = stringPreferencesKey("theme")
        val ACCENT = stringPreferencesKey("accent")
    }
}
