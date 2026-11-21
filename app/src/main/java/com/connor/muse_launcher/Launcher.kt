package com.connor.muse_launcher

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * The three launch commands (navigate, open, intent), split so decision
 * logic stays free of Android calls (host JVM unit tests drive every
 * path) and only [Launcher] touches android.*.
 *
 * Flow per the proven launch path: build the intent; try a direct
 * startActivity under the draw-over-other-apps exemption first; on any
 * failure (or without the grant) post the one-tap fallback notification
 * with a full-screen intent through [LaunchProxyActivity]. A locked phone
 * is not a blocker: launch anyway and report locked=true. Raw failure
 * reasons stay visible: they return as the failed result's reason AND
 * render in the Last command card.
 */
object NavCommand {
    /** Maps package the navigation URI is pointed at. */
    const val MAPS_PACKAGE = "com.google.android.apps.maps"

    /** URI scheme prefix Google Maps handles for turn-by-turn navigation,
     *  same form the retired launcher app shipped. */
    const val NAV_URI_PREFIX = "google.navigation:q="

    /** Reject absurd inputs before they reach Kotlin from Python. */
    const val MAX_DESTINATION_LEN = 300

    /** Max length for an open command's URI. */
    const val MAX_URI_LEN = 2048

    /** Resolve a navigate destination: Muse may have already resolved the
     *  name against your own places store (caller-side, server-side)
     *  and sent the address; a bare name that matches this launcher's own
     *  places map resolves here; anything else passes through unchanged
     *  as the Maps query. */
    fun resolveQuery(destination: String, places: Places): String =
        places.resolve(destination) ?: destination

    /** A destination that is already a navigation link instead of a search
     *  query: a google.navigation: URI (the exact wire shape the retired
     *  launcher backend's navigation_spec built) or an http(s) URL (a Maps
     *  directions link). Links ride as the intent data URI unbuilt, the
     *  launcher must never wrap one in google.navigation:q=. */
    fun isLink(destination: String): Boolean =
        destination.startsWith("google.navigation:") ||
            destination.startsWith("http://") ||
            destination.startsWith("https://")

    /** The intent data URI for a resolved query, percent-encoded the way
     *  Maps expects (java.net.URLEncoder is form encoding, so '+' must be
     *  rewritten; Maps reads %20 as a space, + as a literal plus). */
    fun navUri(query: String): String =
        NAV_URI_PREFIX + java.net.URLEncoder.encode(query, "UTF-8").replace("+", "%20")

    /** Short human summary for the UI and the fallback notification. */
    fun summary(destination: String, places: Places): String =
        "Navigate to ${resolveQuery(destination, places)}"

    /** The navigate command as a full intent spec (data + pinned Maps
     *  package), so every launch command, navigate included, shares one
     *  fallback representation: an IntentSpec JSON. A link destination
     *  passes through as the data URI with Maps pinned (Maps registers its
     *  own directions URLs; anything else comes back as an honest
     *  fallback with the raw reason, generic URLs belong to `open`). */
    fun specFor(destination: String, places: Places): IntentSpec {
        val query = resolveQuery(destination, places)
        return when {
            isLink(query) -> IntentSpec(
                action = Intent.ACTION_VIEW,
                data = query,
                pkg = MAPS_PACKAGE,
            )
            else -> IntentSpec(
                action = Intent.ACTION_VIEW,
                data = navUri(query),
                pkg = MAPS_PACKAGE,
            )
        }
    }

    /** Input validation shared by the Kotlin bridge and its tests. Links
     *  get the open command's URI bound (a Maps directions URL runs far
     *  past the search-query cap); queries keep the tight one. */
    fun validate(destination: String?): String? = when {
        destination == null || destination.isBlank() -> "destination is required"
        isLink(destination) ->
            if (destination.length > MAX_URI_LEN) "destination is too long" else null
        destination.length > MAX_DESTINATION_LEN -> "destination is too long"
        else -> null
    }
}

/** Validate an open command's URI. */
fun validateOpenUri(uri: String?): String? = when {
    uri == null || uri.isBlank() -> "uri is required"
    uri.length > NavCommand.MAX_URI_LEN -> "uri is too long"
    !uri.contains(':') -> "uri needs a scheme (e.g. https://…)"
    else -> null
}

/** Result status strings returned on the gadget session. */
enum class LaunchStatus { LAUNCHED_DIRECT, FALLBACK_NOTIFICATION, FAILED }

/**
 * Delivery-leg timing for one launch (the v9 music latency work):
 * when the launcher received the command and when the delivery call
 * (startActivity / sendBroadcast) returned, so the agent can see the
 * launcher's share of command latency and correlate the command_id
 * with the target app's ack/result docs. The gadget result JSON adds:
 * `receivedAtMs`, `startActivityAtMs`, `launchMs` (duration, ms), and
 * `commandId` when the target is a known remote-command activity.
 */
data class LaunchTiming(
    val receivedAtMs: Long,
    val startActivityAtMs: Long? = null,
) {
    val launchMs: Long? get() = startActivityAtMs?.let { it - receivedAtMs }
}

/** One launch invocation's outcome, JSON-shape the Python executor
 *  forwards as the command result (Kotlin object passed into Python,
 *  JSON string in and out, like muse-gadget-everywhere's DeviceBridge).
 *  [target] is the resolved Maps query for navigate, the URI for open,
 *  and the spec summary for intent. */
data class LaunchResult(
    val ok: Boolean,
    val status: LaunchStatus,
    val locked: Boolean,
    val target: String,
    val reason: String? = null,
    val timing: LaunchTiming? = null,
    val commandId: String? = null,
) {
    fun toJson(): String {
        val o = org.json.JSONObject()
        o.put("ok", ok)
        o.put("status", status.name.lowercase())
        o.put("locked", locked)
        o.put("target", target)
        if (reason != null) o.put("reason", reason)
        if (timing != null) {
            o.put("receivedAtMs", timing.receivedAtMs)
            timing.startActivityAtMs?.let { o.put("startActivityAtMs", it) }
            timing.launchMs?.let { o.put("launchMs", it) }
        }
        if (commandId != null) o.put("commandId", commandId)
        return o.toString()
    }

    companion object {
        /** Parse a [LaunchResult] JSON produced by [toJson]. Only trusted
         *  for shapes this app writes; unknown status strings map to FAILED. */
        fun fromJson(json: String): LaunchResult {
            val o = org.json.JSONObject(json)
            val status = runCatching {
                LaunchStatus.valueOf(o.getString("status").uppercase())
            }.getOrDefault(LaunchStatus.FAILED)
            val hasTiming = o.has("receivedAtMs")
            return LaunchResult(
                ok = o.optBoolean("ok", false),
                status = status,
                locked = o.optBoolean("locked", false),
                target = o.optString("target", ""),
                reason = if (o.has("reason") && !o.isNull("reason")) o.getString("reason") else null,
                timing = if (hasTiming) {
                    LaunchTiming(
                        receivedAtMs = o.getLong("receivedAtMs"),
                        startActivityAtMs = if (o.has("startActivityAtMs")) o.getLong("startActivityAtMs") else null,
                    )
                } else {
                    null
                },
                commandId = if (o.has("commandId") && !o.isNull("commandId")) o.getString("commandId") else null,
            )
        }
    }
}

/**
 * Pure decision logic for one launch: fed facts (overlay grant, whether
 * the direct start threw, whether the input was valid), picks the result.
 */
object LaunchPlanner {
    enum class Step { DIRECT, FALLBACK, FAILED, BROADCAST, DONE_MARKER }

    /** First step: direct when the draw-over-other-apps exemption is held,
     *  otherwise straight to the notification fallback. */
    fun firstStep(canDrawOverlays: Boolean): Step =
        if (canDrawOverlays) Step.DIRECT else Step.FALLBACK

    /** After a direct attempt: success ends the flow; any failure goes to
     *  the fallback notification (never a second direct attempt). */
    fun afterDirect(directSucceeded: Boolean): Step =
        if (directSucceeded) Step.DONE_MARKER else Step.FALLBACK

    /** Map the completed flow to a [LaunchResult]. A FALLBACK result carries
     *  [failure] (the raw direct-start refusal) so the caller can see WHY the
     *  launch went to the shade, the 2026-11-14 Clock incident shipped as a
     *  bare `fallback_notification` and the ActivityNotFoundException (the
     *  target build predated the command activity) was invisible until the
     *  logcat was pulled by hand. [timing]/[commandId] ride along when the
     *  caller measured them (the v9 delivery-leg timing). */
    fun result(
        target: String,
        step: Step,
        locked: Boolean,
        failure: String?,
        timing: LaunchTiming? = null,
        commandId: String? = null,
    ): LaunchResult =
        when (step) {
            Step.DONE_MARKER -> LaunchResult(true, LaunchStatus.LAUNCHED_DIRECT, locked, target, timing = timing, commandId = commandId)
            // The shade path is a delivery: the raw reason (no overlay grant,
            // or the direct start's exception) rides along for the caller.
            Step.FALLBACK -> LaunchResult(true, LaunchStatus.FALLBACK_NOTIFICATION, locked, target, failure, timing, commandId)
            // A broadcast delivery (receiver-targeted specs): same success
            // vocabulary as a direct activity start - the broadcast was sent.
            Step.BROADCAST -> LaunchResult(true, LaunchStatus.LAUNCHED_DIRECT, locked, target, timing = timing, commandId = commandId)
            else -> LaunchResult(false, LaunchStatus.FAILED, locked, target, failure, timing, commandId)
        }
}

/**
 * The Android-side launch path, shared by all three launch commands
 * through the Python command bridge ([GadgetBridge]) and the debug
 * intent. Carries out one command: build, launch, report.
 */
object Launcher {
    private const val TAG = "Launcher"

    /** Known remote-command target whose intent extras carry the caller's
     *  command id (Music Player's RemoteCommandActivity, EXTRA_COMMAND_ID). */
    private const val MUSIC_PLAYER_PACKAGE = "com.connor.music_player"
    private const val MUSIC_COMMAND_ID_EXTRA = "command_id"

    /** navigate: resolve the destination, then launch the proven
     *  google.navigation intent. */
    fun navigate(context: Context, destination: String): LaunchResult {
        val timing = LaunchTiming(receivedAtMs = System.currentTimeMillis())
        val places = PlacesStore.get(context)
        val invalid = NavCommand.validate(destination)
        val query = NavCommand.resolveQuery(destination, places)
        if (invalid != null) {
            return record(context, "navigate", destination, LaunchPlanner.result(query, LaunchPlanner.Step.FAILED, locked(context), invalid, timing))
        }
        // target is the resolved query, the v6 contract (the UI and Muse
        // see the address Maps will be asked for, not the raw name).
        val result = launch(context, "navigate", query, NavCommand.specFor(destination, places), NavCommand.summary(destination, places), timing)
        return record(context, "navigate", destination, result)
    }

    /** open: a plain ACTION_VIEW on any URI, no package pinned, Android's
     *  resolver picks the handler. */
    fun open(context: Context, uri: String): LaunchResult {
        val timing = LaunchTiming(receivedAtMs = System.currentTimeMillis())
        val invalid = validateOpenUri(uri)
        if (invalid != null) {
            return record(context, "open", uri, LaunchPlanner.result(uri, LaunchPlanner.Step.FAILED, locked(context), invalid, timing))
        }
        val spec = IntentSpec(action = Intent.ACTION_VIEW, data = uri)
        val result = launch(context, "open", uri, spec, uri, timing)
        return record(context, "open", uri, result)
    }

    /** intent: the full arbitrary spec. Structural parse failures return
     *  FAILED with the raw reason (never a half-built launch). */
    fun intent(context: Context, params: JSONObject): LaunchResult {
        val timing = LaunchTiming(receivedAtMs = System.currentTimeMillis())
        val spec = try {
            IntentSpec.parse(params)
        } catch (e: Exception) {
            val reason = "invalid intent spec: ${e.message ?: e.javaClass.simpleName}"
            return record(context, "intent", "", LaunchPlanner.result("", LaunchPlanner.Step.FAILED, locked(context), reason, timing))
        }
        val built = try {
            spec.buildIntent()
        } catch (e: Exception) {
            val reason = "cannot build intent: ${e.message ?: e.javaClass.simpleName}"
            return record(context, "intent", spec.summary(), LaunchPlanner.result(spec.summary(), LaunchPlanner.Step.FAILED, locked(context), reason, timing))
        }
        val result = launchBuilt(context, "intent", spec.summary(), built, spec, timing = timing)
        return record(context, "intent", spec.summary(), result)
    }

    /** Build the intent from the spec, then run the shared flow. [target]
     *  is what the result and the UI report: the resolved Maps query for
     *  navigate, the URI for open. */
    private fun launch(
        context: Context,
        command: String,
        target: String,
        spec: IntentSpec,
        summary: String,
        timing: LaunchTiming,
    ): LaunchResult {
        val built = try {
            spec.buildIntent()
        } catch (e: Exception) {
            return LaunchPlanner.result(target, LaunchPlanner.Step.FAILED, locked(context), "cannot build intent: ${e.message}", timing)
        }
        return launchBuilt(context, command, summary, built, spec, fallbackTarget = target, timing = timing)
    }

    /**
     * The proven launch sequence from the retired launcher app: direct
     * startActivity under the SYSTEM_ALERT_WINDOW exemption first; on any
     * failure or without the grant, the high-importance full-screen-intent
     * notification whose tap (or auto-launch) opens the same intent through
     * LaunchProxyActivity. A gadget foreground service alone is NOT a
     * background-activity-launch exemption on Android 10+, which is why the
     * overlay grant and the fallback are design requirements, not options.
     * A locked phone is not a blocker: launch anyway, report locked=true.
     */
    private fun launchBuilt(
        context: Context,
        command: String,
        summary: String,
        built: Intent,
        spec: IntentSpec,
        fallbackTarget: String = summary,
        timing: LaunchTiming = LaunchTiming(receivedAtMs = System.currentTimeMillis()),
    ): LaunchResult {
        val isLocked = locked(context)
        val commandId = extractCommandId(built)

        // Receiver-targeted specs (clock commands since v33) BROADCAST:
        // delivery is background-only, never surfaces UI, and does not need
        // the draw-over-apps grant or the fallback notification at all.
        val component = built.component
        if (component != null && isReceiver(context, component)) {
            return try {
                context.sendBroadcast(built)
                LaunchPlanner.result(
                    fallbackTarget, LaunchPlanner.Step.BROADCAST, isLocked, null,
                    timing.copy(startActivityAtMs = System.currentTimeMillis()), commandId,
                )
            } catch (e: Exception) {
                val reason = "${e.javaClass.simpleName}: ${e.message ?: "no message"}"
                Log.w(TAG, "$command broadcast failed: $reason")
                LaunchPlanner.result(fallbackTarget, LaunchPlanner.Step.FAILED, isLocked, reason, timing, commandId)
            }
        }

        var directOk = false
        var directError: String? = null
        var step = LaunchPlanner.firstStep(Settings.canDrawOverlays(context))
        if (step == LaunchPlanner.Step.DIRECT) {
            directOk = try {
                context.startActivity(built)
                true
            } catch (e: Exception) {
                directError = "${e.javaClass.simpleName}: ${e.message ?: "no message"}"
                Log.w(TAG, "$command direct launch failed, falling back: $directError")
                false
            }
            step = LaunchPlanner.afterDirect(directOk)
        }
        if (directOk) {
            return LaunchPlanner.result(
                fallbackTarget, step, isLocked, null,
                timing.copy(startActivityAtMs = System.currentTimeMillis()), commandId,
            )
        }

        // Fallback: the notification is the launch path. Post it even when
        // the phone is locked (the full-screen intent wakes the screen), 
        // locked is reported, not enforced. The notification carries the
        // full intent spec; LaunchProxyActivity rebuilds and starts it.
        // The result carries WHY the direct start was skipped or refused
        // (no overlay grant / the raw Android exception), so a shade-only
        // delivery is never a mystery again.
        val reason = directError
            ?: "no draw-over-apps grant; not attempting a direct start"
        val posted = Notifier.postLaunchFallback(context, summary, specToJson(spec), fallbackTitle(command))
        // The shade IS the delivery when the direct start was skipped, so
        // the notification-post time lands in startActivityAtMs: the
        // duration receivedAt→here is the launcher's full delivery leg.
        val done = timing.copy(startActivityAtMs = System.currentTimeMillis())
        return if (posted) {
            LaunchPlanner.result(fallbackTarget, LaunchPlanner.Step.FALLBACK, isLocked, reason, done, commandId)
        } else {
            LaunchPlanner.result(
                fallbackTarget, LaunchPlanner.Step.FAILED, isLocked,
                "$reason; could not post the fallback notification", done, commandId,
            )
        }
    }

    /** True when [component] resolves to an exported receiver (clock
     *  commands since clock v33 broadcast to one). A component that
     *  resolves to neither receiver nor activity is a launch failure and
     *  falls through to the activity path, which reports the raw
     *  ActivityNotFoundException. */
    private fun isReceiver(context: Context, component: android.content.ComponentName): Boolean =
        try {
            context.packageManager.getReceiverInfo(component, 0)
            true
        } catch (_: Exception) {
            false
        }

    private fun fallbackTitle(command: String): String = when (command) {
        "navigate" -> "Tap to navigate"
        else -> "Tap to open"
    }

    private fun specToJson(spec: IntentSpec): String {
        val o = JSONObject()
        o.put("action", spec.action)
        spec.data?.let { o.put("data", it) }
        spec.pkg?.let { o.put("package", it) }
        spec.component?.let { o.put("component", it) }
        spec.type?.let { o.put("type", it) }
        if (spec.categories.isNotEmpty()) o.put("categories", org.json.JSONArray(spec.categories))
        if (spec.flags.isNotEmpty()) o.put("flags", org.json.JSONArray(spec.flags))
        if (spec.extras.isNotEmpty()) {
            val e = JSONObject()
            for ((key, tv) in spec.extras) {
                val (t, v) = tv
                val wrapped = JSONObject().put("t", t)
                when (v) {
                    is List<*> -> wrapped.put("v", org.json.JSONArray(v))
                    else -> wrapped.put("v", v)
                }
                e.put(key, wrapped)
            }
            o.put("extras", e)
        }
        return o.toString()
    }

    private fun locked(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    /**
     * The remote-command id for known targets (the v9 music latency
     * work): Music Player's RemoteCommandActivity takes its command id
     * in the `command_id` string extra. Extracted verbatim so the
     * gadget result correlates the delivery leg with the app's
     * `ack:<id>` / `command:<id>` docs in the command-docs database. Only the
     * known Music Player package is matched, other apps' extra keys
     * mean nothing to this result contract.
     */
    private fun extractCommandId(built: Intent): String? {
        val pkg = built.component?.packageName ?: return null
        if (pkg != MUSIC_PLAYER_PACKAGE) return null
        return built.getStringExtra(MUSIC_COMMAND_ID_EXTRA)?.takeIf { it.isNotBlank() }
    }

    private fun record(context: Context, command: String, rawInput: String, result: LaunchResult): LaunchResult {
        GadgetState.lastCommand.value = GadgetState.LastCommand(
            command = command,
            input = rawInput,
            target = result.target,
            status = result.status,
            locked = result.locked,
            reason = result.reason,
            atMs = System.currentTimeMillis(),
        )
        Log.i(TAG, "$command -> ${result.status} locked=${result.locked}")
        return result
    }
}

/**
 * The single dispatcher for gadget commands, used by the Python bridge
 * ([GadgetBridge]) and the debug intent alike, one code path, one trust
 * boundary. Returns the result JSON string (never throws).
 */
object GadgetCommands {
    private const val TAG = "GadgetCommands"

    private val LAUNCH = setOf("navigate", "open", "intent")
    private val PLACES = setOf("places_list", "places_set", "places_delete")

    fun invoke(app: Context, command: String, paramsJson: String): String = try {
        val params = JSONObject(paramsJson.ifBlank { "{}" })
        val result = when (command) {
            in LAUNCH -> launchResult(app, command, params)
            in PLACES -> placesResult(app, command, params)
            else -> errJson("unsupported command: $command (this gadget exposes navigate, open, intent, places_list, places_set, places_delete)")
        }
        // The full result JSON (contract + raw reason) lands in logcat so
        // gadget debugging and the e2e scenarios can see exactly what Muse
        // got back. No secrets ever pass through here.
        Log.i(TAG, "$command -> $result")
        result
    } catch (e: Exception) {
        Log.w(TAG, "$command dispatch failed: ${e.message}")
        errJson("$command failed: ${e.message ?: e.javaClass.simpleName}").also { Log.i(TAG, "$command -> $it") }
    }

    private fun launchResult(app: Context, command: String, params: JSONObject): String = when (command) {
        "navigate" -> Launcher.navigate(app, params.optString("destination", "")).toJson()
        "open" -> Launcher.open(app, params.optString("uri", "")).toJson()
        else -> Launcher.intent(app, params).toJson()
    }

    /** Places results carry {"ok":true,"payload":{…}} or
     *  {"ok":false,"reason":"…"} (the executor forwards the payload as-is). */
    private fun placesResult(app: Context, command: String, params: JSONObject): String = try {
        val places = PlacesStore.get(app)
        val payload: JSONObject = when (command) {
            "places_list" -> JSONObject().put(
                "places",
                JSONArray().apply {
                    for (p in places.list()) put(JSONObject().put("name", p.name).put("query", p.query))
                },
            )            "places_set" -> {
                val p = places.set(params.optString("name", ""), params.optString("query", ""))
                JSONObject().put("name", p.name).put("query", p.query)
            }
            else -> {
                val name = params.optString("name", "")
                JSONObject().put("name", name).put("deleted", places.delete(name))
            }
        }
        GadgetState.places.value = places.list()
        JSONObject().put("ok", true).put("payload", payload).toString()
    } catch (e: IllegalArgumentException) {
        errJson(e.message ?: "invalid places arguments")
    }

    private fun errJson(reason: String): String =
        JSONObject().put("ok", false).put("reason", reason).toString()
}
