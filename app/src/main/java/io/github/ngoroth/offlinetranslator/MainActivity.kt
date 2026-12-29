package io.github.ngoroth.offlinetranslator

import android.content.res.Configuration
import android.os.Bundle
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.core.view.WindowCompat
import io.github.ngoroth.offlinetranslator.ui.AppTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.ngoroth.offlinetranslator.core.LanguageCatalog
import io.github.ngoroth.offlinetranslator.ui.InterfaceLanguage
import io.github.ngoroth.offlinetranslator.ui.ScreenAwake

class MainActivity : ComponentActivity() {
    private var initialLocaleReady by mutableStateOf(false)
    private var localeConfigurationReady = false
    private val localeDrawGate = ViewTreeObserver.OnPreDrawListener { localeConfigurationReady }
    val screenAwake = ScreenAwake { keep ->
        if (keep) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        InterfaceLanguage.ensureDefault(this)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        updateLocaleReadiness()
        window.decorView.viewTreeObserver.addOnPreDrawListener(localeDrawGate)
        setContent {
            var theme by remember { mutableStateOf(AppTheme.current(this)) }
            val dark = when (theme) {
                AppTheme.SYSTEM -> isSystemInDarkTheme()
                AppTheme.DARK -> true
                AppTheme.LIGHT -> false
            }
            val colors = remember(dark) { if (dark) darkColorScheme() else lightColorScheme() }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            MaterialTheme(colorScheme = colors) {
                if (initialLocaleReady) {
                    // This branch latches once: subsequent locale changes never unmount route state.
                    TranslatorHome(screenAwake = screenAwake, appTheme = theme, onAppThemeSelected = {
                        it.save(this)
                        theme = it
                    })
                } else {
                    Box(Modifier.fillMaxSize())
                }
            }
        }
    }

    override fun onStart() {
        InterfaceLanguage.ensureDefault(this)
        updateLocaleReadiness()
        super.onStart()
        screenAwake.setStarted(true)
        io.github.ngoroth.offlinetranslator.runtime.AppRuntime.get(this).activityStarted()
    }

    override fun onStop() {
        screenAwake.setStarted(false)
        io.github.ngoroth.offlinetranslator.runtime.AppRuntime.get(this).activityStopped()
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        io.github.ngoroth.offlinetranslator.runtime.AppRuntime.get(this).trimMemory()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        io.github.ngoroth.offlinetranslator.runtime.AppRuntime.get(this).trimMemory()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        InterfaceLanguage.ensureDefault(this)
        updateLocaleReadiness()
        window.decorView.invalidate()
    }

    override fun onDestroy() {
        screenAwake.close()
        window.decorView.viewTreeObserver.removeOnPreDrawListener(localeDrawGate)
        super.onDestroy()
    }

    private fun updateLocaleReadiness() {
        val selected = InterfaceLanguage.current(this)
        val effective = resources.configuration.locales[0]
        val effectiveLanguage = if (effective.language == "in") "id" else effective.language
        localeConfigurationReady = effectiveLanguage == selected.value &&
            (selected != LanguageCatalog.CHINESE ||
                (effective.script != "Hant" && effective.country != "TW" &&
                    effective.country != "HK" && effective.country != "MO"))
        if (localeConfigurationReady) initialLocaleReady = true
        // Await configuration delivery without blocking/polling or drawing a stale localized surface.
        // The draw gate also covers foreground re-entry, preserving the mounted composition.
    }
}
