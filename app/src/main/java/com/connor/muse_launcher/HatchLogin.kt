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

    fun sendCode(context: Context, contact: String, onDone: (String?) -> Unit) {
        call(context, onDone) { module, files ->
            module.callAttr("begin_sign_in", files, contact)
            null
        }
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
