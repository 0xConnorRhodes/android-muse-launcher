package com.connor.muse_launcher

import android.content.res.Configuration
import android.view.Window
import androidx.core.view.WindowCompat

/**
 * System-bar icon appearance follows the app theme, which follows the
 * system dark/light mode. Target SDK 35 draws the surface under a
 * transparent status bar, and the framework theme does not track the
 * app's mode by itself, so the appearance flags are set explicitly: dark
 * icons on the light theme's bars, light icons on the dark theme's. The
 * values and values-night themes carry the matching windowLightStatusBar
 * flags for the frames before this runs.
 */
object SystemBars {
    fun isDarkTheme(configuration: Configuration): Boolean =
        configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES

    fun applyTheme(window: Window, darkTheme: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !darkTheme
        controller.isAppearanceLightNavigationBars = !darkTheme
    }
}
