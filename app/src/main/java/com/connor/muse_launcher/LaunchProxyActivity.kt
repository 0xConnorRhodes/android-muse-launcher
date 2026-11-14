package com.connor.muse_launcher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast

/**
 * Trampoline for the fallback notification of every launch command
 * (navigate, open, intent). The tap (or full-screen presentation) is a
 * user-visible foreground event, so starting the rebuilt intent from here
 * is allowed even when the direct background start was blocked. The
 * notification carries the full intent spec; this activity rebuilds the
 * exact same intent the direct path tried.
 */
class LaunchProxyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val specJson = intent.getStringExtra(Notifier.EXTRA_LAUNCH_SPEC)
        val label = intent.getStringExtra(Notifier.EXTRA_LAUNCH_SUMMARY) ?: "launch"
        try {
            val specJson2 = requireNotNull(specJson) { "no launch spec attached" }
            val target = IntentSpec.parse(org.json.JSONObject(specJson2)).buildIntent().apply {
                // The proxy is its own fresh task edge: keep the same
                // background-launch hardening the direct path uses.
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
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
