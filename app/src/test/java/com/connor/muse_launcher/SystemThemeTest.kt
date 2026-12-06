package com.connor.muse_launcher

import android.app.Activity
import android.content.pm.PackageManager
import android.content.res.Configuration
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

/** The app follows the system dark/light mode: each theme variant carries
 * the matching status-bar flag, SystemBars applies the matching bar
 * appearance, and night detection reads the uiMode. No BLE permissions,
 * and an existing pairing file stays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemThemeTest {
    @Test
    fun lightThemeRequestsDarkStatusBarIcons() {
        val app = RuntimeEnvironment.getApplication()
        // The manifest points the application at this theme.
        val info = app.packageManager.getApplicationInfo(app.packageName, 0)
        assertEquals(R.style.Theme_MuseLauncher, info.theme)
        // The light theme itself carries the light-status-bar (dark icons) flag.
        val theme = app.resources.newTheme()
        theme.applyStyle(R.style.Theme_MuseLauncher, true)
        val value = TypedValue()
        // Non-zero is boolean true in a TypedValue (aapt stores -1).
        assertTrue(theme.resolveAttribute(android.R.attr.windowLightStatusBar, value, true))
        assertTrue(value.data != 0)
    }

    @Test
    @Config(sdk = [35], qualifiers = "night")
    fun nightThemeRequestsLightStatusBarIcons() {
        val app = RuntimeEnvironment.getApplication()
        // Same style, resolved under the night qualifier: the values-night
        // variant clears the flag, so the icons stay light on the dark bar.
        val info = app.packageManager.getApplicationInfo(app.packageName, 0)
        assertEquals(R.style.Theme_MuseLauncher, info.theme)
        val theme = app.resources.newTheme()
        theme.applyStyle(R.style.Theme_MuseLauncher, true)
        val value = TypedValue()
        val resolved = theme.resolveAttribute(android.R.attr.windowLightStatusBar, value, true)
        assertTrue(!resolved || value.data == 0)
    }

    @Test
    fun barAppearanceFollowsTheTheme() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        SystemBars.applyTheme(activity.window, darkTheme = false)
        assertTrue(controller.isAppearanceLightStatusBars)
        assertTrue(controller.isAppearanceLightNavigationBars)
        SystemBars.applyTheme(activity.window, darkTheme = true)
        assertFalse(controller.isAppearanceLightStatusBars)
        assertFalse(controller.isAppearanceLightNavigationBars)
    }

    @Test
    fun darkThemeDetectionReadsUiMode() {
        val night = Configuration().apply {
            uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL
        }
        val day = Configuration().apply {
            uiMode = Configuration.UI_MODE_NIGHT_NO or Configuration.UI_MODE_TYPE_NORMAL
        }
        assertTrue(SystemBars.isDarkTheme(night))
        assertFalse(SystemBars.isDarkTheme(day))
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
