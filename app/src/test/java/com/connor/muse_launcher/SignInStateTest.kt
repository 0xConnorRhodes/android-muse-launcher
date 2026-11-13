package com.connor.muse_launcher

import androidx.activity.ComponentActivity
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Split-view, fold, and rotation recreate the activity. The code step, the
 * typed contact, and the auth-session id must still be there. The contact
 * and the code are not in the saved handle, so a process death does not
 * write them to disk.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SignInStateTest {
    @Test
    fun recreationKeepsTheCodeStepContactAndSession() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val vm = ViewModelProvider(controller.get())[SignInViewModel::class.java]
        vm.contact = "person@example.test"
        vm.showCodeStep("wf-keep")
        vm.code = "123456"
        controller.recreate()
        val again = ViewModelProvider(controller.get())[SignInViewModel::class.java]
        assertEquals("code", again.step)
        assertEquals("person@example.test", again.contact)
        assertEquals("wf-keep", again.sessionKey)
        assertEquals("123456", again.code)
        again.reconcile("wf-keep")
        assertEquals("code", again.step)
        assertEquals("wf-keep", again.sessionKey)
    }

    @Test
    fun savedHandleRestoresTheStepWithoutTheContactOrCode() {
        val saved = SavedStateHandle()
        val vm = SignInViewModel(saved)
        vm.showCodeStep("wf-keep")
        vm.contact = "person@example.test"
        vm.code = "123456"
        val restored = SignInViewModel(saved)
        assertEquals("code", restored.step)
        assertEquals("wf-keep", restored.sessionKey)
        assertEquals("", restored.contact)
        assertEquals("", restored.code)
        assertEquals(false, saved.keys().contains("contact"))
    }

    @Test
    fun aMissingAuthSessionDropsBackToTheContactStep() {
        val vm = SignInViewModel(SavedStateHandle())
        vm.contact = "person@example.test"
        vm.showCodeStep("wf-keep")
        vm.reconcile(null)
        assertEquals("contact", vm.step)
        assertEquals("", vm.sessionKey)
        assertEquals("person@example.test", vm.contact)
        vm.showCodeStep("wf-keep")
        vm.reconcile("other-session")
        assertEquals("contact", vm.step)
    }
}
