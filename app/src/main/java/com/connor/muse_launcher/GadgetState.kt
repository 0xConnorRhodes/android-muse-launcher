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

    /** Gadget BLE/identity name once known (MuseGadgetXXXXXX). */
    val bleName = MutableStateFlow<String?>(null)

    /** The last navigate command and its result, for the status screen. */
    val lastCommand = MutableStateFlow<LastCommand?>(null)

    data class LastCommand(
        val destination: String,
        val query: String,
        val status: NavStatus,
        val locked: Boolean,
        val reason: String?,
        val atMs: Long,
    )
}
