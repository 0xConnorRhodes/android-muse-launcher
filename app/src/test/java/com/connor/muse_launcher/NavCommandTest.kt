package com.connor.muse_launcher

import android.content.Intent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The navigate helpers: places-map resolution (via the local Places
 *  store), the proven navigation URI, validation. */
@RunWith(RobolectricTestRunner::class)
class NavCommandTest {
    private fun places(vararg pairs: Pair<String, String>): Places {
        val dir = java.nio.file.Files.createTempDirectory("places-test").toFile()
        val p = Places(java.io.File(dir, Places.FILE_NAME))
        for ((name, query) in pairs) p.set(name, query)
        return p
    }

    @Test
    fun resolvesSeedPlacesCaseInsensitively() {
        val p = places() // fresh store = the seed
        assertEquals("1600 Amphitheatre Pkwy, Mountain View, CA 94043", NavCommand.resolveQuery("home", p))
        assertEquals("1600 Amphitheatre Pkwy, Mountain View, CA 94043", NavCommand.resolveQuery("HOME", p))
        assertEquals("1600 Amphitheatre Pkwy, Mountain View, CA 94043", NavCommand.resolveQuery(" Home ", p))
        assertEquals("1 Infinite Loop, Cupertino, CA 95014", NavCommand.resolveQuery("Work", p))
        assertEquals("350 5th Ave, New York, NY 10118", NavCommand.resolveQuery("CHURCH", p))
    }

    @Test
    fun passesAnythingElseThroughUnchanged() {
        val p = places()
        assertEquals("1600 Amphitheatre Parkway", NavCommand.resolveQuery("1600 Amphitheatre Parkway", p))
        assertEquals("a neighborhood grocery store", NavCommand.resolveQuery("a neighborhood grocery store", p))
        // A non-exact match on a place name is still free text.
        assertEquals("home depot", NavCommand.resolveQuery("home depot", p))
        assertEquals("", NavCommand.resolveQuery("", p))
    }

    @Test
    fun buildsTheProvenNavigationUri() {
        val p = places()
        assertEquals(
            "google.navigation:q=1600%20Amphitheatre%20Pkwy%2C%20Mountain%20View%2C%20CA%2094043",
            NavCommand.navUri(NavCommand.resolveQuery("home", p)),
        )
        assertEquals("google.navigation:q=downtown", NavCommand.navUri("downtown"))
        // Spaces become %20 (never '+'), so Maps reads them as spaces.
        assertFalse(NavCommand.navUri("a b").contains("+"))
        assertTrue(NavCommand.navUri("a b").contains("%20"))
    }

    @Test
    fun linkDestinationsPassThroughUnwrapped() {
        // A google.navigation: URI is the retired backend's exact wire
        // shape, it must ride unbuilt as the data URI, Maps pinned, and
        // never be wrapped again in google.navigation:q=.
        val nav = "google.navigation:q=350%205th%20Ave%2C%20New%20York%2C%20NY"
        val navSpec = NavCommand.specFor(nav, places())
        assertEquals(Intent.ACTION_VIEW, navSpec.action)
        assertEquals(nav, navSpec.data)
        assertEquals(NavCommand.MAPS_PACKAGE, navSpec.pkg)
        assertTrue(NavCommand.isLink(nav))

        // A Maps directions URL likewise rides as-is, Maps pinned.
        val directions = "https://www.google.com/maps/dir/?api=1&destination=Mountain+View"
        val dirSpec = NavCommand.specFor(directions, places())
        assertEquals(Intent.ACTION_VIEW, dirSpec.action)
        assertEquals(directions, dirSpec.data)
        assertEquals(NavCommand.MAPS_PACKAGE, dirSpec.pkg)
        assertTrue(NavCommand.isLink(directions))
        assertTrue(NavCommand.isLink("http://maps.google.com/?q=x"))
        assertFalse(NavCommand.isLink("1600 Amphitheatre Pkwy"))
        assertFalse(NavCommand.isLink("home"))

        // resolveQuery never treats a link as a place name.
        assertEquals(nav, NavCommand.resolveQuery(nav, places()))
    }

    @Test
    fun linksGetTheUriBoundQueriesKeepTheTightOne() {
        // A directions URL is routinely longer than the search-query cap.
        assertNull(NavCommand.validate("https://www.google.com/maps/dir/?api=1&destination=" + "a".repeat(400)))
        assertEquals("destination is too long", NavCommand.validate("a".repeat(NavCommand.MAX_DESTINATION_LEN + 1)))
        assertEquals("destination is too long", NavCommand.validate("https://x.com/" + "a".repeat(NavCommand.MAX_URI_LEN + 1)))
        assertNull(NavCommand.validate("google.navigation:q=" + "a".repeat(NavCommand.MAX_URI_LEN - 20)))
    }

    @Test
    fun navigateSpecCarriesTheMapsPinnedView() {
        val spec = NavCommand.specFor("home", places())
        assertEquals(Intent.ACTION_VIEW, spec.action)
        assertEquals(NavCommand.navUri("1600 Amphitheatre Pkwy, Mountain View, CA 94043"), spec.data)
        assertEquals(NavCommand.MAPS_PACKAGE, spec.pkg)
        assertNull(spec.type)
    }

    @Test
    fun summaryUsesTheResolvedPlace() {
        assertEquals("Navigate to 1600 Amphitheatre Pkwy, Mountain View, CA 94043", NavCommand.summary("home", places()))
        assertEquals("Navigate to downtown", NavCommand.summary("downtown", places()))
    }

    @Test
    fun openUriValidation() {
        assertEquals("uri is required", validateOpenUri(null))
        assertEquals("uri is required", validateOpenUri(""))
        assertEquals("uri is required", validateOpenUri("   "))
        assertEquals("uri is too long", validateOpenUri("a".repeat(NavCommand.MAX_URI_LEN + 1)))
        assertEquals("uri needs a scheme (e.g. https://…)", validateOpenUri("example.com/page"))
        assertNull(validateOpenUri("https://example.com/page"))
        assertNull(validateOpenUri("mailto:someone@example.com"))
        assertNull(validateOpenUri("market://details?id=x"))
    }
}

/** Launch-decision and result-mapping logic, all pure. */
@RunWith(RobolectricTestRunner::class)
class LaunchPlannerTest {
    @Test
    fun rejectsEmptyAndOversizedDestinations() {
        assertEquals("destination is required", NavCommand.validate(null))
        assertEquals("destination is required", NavCommand.validate(""))
        assertEquals("destination is required", NavCommand.validate("   "))
        assertEquals("destination is too long", NavCommand.validate("a".repeat(NavCommand.MAX_DESTINATION_LEN + 1)))
        assertNull(NavCommand.validate("home"))
    }

    @Test
    fun overlayGrantMeansDirectFirst() {
        assertEquals(LaunchPlanner.Step.DIRECT, LaunchPlanner.firstStep(canDrawOverlays = true))
        assertEquals(LaunchPlanner.Step.FALLBACK, LaunchPlanner.firstStep(canDrawOverlays = false))
    }

    @Test
    fun directFailureFallsBackNeverRetries() {
        assertEquals(LaunchPlanner.Step.DONE_MARKER, LaunchPlanner.afterDirect(directSucceeded = true))
        assertEquals(LaunchPlanner.Step.FALLBACK, LaunchPlanner.afterDirect(directSucceeded = false))
    }

    @Test
    fun resultMappingCoversEveryPath() {
        val direct = LaunchPlanner.result("1600 Amphitheatre Pkwy, Mountain View, CA 94043", LaunchPlanner.Step.DONE_MARKER, locked = false, failure = null)
        assertTrue(direct.ok)
        assertEquals(LaunchStatus.LAUNCHED_DIRECT, direct.status)
        assertEquals("1600 Amphitheatre Pkwy, Mountain View, CA 94043", direct.target)
        assertFalse(direct.locked)
        assertNull(direct.reason)

        val fallback = LaunchPlanner.result("downtown", LaunchPlanner.Step.FALLBACK, locked = true, failure = null)
        assertTrue(fallback.ok)
        assertEquals(LaunchStatus.FALLBACK_NOTIFICATION, fallback.status)
        assertTrue(fallback.locked)
        assertNull(fallback.reason)

        // The 2026-11-14 Clock incident: a shade-only delivery must say WHY
        // the direct start was skipped or refused, or the reason (a missing
        // component, a refused background start) stays invisible.
        val explained = LaunchPlanner.result(
            "timer", LaunchPlanner.Step.FALLBACK, locked = false,
            failure = "ActivityNotFoundException: target activity missing",
        )
        assertTrue(explained.ok)
        assertEquals(LaunchStatus.FALLBACK_NOTIFICATION, explained.status)
        assertEquals("ActivityNotFoundException: target activity missing", explained.reason)

        val failed = LaunchPlanner.result("home", LaunchPlanner.Step.FAILED, locked = false, failure = "Maps missing")
        assertFalse(failed.ok)
        assertEquals(LaunchStatus.FAILED, failed.status)
        assertEquals("Maps missing", failed.reason)
    }
}

/** The JSON shape handed across the Python bridge and back. */
@RunWith(RobolectricTestRunner::class)
class LaunchResultTest {
    private fun assertJsonEquals(expected: String, actual: String) {
        // Android's JSONObject has no structural equals (identity only), so
        // compare key sets and values directly.
        val e = org.json.JSONObject(expected)
        val a = org.json.JSONObject(actual)
        assertEquals(e.length(), a.length())
        val keys = e.keys().asSequence().toList()
        for (k in keys) {
            assertTrue("missing key: $k", a.has(k))
            assertEquals(e.opt(k), a.opt(k))
        }
    }

    @Test
    fun successShapeCarriesStatusLockedAndTarget() {
        val json = LaunchResult(true, LaunchStatus.FALLBACK_NOTIFICATION, true, "downtown").toJson()
        assertJsonEquals(
            """{"ok":true,"status":"fallback_notification","locked":true,"target":"downtown"}""",
            json,
        )
    }

    @Test
    fun failureShapeCarriesReason() {
        val json = LaunchResult(false, LaunchStatus.FAILED, false, "home", "Maps missing").toJson()
        assertJsonEquals(
            """{"ok":false,"status":"failed","locked":false,"target":"home","reason":"Maps missing"}""",
            json,
        )
    }

    @Test
    fun roundTripsAndMapsUnknownStatusToFailed() {
        val original = LaunchResult(true, LaunchStatus.LAUNCHED_DIRECT, true, "1600 Amphitheatre Pkwy, Mountain View, CA 94043")
        val parsed = LaunchResult.fromJson(original.toJson())
        assertEquals(original, parsed)

        val unknown = LaunchResult.fromJson("""{"ok":true,"status":"hijacked","locked":false,"target":"x"}""")
        // An unknown status string can never be trusted as a success marker.
        assertEquals(LaunchStatus.FAILED, unknown.status)
    }

    @Test
    fun timingAndCommandIdRideTheJsonWhenPresent() {
        // v9 delivery-leg timing: the music latency work needs the launcher's
        // received→delivered window plus the command id in the result so
        // the agent can correlate with the app's ack/result docs.
        val timing = LaunchTiming(receivedAtMs = 1000, startActivityAtMs = 1375)
        assertEquals(375L, timing.launchMs)
        val json = LaunchResult(true, LaunchStatus.LAUNCHED_DIRECT, false, "target", timing = timing, commandId = "abc-123").toJson()
        val o = org.json.JSONObject(json)
        assertEquals(1000L, o.getLong("receivedAtMs"))
        assertEquals(1375L, o.getLong("startActivityAtMs"))
        assertEquals(375L, o.getLong("launchMs"))
        assertEquals("abc-123", o.getString("commandId"))

        val parsed = LaunchResult.fromJson(json)
        assertEquals(timing, parsed.timing)
        assertEquals("abc-123", parsed.commandId)
    }

    @Test
    fun timingWithoutDeliveryOmitsDurationAndCommandId() {
        // A validation-failed result never delivered anything: receivedAtMs
        // only, and no commandId key at all (older executors must not see
        // surprise keys).
        val json = LaunchResult(false, LaunchStatus.FAILED, false, "x", reason = "bad", timing = LaunchTiming(receivedAtMs = 5)).toJson()
        val o = org.json.JSONObject(json)
        assertEquals(5L, o.getLong("receivedAtMs"))
        assertFalse(o.has("startActivityAtMs"))
        assertFalse(o.has("launchMs"))
        assertFalse(o.has("commandId"))
        assertNull(LaunchResult.fromJson(json).timing?.startActivityAtMs)
    }
}
