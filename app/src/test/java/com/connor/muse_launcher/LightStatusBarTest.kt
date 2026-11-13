package com.connor.muse_launcher

import android.app.Activity
import android.content.pm.PackageManager
import android.util.TypedValue
import androidx.core.view.WindowCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Light status-bar icons, no BLE permissions, and an existing pairing file stays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LightStatusBarTest {
    @Test
    fun themeRequestsDarkStatusBarIcons() {
        val app = RuntimeEnvironment.getApplication()
        // The manifest points the application at this theme.
        val info = app.packageManager.getApplicationInfo(app.packageName, 0)
        assertEquals(R.style.Theme_MuseLauncher, info.theme)
        // The theme itself carries the light-status-bar (dark icons) flag.
        val theme = app.resources.newTheme()
        theme.applyStyle(R.style.Theme_MuseLauncher, true)
        val value = TypedValue()
        // Non-zero is boolean true in a TypedValue (aapt stores -1).
        assertTrue(theme.resolveAttribute(android.R.attr.windowLightStatusBar, value, true))
        assertTrue(value.data != 0)
    }

    @Test
    fun appearanceFlagIsLightStatusBar() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        SystemBars.useDarkIcons(activity.window)
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        assertTrue(controller.isAppearanceLightStatusBars)
    }

    @Test
    fun manifestDoesNotRequestBluetooth() {
        val app = RuntimeEnvironment.getApplication()
        val info = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val names = info.requestedPermissions?.toList().orEmpty()
        assertFalse(names.any { it.contains("BLUETOOTH") })
    }

    @Test
    fun existingPairingFileStaysPaired() {
        val app = RuntimeEnvironment.getApplication()
        val file = File(app.filesDir, "musegadget/pairing.json")
        file.parentFile!!.mkdirs()
        file.writeText("{\"token_type\":\"device\"}")
        assertTrue(PairController.isPaired(app))
        assertTrue(file.isFile)
    }
}
