package com.connor.muse_launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

object Notifier {
    const val CHANNEL_SESSION = "session"
    const val CHANNEL_NAV = "navigation"
    const val SESSION_NOTIFICATION_ID = 1
    const val EXTRA_LAUNCH_SPEC = "launch_spec"
    const val EXTRA_LAUNCH_SUMMARY = "launch_summary"

    fun ensureChannels(ctx: Context) {
        val manager = ctx.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_SESSION) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_SESSION, "Gadget session", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Persistent status of the Muse Gadget session"
                }
            )
        }
        if (manager.getNotificationChannel(CHANNEL_NAV) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_NAV, "Navigation", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "One tap fallback when Maps cannot be opened directly"
                }
            )
        }
    }

    /**
     * The persistent session notification (low importance). [state] is the
     * Python session state when known, else the Kotlin service lifecycle.
     */
    fun sessionNotification(ctx: Context, state: String): Notification {
        ensureChannels(ctx)
        val label = when (state) {
            "connected" -> "Connected to Muse"
            "unpaired" -> "Not paired yet"
            "reconnecting" -> "Reconnecting…"
            "connecting" -> "Connecting…"
            "error" -> "Session error"
            "running", "starting" -> "Starting…"
            else -> "Stopped"
        }
        val pending = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(ctx, CHANNEL_SESSION)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Muse Gadget")
            .setContentText(label)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setContentIntent(pending)
            .build()
    }

    /**
     * The one tap fallback for every launch command (navigate, open,
     * intent): a high-importance notification with a full-screen intent,
     * both pointing at LaunchProxyActivity, which rebuilds the intent from
     * [specJson] and starts it from a foreground context. The tap is a
     * user gesture, so the background-launch restriction does not apply.
     * This is the shade-proven variant from the v6 e2e runs: the heads-up
     * presentation is transient and invisible to automation, but the
     * notification persists in the shade, so the tap path is reliable.
     * Returns false when notifications cannot be posted at all.
     */
    fun postLaunchFallback(ctx: Context, summary: String, specJson: String, tapLabel: String): Boolean {
        ensureChannels(ctx)
        val proxy = Intent(ctx, LaunchProxyActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_LAUNCH_SPEC, specJson)
            putExtra(EXTRA_LAUNCH_SUMMARY, summary)
        }
        val pending = PendingIntent.getActivity(
            ctx, summary.hashCode(), proxy,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(ctx, CHANNEL_NAV)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle(tapLabel)
            .setContentText(summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setFullScreenIntent(pending, true)
            .build()
        return try {
            NotificationManagerCompat.from(ctx).notify(summary.hashCode(), notification)
            true
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS not granted; the failure shows in the result.
            false
        }
    }

    fun postError(ctx: Context, text: String) {
        ensureChannels(ctx)
        val notification = NotificationCompat.Builder(ctx, CHANNEL_SESSION)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Muse Gadget error")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    ctx, 1, Intent(ctx, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            )
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(2, notification)
        } catch (e: SecurityException) {
            // Status screen still shows the error state.
        }
    }

    // -- Settings deep links for the grants checklist -------------------------

    fun openOverlaySettings(ctx: Context) {
        ctx.startActivity(
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${ctx.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    fun openFullScreenSettings(ctx: Context) {
        // Android 14+ gates full-screen intents behind a channel settings
        // screen; older versions grant them silently with the notification
        // permission.
        val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL_NAV)
        }
        ctx.startActivity(channelIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun openBatterySettings(ctx: Context) {
        // The list screen where this app can be set to Unrestricted. A
        // prompt, not a force: the choice stays with the user.
        ctx.startActivity(
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    fun openAppNotificationSettings(ctx: Context) {
        ctx.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
