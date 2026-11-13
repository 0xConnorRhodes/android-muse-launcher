package com.connor.muse_launcher

/**
 * The navigate command, split so the decision logic stays free of Android
 * calls (host JVM unit tests drive every path) and only [NavLauncher]
 * touches android.*.
 *
 * Flow per the confirmed spec: resolve the destination against the built-in
 * places map (case-insensitive exact match), anything else passes through
 * unchanged as the Maps query; try a direct startActivity under the
 * draw-over-other-apps exemption first; on any failure (or without the
 * grant) post the one-tap fallback notification with a full-screen intent.
 * A locked phone is not a blocker: launch anyway and report locked=true.
 */
object NavCommand {
    /** Built-in places: case-insensitive exact match wins over free text. */
    val PLACES: Map<String, String> = mapOf(
        "home" to "1600 Amphitheatre Pkwy, Mountain View, CA 94043",
        "work" to "1 Infinite Loop, Cupertino, CA 95014",
        "church" to "350 5th Ave, New York, NY 10118",
    )

    /** Maps package the navigation URI is pointed at. */
    const val MAPS_PACKAGE = "com.google.android.apps.maps"

    /** URI scheme prefix Google Maps handles for turn-by-turn navigation,
     *  same form the existing launcher app ships (the retired in-fleet launcher app). */
    const val NAV_URI_PREFIX = "google.navigation:q="

    /** Reject absurd inputs before they reach Kotlin from Python. */
    const val MAX_DESTINATION_LEN = 300

    /** Case-insensitive exact match on the places map; everything else
     *  passes through unchanged as the Maps query. */
    fun resolveQuery(destination: String): String =
        PLACES[destination.trim().lowercase()] ?: destination

    /** The intent data URI for a resolved query, percent-encoded the way
     *  Maps expects (java.net.URLEncoder is form encoding, so '+' must be
     *  rewritten; Maps reads %20 as a space, + as a literal plus). */
    fun navUri(query: String): String =
        NAV_URI_PREFIX + java.net.URLEncoder.encode(query, "UTF-8").replace("+", "%20")

    /** Short human summary for the UI and the fallback notification. */
    fun summary(destination: String): String = "Navigate to ${resolveQuery(destination)}"
}

/** Result status strings returned on the gadget session. */
enum class NavStatus { LAUNCHED_DIRECT, FALLBACK_NOTIFICATION, FAILED }

/** One navigate invocation's outcome, JSON-shape the Python executor
 *  forwards as the command result (Kotlin object passed into Python,
 *  JSON string in and out, like muse-gadget-everywhere's DeviceBridge). */
data class NavResult(
    val ok: Boolean,
    val status: NavStatus,
    val locked: Boolean,
    val query: String,
    val reason: String? = null,
) {
    fun toJson(): String {
        val o = org.json.JSONObject()
        o.put("ok", ok)
        o.put("status", status.name.lowercase())
        o.put("locked", locked)
        o.put("query", query)
        if (reason != null) o.put("reason", reason)
        return o.toString()
    }

    companion object {
        /** Parse a [NavResult] JSON produced by [toJson]. Only trusted for
         *  shapes this app writes; unknown status strings map to FAILED. */
        fun fromJson(json: String): NavResult {
            val o = org.json.JSONObject(json)
            val status = runCatching {
                NavStatus.valueOf(o.getString("status").uppercase())
            }.getOrDefault(NavStatus.FAILED)
            return NavResult(
                ok = o.optBoolean("ok", false),
                status = status,
                locked = o.optBoolean("locked", false),
                query = o.optString("query", ""),
                reason = if (o.has("reason") && !o.isNull("reason")) o.getString("reason") else null,
            )
        }
    }
}

/**
 * Pure decision logic for one command: fed facts (overlay grant, whether
 * the direct start threw, whether the input was valid), picks the result.
 */
object NavPlanner {
    enum class Step { DIRECT, FALLBACK, DONE_MARKER }

    /** First step: direct when the draw-over-other-apps exemption is held,
     *  otherwise straight to the notification fallback. */
    fun firstStep(canDrawOverlays: Boolean): Step =
        if (canDrawOverlays) Step.DIRECT else Step.FALLBACK

    /** After a direct attempt: success ends the flow; any failure goes to
     *  the fallback notification (never a second direct attempt). */
    fun afterDirect(directSucceeded: Boolean): Step =
        if (directSucceeded) Step.DONE_MARKER else Step.FALLBACK

    /** Map the completed flow to a [NavResult]. */
    fun result(destination: String, step: Step, locked: Boolean, failure: String?): NavResult =
        when {
            step == Step.DONE_MARKER ->
                NavResult(true, NavStatus.LAUNCHED_DIRECT, locked, NavCommand.resolveQuery(destination))
            failure != null ->
                NavResult(false, NavStatus.FAILED, locked, NavCommand.resolveQuery(destination), failure)
            else ->
                NavResult(true, NavStatus.FALLBACK_NOTIFICATION, locked, NavCommand.resolveQuery(destination))
        }

    /** Input validation shared by the Kotlin bridge and its tests. */
    fun validate(destination: String?): String? = when {
        destination == null || destination.isBlank() -> "destination is required"
        destination.length > NavCommand.MAX_DESTINATION_LEN -> "destination is too long"
        else -> null
    }
}
