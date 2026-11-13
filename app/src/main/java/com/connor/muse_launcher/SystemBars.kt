package com.connor.muse_launcher

import android.view.Window
import androidx.core.view.WindowCompat

/**
 * The status screen is a light surface. Target SDK 35 draws that surface
 * under a transparent status bar, and the framework theme does not mark
 * the bar as light, so the clock and icons stay white and disappear.
 * Dark icons are the light-status-bar appearance flag.
 */
object SystemBars {
    fun useDarkIcons(window: Window) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = true
        controller.isAppearanceLightNavigationBars = true
    }
}
