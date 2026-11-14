package com.connor.muse_launcher

import android.content.Context
import org.json.JSONObject

/**
 * The Kotlin half of the Python command bridge: this object is passed into
 * Python (JSON string in/out, like muse-gadget-everywhere's DeviceBridge)
 * and is the ONLY path from the gadget session to the phone's UI. Every
 * command method is a one-line dispatch into [GadgetCommands], which is
 * also what the debug intent drives, one dispatcher, one trust boundary.
 * Python resolves nothing: destination resolution, intent building and
 * the launch decision live in Kotlin ([Launcher], [LaunchPlanner]) so they
 * are unit-testable and no untyped capability can leak through the bridge.
 * updateState() is the Python observer's session-state feed for the
 * notification and the status screen.
 */
class GadgetBridge(context: Context) {
    private val app = context.applicationContext
    @Volatile private var closed = false

    init {
        current = this
    }

    companion object {
        private const val TAG = "GadgetBridge"

        // The service compares this against its own bridge to detect a
        // restart racing a live Python runtime from the previous instance.
        @android.annotation.SuppressLint("StaticFieldLeak") // application context only
        @Volatile var current: GadgetBridge? = null
            private set
    }

    /** Launch commands: navigate, open, intent. Returns a [LaunchResult]
     *  JSON, never throws (Python turns the error shape into the command
     *  result). */
    fun navigate(paramsJson: String): String = GadgetCommands.invoke(app, "navigate", paramsJson)

    fun open(paramsJson: String): String = GadgetCommands.invoke(app, "open", paramsJson)

    fun intent(paramsJson: String): String = GadgetCommands.invoke(app, "intent", paramsJson)

    /** Places management over the launcher's own map. Returns
     *  {"ok":true,"payload":{…}} or {"ok":false,"reason":"…"}. */
    fun placesList(paramsJson: String): String = GadgetCommands.invoke(app, "places_list", paramsJson)

    fun placesSet(paramsJson: String): String = GadgetCommands.invoke(app, "places_set", paramsJson)

    fun placesDelete(paramsJson: String): String = GadgetCommands.invoke(app, "places_delete", paramsJson)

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
