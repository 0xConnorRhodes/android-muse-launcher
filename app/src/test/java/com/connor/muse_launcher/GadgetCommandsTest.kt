package com.connor.muse_launcher

import android.app.NotificationManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The full dispatcher the Python bridge and the debug intent share:
 *  every command through GadgetCommands.invoke on a Robolectric app
 *  context. No overlay grant exists in Robolectric, so every launch takes
 *  the fallback-notification path, the same path the e2e scenarios
 *  prove against a real emulator. */
@RunWith(RobolectricTestRunner::class)
class GadgetCommandsTest {
    private val app: Context = RuntimeEnvironment.getApplication()

    private fun invoke(command: String, params: String): JSONObject =
        JSONObject(GadgetCommands.invoke(app, command, params))

    @Test
    fun receiverTargetedIntentBroadcastsAndNeverFallsBack() {
        TestProbeReceiver.reset()
        // Clock commands (clock v33+) target an exported RECEIVER: delivery
        // is a background broadcast - no overlay grant involved, no
        // fallback notification, same launched_direct vocabulary.
        val result = invoke(
            "intent",
            """{"action": "com.bnyro.clock.remote.COMMAND",
                "component": "com.connor.muse_launcher/.BootReceiver",
                "extras": {"cmd": {"t": "s", "v": "{\"action\":\"probe\"}"}}}""",
        )
        assertTrue(result.optBoolean("ok"))
        assertEquals("launched_direct", result.optString("status"))
        assertNull(result.opt("reason"))
        // the broadcast actually went out with the payload intact
        // (TestProbeReceiver is a debug-only manifest component); Robolectric
        // queues explicit broadcasts, so idle the main looper first
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val received = TestProbeReceiver.last
        assertEquals("com.bnyro.clock.remote.COMMAND", received?.action)
        assertEquals("{\"action\":\"probe\"}", received?.getStringExtra("cmd"))
    }

    @Test
    fun missingComponentFallsBackWithTheRawReason() {
        // a component that is neither receiver nor activity: the direct
        // path throws and the fallback carries the raw reason
        val result = invoke(
            "intent",
            """{"action": "com.bnyro.clock.remote.COMMAND",
                "component": "com.connor.muse_launcher/.NoSuchReceiver"}""",
        )
        assertTrue("status was ${result} (need ok+fallback)", result.optBoolean("ok"))
        assertEquals("fallback_notification", result.optString("status"))
        // with no overlay grant the reason is the no-grant note; the e2e's
        // granted case surfaces the raw ActivityNotFoundException instead
        assertTrue(result.optString("reason").isNotBlank())
    }

    @Test
    fun musicIntentCarriesCommandIdAndDeliveryTiming() {
        // v9 music latency work: the Music Player command id is extracted
        // from the intent extras (known target only) and the result carries
        // the delivery-leg timing, so the gadget result correlates with the
        // app's ack:<id> / command:<id> docs in the command-docs database.
        val result = invoke(
            "intent",
            """{"action": "com.connor.music_player.remote.COMMAND",
                "component": "com.connor.music_player/.remote.RemoteCommandActivity",
                "extras": {"cmd": {"t": "s", "v": "{\"action\":\"pause\"}"},
                            "command_id": {"t": "s", "v": "e2e-id-42"}}}""",
        )
        assertTrue(result.optBoolean("ok"))
        assertEquals("fallback_notification", result.optString("status"))
        assertEquals("e2e-id-42", result.optString("commandId"))
        assertTrue(result.has("receivedAtMs"))
        assertTrue(result.has("startActivityAtMs"))
        assertTrue(result.getLong("launchMs") >= 0)
    }

    @Test
    fun nonMusicIntentLeavesCommandIdOut() {
        // Only known remote-command targets get the commandId field; a
        // random app's command_id extra is not our contract.
        val result = invoke(
            "intent",
            """{"action": "android.intent.action.VIEW",
                "component": "com.example.other/.MainActivity",
                "extras": {"command_id": {"t": "s", "v": "nope"}}}""",
        )
        assertTrue(result.optBoolean("ok"))
        assertFalse(result.has("commandId"))
    }

    @Test
    fun dispatchesUnknownCommandsToAnError() {
        val result = invoke("shell", """{"cmd": "id"}""")
        assertFalse(result.optBoolean("ok"))
        assertTrue(result.optString("reason").contains("unsupported command"))
        assertTrue(result.optString("reason").contains("places_delete"))
    }

    @Test
    fun navigateResolvesAndFallsBackWithoutOverlayGrant() {
        val result = invoke("navigate", """{"destination": "home"}""")
        assertTrue(result.optBoolean("ok"))
        assertEquals("fallback_notification", result.optString("status"))
        assertEquals("1600 Amphitheatre Pkwy, Mountain View, CA 94043", result.optString("target"))
        assertFalse(result.optBoolean("locked"))

        // The fallback notification is posted and carries the navigate spec.
        val nm = app.getSystemService(NotificationManager::class.java)
        val notifications = shadowOf(nm).allNotifications
        assertTrue(notifications.any { it.extras.getString(android.app.Notification.EXTRA_TITLE) == "Tap to navigate" })
    }

    @Test
    fun navigateRejectsBlankDestinationWithARawReason() {
        val result = invoke("navigate", """{"destination": "   "}""")
        assertFalse(result.optBoolean("ok"))
        assertEquals("destination is required", result.optString("reason"))

        // The failed result renders in the UI (Last command card state).
        assertEquals(LaunchStatus.FAILED, GadgetState.lastCommand.value?.status)
        assertEquals("destination is required", GadgetState.lastCommand.value?.reason)
    }

    @Test
    fun openLaunchesAFallbackForHttps() {
        val result = invoke("open", """{"uri": "https://example.com/article"}""")
        assertTrue(result.optBoolean("ok"))
        assertEquals("fallback_notification", result.optString("status"))
        assertEquals("https://example.com/article", result.optString("target"))
        val nm = app.getSystemService(NotificationManager::class.java)
        assertTrue(
            shadowOf(nm).allNotifications.any {
                it.extras.getString(android.app.Notification.EXTRA_TITLE) == "Tap to open"
            },
        )
    }

    @Test
    fun openRejectsUriWithoutScheme() {
        val result = invoke("open", """{"uri": "example.com/no-scheme"}""")
        assertFalse(result.optBoolean("ok"))
        assertTrue(result.optString("reason").contains("scheme"))
    }

    @Test
    fun intentWithTypedExtrasFallsBackAndCarriesTheSpec() {
        val params = """
            {"action": "android.settings.SETTINGS",
             "extras": {"from": {"t": "s", "v": "muse"}, "n": {"t": "i", "v": 7}}}
        """.trimIndent()
        val result = invoke("intent", params)
        assertTrue(result.optBoolean("ok"))
        assertEquals("fallback_notification", result.optString("status"))
        assertEquals("SETTINGS", result.optString("target"))
    }

    @Test
    fun intentWithBadFlagFailsWithTheRawReason() {
        val result = invoke("intent", """{"action": "a", "flags": ["NOT_A_FLAG"]}""")
        assertFalse(result.optBoolean("ok"))
        assertTrue(result.optString("reason").contains("unknown flag name"))
    }

    @Test
    fun placesRoundTripThroughTheDispatcher() {
        val set = invoke("places_set", """{"name": "gym-ui-test", "query": "1 Market St"}""")
        assertTrue(set.optBoolean("ok"))
        assertEquals("gym-ui-test", set.optJSONObject("payload")!!.optString("name"))

        val list = invoke("places_list", "{}")
        val places = list.optJSONObject("payload")!!.optJSONArray("places")!!
        assertTrue(places.length() >= 4)
        var found = false
        for (i in 0 until places.length()) {
            if (places.getJSONObject(i).optString("name") == "gym-ui-test") {
                assertEquals("1 Market St", places.getJSONObject(i).optString("query"))
                found = true
            }
        }
        assertTrue(found)

        val del = invoke("places_delete", """{"name": "GYM-UI-TEST"}""")
        assertTrue(del.optBoolean("ok"))
        assertTrue(del.optJSONObject("payload")!!.optBoolean("deleted"))
        val after = invoke("places_list", "{}")
        val remaining = after.optJSONObject("payload")!!.optJSONArray("places")!!
        var stillThere = false
        for (i in 0 until remaining.length()) {
            if (remaining.getJSONObject(i).optString("name") == "gym-ui-test") stillThere = true
        }
        assertFalse(stillThere)
    }

    @Test
    fun placesSetValidationErrorsSurface() {
        val result = invoke("places_set", """{"name": "  ", "query": "q"}""")
        assertFalse(result.optBoolean("ok"))
        assertEquals("name is required", result.optString("reason"))
        assertNull(result.optJSONObject("payload"))
    }

    @Test
    fun badParamsJsonFailsCleanly() {
        val result = GadgetCommands.invoke(app, "navigate", "not-json-at-all")
        // JSONObject("not-json-at-all") throws -> dispatcher catches and
        // returns a failed result, never a crash.
        assertFalse(JSONObject(result).optBoolean("ok"))
    }
}
