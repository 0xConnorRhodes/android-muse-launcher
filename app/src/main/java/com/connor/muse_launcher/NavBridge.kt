package com.connor.muse_launcher

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import org.json.JSONObject

/**
 * The Android-side navigate launch path, shared by the Python command
 * bridge ([NavBridge]) and the debug intent. Carries out exactly one
 * command: resolve, launch, report.
 */
object NavLauncher {
    private const val TAG = "NavLauncher"

    /**
     * The proven launch sequence from the retired in-fleet launcher app: direct
     * startActivity under the SYSTEM_ALERT_WINDOW exemption first; on any
     * failure or without the grant, the high-importance full-screen-intent
     * notification whose tap (or auto-launch) opens the same intent through
     * LaunchProxyActivity. A gadget foreground service alone is NOT a
     * background-activity-launch exemption on Android 10+, which is why the
     * overlay grant and the fallback are design requirements, not options.
     * A locked phone is not a blocker: launch anyway, report locked=true.
     */
    fun navigate(context: Context, destination: String): NavResult {
        val invalid = NavPlanner.validate(destination)
        if (invalid != null) return record(context, destination, NavPlanner.result(destination, NavPlanner.Step.FALLBACK, locked(context), invalid))

        val result = launch(context, destination)
        return record(context, destination, result)
    }

    private fun launch(context: Context, destination: String): NavResult {
        val query = NavCommand.resolveQuery(destination)
        val summary = NavCommand.summary(destination)
        val isLocked = locked(context)
        val intent = try {
            Intent(Intent.ACTION_VIEW).apply {
                data = Uri.parse(NavCommand.navUri(query))
                `package` = NavCommand.MAPS_PACKAGE
                // NEW_TASK: the command reaches us in the background; an
                // activity start without a task flag would throw.
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        } catch (e: Exception) {
            return NavPlanner.result(destination, NavPlanner.Step.FALLBACK, isLocked, "cannot build intent: ${e.message}")
        }

        var directOk = false
        var step = NavPlanner.firstStep(Settings.canDrawOverlays(context))
        if (step == NavPlanner.Step.DIRECT) {
            directOk = try {
                context.startActivity(intent)
                true
            } catch (e: Exception) {
                Log.w(TAG, "direct launch failed, falling back: ${e.message}")
                false
            }
            step = NavPlanner.afterDirect(directOk)
        }
        if (directOk) return NavPlanner.result(destination, step, isLocked, null)

        // Fallback: the notification is the launch path. Post it even when
        // the phone is locked (the full-screen intent wakes the screen), 
        // locked is reported, not enforced.
        val posted = Notifier.postNavFallback(context, summary, NavCommand.navUri(query))
        return if (posted) {
            NavPlanner.result(destination, NavPlanner.Step.FALLBACK, isLocked, null)
        } else {
            NavPlanner.result(destination, NavPlanner.Step.FALLBACK, isLocked, "could not post the fallback notification")
        }
    }

    private fun locked(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun record(context: Context, destination: String, result: NavResult): NavResult {
        GadgetState.lastCommand.value = GadgetState.LastCommand(
            destination = destination,
            query = result.query,
            status = result.status,
            locked = result.locked,
            reason = result.reason,
            atMs = System.currentTimeMillis(),
        )
        Log.i(TAG, "navigate -> ${result.status} locked=${result.locked}")
        return result
    }
}

/**
 * The Kotlin half of the Python command bridge: this object is passed into
 * Python (JSON string in/out, like muse-gadget-everywhere's DeviceBridge)
 * and is the ONLY path from the gadget session to the phone's UI.
 *
 * navigate() carries out the one command the executor exposes. Python
 * resolves nothing: destination resolution and the launch decision live in
 * Kotlin ([NavLauncher], [NavPlanner]) so they are unit-testable and so no
 * other capability can leak through the bridge. updateState() is the Python
 * observer's session-state feed for the notification and the status screen.
 */
class NavBridge(context: Context) {
    private val app = context.applicationContext
    @Volatile private var closed = false

    init {
        current = this
    }

    companion object {
        private const val TAG = "NavBridge"

        // The service compares this against its own bridge to detect a
        // restart racing a live Python runtime from the previous instance.
        @android.annotation.SuppressLint("StaticFieldLeak") // application context only
        @Volatile var current: NavBridge? = null
            private set
    }

    /** Called from Python with {"destination": "..."}; returns a
     *  [NavResult] JSON, never throws (Python turns the error shape into
     *  the command result). */
    fun navigate(paramsJson: String): String {
        val destination = try {
            JSONObject(paramsJson).optString("destination", "")
        } catch (e: Exception) {
            ""
        }
        return NavLauncher.navigate(app, destination).toJson()
    }

    /** Session state pushed by the Python observer every tick. */
    fun updateState(stateJson: String) {
        if (closed) return
        val state = try {
            JSONObject(stateJson).optString("state", "starting")
        } catch (e: Exception) {
            "starting"
        }
        GadgetState.session.value = state
        GadgetService.onSessionState(state)
    }

    /** Identity name pushed once the Python side has one. */
    fun setBleName(name: String) {
        if (name.isNotBlank()) GadgetState.bleName.value = name
    }

    fun close() {
        closed = true
        if (current === this) current = null
    }
}
