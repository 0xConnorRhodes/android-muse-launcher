package com.connor.muse_launcher

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * App-wide observable state, written from the foreground service, the
 * Python bridge callback and pairing; collected by the Compose UI.
 * Kept in one plain object: one device, one session, no lifecycle tricks.
 */
object GadgetState {
    /** Kotlin-side service lifecycle: stopped, starting, running, error. */
    val service = MutableStateFlow("stopped")

    /** Session state exactly as the Python observer reports it:
     *  unpaired / connecting / connected / reconnecting / error. */
    val session = MutableStateFlow<String?>(null)

    /** Gadget identity name once known (MuseGadgetXXXXXX). */
    val bleName = MutableStateFlow<String?>(null)

    /** The last launch command (navigate/open/intent) and its result,
     *  for the status screen. Raw failure reasons render here. */
    val lastCommand = MutableStateFlow<LastCommand?>(null)

    /** The current local places map, kept in sync by the places
     *  commands and refreshed on resume. */
    val places = MutableStateFlow<List<Places.Place>>(emptyList())

    data class LastCommand(
        val command: String,
        val input: String,
        val target: String,
        val status: LaunchStatus,
        val locked: Boolean,
        val reason: String?,
        val atMs: Long,
    )
}
