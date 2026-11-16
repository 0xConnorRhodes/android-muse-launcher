package com.connor.muse_launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Debug-build probe for the broadcast routing test: the release build has
 *  no manifest entry for this and no class. */
class TestProbeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        last = intent
    }

    companion object {
        @Volatile
        var last: Intent? = null

        fun reset() {
            last = null
        }
    }
}
