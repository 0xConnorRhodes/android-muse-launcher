package com.connor.muse_launcher

import android.content.Context

/** The estate ConnectionTest pattern for this app's one connection
 *  section: a harmless authenticated read through the gadget SDK —
 *  resolve the BLE identity the saved token provisions — with the
 *  raw verdict shown as-is. Never logs the token. */
object ConnectionTest {
    fun gadget(context: Context): String = try {
        val name = PairController.bleName(context)
        if (name != null) {
            "OK (provisions $name)"
        } else {
            "Failed: the saved token did not resolve a device"
        }
    } catch (e: Exception) {
        "Failed: ${e.message ?: e.javaClass.simpleName}"
    }
}
