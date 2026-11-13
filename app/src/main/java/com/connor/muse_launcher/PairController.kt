package com.connor.muse_launcher

import android.content.Context
import android.util.Log
import com.chaquo.python.Python
import java.io.File

/**
 * SDK token and pairing-file control for the sign-in flow.
 *
 * A fresh install with no saved token adopts BuildConfig.BAKED_TOKEN through
 * the same save path as a manual write. A token already in app-private
 * storage wins. The value is validated against the upstream SDK's own
 * shape by muselaunch.pairing.save_sdk_token. It is never logged.
 * Pairing itself is muselaunch.hatch_login. This object does not open a
 * GATT server or an advertiser. [isPaired] is the presence of
 * pairing.json; nothing here deletes that file except [unpair].
 */
object PairController {
    private const val TAG = "PairController"
    /** Placeholder the old secrets loader uses when no age key is present. */
    internal const val FAKE_SECRET = "test-secret-unavailable"

    /**
     * True only when nothing is saved yet and the build supplied a real
     * token. A saved token, a blank field, and the unit-test fake all skip
     * the write so a manual override is never replaced.
     */
    internal fun shouldAdoptBakedToken(alreadySaved: Boolean, baked: String): Boolean =
        !alreadySaved && baked.isNotBlank() && baked != FAKE_SECRET

    fun pairingFile(context: Context): File = File(context.filesDir, "musegadget/pairing.json")
    fun isPaired(context: Context): Boolean = pairingFile(context).isFile

    /** Save the token via the overlay (validates the upstream shape).
     *  Runs on a worker thread; [onDone] gets null on success, else the
     *  error message. The token value itself is never included in any
     *  callback or log line. */
    fun saveToken(context: Context, token: String, onDone: (String?) -> Unit) {
        Thread({
            try {
                writeToken(context, token)
                onDone(null)
            } catch (e: Exception) {
                onDone(e.message ?: e.javaClass.simpleName)
            }
        }, "save-token").start()
    }

    /**
     * On a fresh install, persist the baked token via [saveToken]'s writer.
     * Does nothing when a token is already saved. [onDone] runs either way
     * and never receives the token.
     */
    fun adoptBakedTokenIfUnset(context: Context, onDone: () -> Unit) {
        val baked = BuildConfig.BAKED_TOKEN
        if (!shouldAdoptBakedToken(alreadySaved = false, baked)) {
            onDone()
            return
        }
        Thread({
            try {
                if (!hasToken(context)) writeToken(context, baked)
            } catch (e: Exception) {
                Log.w(TAG, "baked token was not saved: ${e.javaClass.simpleName}")
            }
            onDone()
        }, "baked-token").start()
    }

    private fun writeToken(context: Context, token: String) {
        val app = context.applicationContext
        Startup.ensurePython(app)
        Python.getInstance().getModule("muselaunch.pairing")
            .callAttr("save_sdk_token", app.filesDir.absolutePath, token)
    }

    fun hasToken(context: Context): Boolean {
        return try {
            Startup.ensurePython(context.applicationContext)
            Python.getInstance().getModule("muselaunch.pairing")
                .callAttr("get_sdk_token", context.filesDir.absolutePath) != null
        } catch (e: Exception) {
            false
        }
    }

    /** Gadget identity name (MuseGadgetXXXXXX); needs the Python runtime. */
    fun bleName(context: Context): String? {
        return try {
            Startup.ensurePython(context.applicationContext)
            Python.getInstance().getModule("muselaunch.pairing")
                .callAttr("get_ble_name", context.filesDir.absolutePath).toString()
        } catch (e: Exception) {
            null
        }
    }

    /** fleett the Muse account binding (identity and token survive). */
    fun unpair(context: Context, onDone: () -> Unit) {
        val app = context.applicationContext
        Thread({
            try {
                Startup.ensurePython(app)
                Python.getInstance().getModule("muselaunch.pairing")
                    .callAttr("reset_pairing", app.filesDir.absolutePath)
            } catch (e: Exception) {
                Log.w(TAG, "unpair failed: ${e.javaClass.simpleName}")
            }
            onDone()
        }, "unpair").start()
    }
}
