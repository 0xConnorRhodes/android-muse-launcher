package com.connor.muse_launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel

/**
 * Sign-in progress for the status screen.
 *
 * The activity is recreated on split-view resize, fold, and rotation.
 * [step] and [sessionKey] are in [SavedStateHandle] so the code step comes
 * back. The email, phone, and one-time codes stay in this ViewModel's
 * memory only: a configuration change keeps them, and they are never
 * written to the handle (the system persists that handle to disk).
 * [sessionKey] is the in-memory auth session's waterfall id, not a token
 * and not the contact. The auth session itself stays in the Python
 * process, which survives the recreation.
 */
class SignInViewModel(private val saved: SavedStateHandle) : ViewModel() {
    var step by mutableStateOf(saved.get<String>(STEP) ?: "contact")
        private set
    var sessionKey by mutableStateOf(saved.get<String>(SESSION) ?: "")
        private set
    var contact by mutableStateOf("")
    var code by mutableStateOf("")
    var secondCode by mutableStateOf("")
    var methods by mutableStateOf(listOf<String>())
    var status by mutableStateOf("")
    var busy by mutableStateOf(false)

    fun showCodeStep(sessionKey: String) {
        this.sessionKey = sessionKey
        saved[SESSION] = sessionKey
        code = ""
        status = ""
        goToStep("code")
    }

    fun showTwoFactor(methods: List<String>) {
        this.methods = methods
        status = ""
        goToStep("two_factor")
    }

    fun showSecondCode() {
        status = ""
        goToStep("second_code")
    }

    fun clearSecrets() {
        contact = ""
        code = ""
        secondCode = ""
        methods = emptyList()
        status = ""
        sessionKey = ""
        saved[SESSION] = ""
        goToStep("contact")
    }

    /**
     * A recreated activity whose Python auth session is gone (process
     * death) cannot submit the old code. Drop back to the contact step.
     * A matching [liveKey] means the same in-memory session is still there.
     */
    fun reconcile(liveKey: String?) {
        if (step == "contact") return
        if (!liveKey.isNullOrEmpty() && liveKey == sessionKey) return
        code = ""
        secondCode = ""
        methods = emptyList()
        status = ""
        sessionKey = ""
        saved[SESSION] = ""
        goToStep("contact")
    }

    /** The `step` property's generated JVM setter is also named setStep,
     *  so this helper carries a distinct name. */
    private fun goToStep(value: String) {
        step = value
        saved[STEP] = value
    }

    private companion object {
        const val STEP = "sign_in_step"
        const val SESSION = "sign_in_session"
    }
}
