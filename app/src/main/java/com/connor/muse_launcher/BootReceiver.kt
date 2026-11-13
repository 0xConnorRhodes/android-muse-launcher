package com.connor.muse_launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File

/**
 * Restart the gadget session at boot, but only once the device has paired
 * (pairing.json in app-private storage). An unpaired gadget has nothing to
 * hold a session for and must not burn battery advertising nothing.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val paired = File(context.filesDir, "musegadget/pairing.json").exists()
        if (paired) GadgetService.start(context)
    }
}
