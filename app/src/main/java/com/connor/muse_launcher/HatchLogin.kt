package com.connor.muse_launcher

import android.content.Context
import android.util.Log
import com.chaquo.python.Python
import org.json.JSONObject

/**
 * In-app sign-in. The Python side is muselaunch.hatch_login, adapted
 * from jmccardle/hatch-login (Apache-2.0). Email, phone, and one-time
 * codes are arguments to that call and are never logged here. A failure
 * returns the exception message unchanged so the raw API text stays visible.
 */
object HatchLogin {
    private const val TAG = "HatchLogin"

    /** On success, [onDone] gets the in-memory session's waterfall id. */
    fun sendCode(context: Context, contact: String, onDone: (sessionKey: String?, error: String?) -> Unit) {
        val app = context.applicationContext
        val files = app.filesDir.absolutePath
        Thread({
            try {
                Startup.ensurePython(app)
                val module = Python.getInstance().getModule("muselaunch.hatch_login")
                module.callAttr("begin_sign_in", files, contact)
                val key = JSONObject(module.callAttr("pending").toString()).optString("waterfall_id")
                if (key.isBlank()) onDone(null, "sign-in returned no session")
                else onDone(key, null)
            } catch (e: Exception) {
                Log.w(TAG, "sign-in step failed: ${e.javaClass.simpleName}")
                onDone(null, e.message ?: e.javaClass.simpleName)
            }
        }, "hatch-login").start()
    }

    /** Null error and step "paired", or step "two_factor" with method labels. */
    fun submitCode(
        context: Context,
        code: String,
        onDone: (step: String, methods: List<String>, error: String?) -> Unit,
    ) {
        callJson(context, onDone) { module, files ->
            module.callAttr("submit_code", files, code).toString()
        }
    }

    fun sendTwoFactor(context: Context, index: Int, onDone: (String?) -> Unit) {
        call(context, onDone) { module, _ ->
            module.callAttr("send_two_factor", index)
            null
        }
    }

    /** Waterfall id of the in-memory OTP session, or null when there is none. */
    fun pendingKey(context: Context): String? {
        val app = context.applicationContext
        Startup.ensurePython(app)
        val raw = Python.getInstance().getModule("muselaunch.hatch_login")
            .callAttr("pending").toString()
        val json = JSONObject(raw)
        if (!json.optBoolean("active")) return null
        val key = json.optString("waterfall_id")
        return key.ifBlank { null }
    }

    /** In-memory code-step session for the resize test. No network call. */
    fun plantPending(context: Context): String {
        val app = context.applicationContext
        Startup.ensurePython(app)
        return Python.getInstance().getModule("muselaunch.hatch_login")
            .callAttr("plant_pending_session", app.filesDir.absolutePath)
            .toString()
    }

    fun finishTwoFactor(
        context: Context,
        code: String,
        onDone: (step: String, methods: List<String>, error: String?) -> Unit,
    ) {
        callJson(context, onDone) { module, files ->
            module.callAttr("finish_two_factor", files, code).toString()
        }
    }

    private fun call(
        context: Context,
        onDone: (String?) -> Unit,
        block: (com.chaquo.python.PyObject, String) -> Unit,
    ) {
        val app = context.applicationContext
        val files = app.filesDir.absolutePath
        Thread({
            try {
                Startup.ensurePython(app)
                block(Python.getInstance().getModule("muselaunch.hatch_login"), files)
                onDone(null)
            } catch (e: Exception) {
                Log.w(TAG, "sign-in step failed: ${e.javaClass.simpleName}")
                onDone(e.message ?: e.javaClass.simpleName)
            }
        }, "hatch-login").start()
    }

    private fun callJson(
        context: Context,
        onDone: (String, List<String>, String?) -> Unit,
        block: (com.chaquo.python.PyObject, String) -> String,
    ) {
        val app = context.applicationContext
        val files = app.filesDir.absolutePath
        Thread({
            try {
                Startup.ensurePython(app)
                val raw = block(Python.getInstance().getModule("muselaunch.hatch_login"), files)
                val json = JSONObject(raw)
                val step = json.optString("step")
                val methods = buildList {
                    val array = json.optJSONArray("methods")
                    if (array != null) {
                        for (i in 0 until array.length()) add(array.optString(i))
                    }
                }
                onDone(step, methods, null)
            } catch (e: Exception) {
                Log.w(TAG, "sign-in step failed: ${e.javaClass.simpleName}")
                onDone("", emptyList(), e.message ?: e.javaClass.simpleName)
            }
        }, "hatch-login").start()
    }
}
