package com.connor.muse_launcher

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform

/** App-startup prerequisites shared by every entry point. */
object Startup {
    /** Boot the Chaquopy runtime once; safe to call from any thread. */
    @Synchronized
    fun ensurePython(context: Context) {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context))
    }

    /**
     * Runtime Nearby-devices grants the GATT server and the advertiser
     * need. On Android 12+ each is its own checkSelfPermission result;
     * before that, install-time BLUETOOTH covers both.
     */
    data class BleGrants(val connect: Boolean, val advertise: Boolean) {
        val allGranted: Boolean get() = connect && advertise
    }

    fun bleGrants(context: Context): BleGrants {
        if (Build.VERSION.SDK_INT < 31) return BleGrants(connect = true, advertise = true)
        return BleGrants(
            connect = context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED,
            advertise = context.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }

    /** BLE permissions the pairing window needs (Android 12+ runtime model). */
    fun missingBlePermissions(context: Context): List<String> {
        if (Build.VERSION.SDK_INT < 31) return emptyList()
        val grants = bleGrants(context)
        return buildList {
            if (!grants.advertise) add(Manifest.permission.BLUETOOTH_ADVERTISE)
            if (!grants.connect) add(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }

    /** Notification runtime permission (Android 13+). The foreground
     *  service's own notification is exempt, but the fallback navigation
     *  notification and error alerts need this grant to be seen. */
    val NOTIFICATION_PERMISSIONS: Array<String> =
        if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            emptyArray()
        }

    fun missingNotificationPermissions(activity: Context): List<String> =
        missingPermissions(activity, NOTIFICATION_PERMISSIONS)

    /** Subset of [perms] the user hasn't granted yet (23+ API). */
    fun missingPermissions(activity: Context, perms: Array<String>): List<String> =
        perms.filter {
            ActivityCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED
        }
}
