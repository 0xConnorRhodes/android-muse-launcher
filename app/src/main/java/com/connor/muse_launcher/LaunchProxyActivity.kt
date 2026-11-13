package com.connor.muse_launcher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast

/**
 * Trampoline for the fallback navigation notification. The tap (or
 * full-screen presentation) is a user-visible foreground event, so starting
 * the Maps intent from here is allowed even when the direct background
 * start was blocked.
 */
class LaunchProxyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.getStringExtra(Notifier.EXTRA_NAV_URI)
        val label = intent.getStringExtra(Notifier.EXTRA_NAV_SUMMARY) ?: "navigation"
        try {
            val target = Intent(Intent.ACTION_VIEW).apply {
                data = android.net.Uri.parse(uri)
                `package` = NavCommand.MAPS_PACKAGE
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            startActivity(target)
        } catch (e: Exception) {
            Log.w(TAG, "fallback launch failed: ${e.message}")
            Toast.makeText(this, "Could not open: $label", Toast.LENGTH_LONG).show()
        }
        finish()
    }

    companion object {
        private const val TAG = "LaunchProxy"
    }
}
