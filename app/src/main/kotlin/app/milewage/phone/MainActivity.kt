package app.milewage.phone

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.milewage.core.shift.UserProfile
import app.milewage.data.prefs.Accent
import app.milewage.data.prefs.AppTheme
import app.milewage.phone.ui.nav.AppShell
import app.milewage.phone.ui.theme.MileWageTheme
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {
    private val app: MileWageApp get() = application as MileWageApp

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val prefs = app.uiPreferences
        var ready = false
        splash.setKeepOnScreenCondition { !ready }

        setContent {
            val wallpaper by remember { prefs.useWallpaperColours.map<Boolean, Boolean?> { it } }
                .collectAsStateWithLifecycle(initialValue = null)
            val theme by remember { prefs.theme.map<AppTheme, AppTheme?> { it } }
                .collectAsStateWithLifecycle(initialValue = null)
            val accentChoice by remember { prefs.accent.map<Accent, Accent?> { it } }
                .collectAsStateWithLifecycle(initialValue = null)
            val profile by remember { app.graph.data.profileFlow().map<UserProfile, UserProfile?> { it } }
                .collectAsStateWithLifecycle(initialValue = null)

            val choice = wallpaper
            val look = theme
            val accent = accentChoice
            val prof = profile
            if (choice != null && look != null && accent != null && prof != null) {
                SideEffect { ready = true }
                val dark = when (look) {
                    AppTheme.SYSTEM -> isSystemInDarkTheme()
                    AppTheme.LIGHT -> false
                    AppTheme.DARK -> true
                }
                MileWageTheme(darkTheme = dark, wallpaperColours = choice, accent = accent) {
                    SystemBars(dark)
                    AppShell(graph = app.graph, onboardingDone = prof.onboardingDone, darkTheme = dark)
                }
            }
        }
    }

    @Composable
    private fun SystemBars(dark: Boolean) {
        val page = MaterialTheme.colorScheme.background.copy(alpha = 0.9f).toArgb()
        DisposableEffect(dark, page) {
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
                navigationBarStyle = SystemBarStyle.auto(page, page) { dark },
            )
            onDispose {}
        }
    }
}
