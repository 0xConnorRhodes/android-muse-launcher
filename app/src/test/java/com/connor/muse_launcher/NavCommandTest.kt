package com.connor.muse_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The built-in places map: case-insensitive exact match, pass-through otherwise. */
@RunWith(RobolectricTestRunner::class)
class NavCommandTest {
    @Test
    fun resolvesHomeWorkChurchCaseInsensitively() {
        assertEquals("1600 Amphitheatre Pkwy, Mountain View, CA 94043", NavCommand.resolveQuery("home"))
        assertEquals("1600 Amphitheatre Pkwy, Mountain View, CA 94043", NavCommand.resolveQuery("HOME"))
        assertEquals("1600 Amphitheatre Pkwy, Mountain View, CA 94043", NavCommand.resolveQuery(" Home "))
        assertEquals("1 Infinite Loop, Cupertino, CA 95014", NavCommand.resolveQuery("Work"))
        assertEquals("350 5th Ave, New York, NY 10118", NavCommand.resolveQuery("CHURCH"))
    }

    @Test
    fun passesAnythingElseThroughUnchanged() {
        assertEquals("1600 Amphitheatre Parkway", NavCommand.resolveQuery("1600 Amphitheatre Parkway"))
        assertEquals("a neighborhood grocery store", NavCommand.resolveQuery("a neighborhood grocery store"))
        // A non-exact match on a place name is still free text.
        assertEquals("home depot", NavCommand.resolveQuery("home depot"))
        assertEquals("", NavCommand.resolveQuery(""))
    }

    @Test
    fun buildsTheProvenNavigationUri() {
        assertEquals(
            "google.navigation:q=1600%20Amphitheatre%20Pkwy%2C%20Mountain%20View%2C%20CA%2094043",
            NavCommand.navUri(NavCommand.resolveQuery("home")),
        )
        assertEquals("google.navigation:q=downtown", NavCommand.navUri("downtown"))
        // Spaces become %20 (never '+'), so Maps reads them as spaces.
        assertFalse(NavCommand.navUri("a b").contains("+"))
        assertTrue(NavCommand.navUri("a b").contains("%20"))
    }

    @Test
    fun summaryUsesTheResolvedPlace() {
        assertEquals("Navigate to 1600 Amphitheatre Pkwy, Mountain View, CA 94043", NavCommand.summary("home"))
        assertEquals("Navigate to downtown", NavCommand.summary("downtown"))
    }
}

/** Launch-decision and result-mapping logic, all pure. */
@RunWith(RobolectricTestRunner::class)
class NavPlannerTest {
    @Test
    fun rejectsEmptyAndOversizedDestinations() {
        assertEquals("destination is required", NavPlanner.validate(null))
        assertEquals("destination is required", NavPlanner.validate(""))
        assertEquals("destination is required", NavPlanner.validate("   "))
        assertEquals("destination is too long", NavPlanner.validate("a".repeat(NavCommand.MAX_DESTINATION_LEN + 1)))
        assertNull(NavPlanner.validate("home"))
    }

    @Test
    fun overlayGrantMeansDirectFirst() {
        assertEquals(NavPlanner.Step.DIRECT, NavPlanner.firstStep(canDrawOverlays = true))
        assertEquals(NavPlanner.Step.FALLBACK, NavPlanner.firstStep(canDrawOverlays = false))
    }

    @Test
    fun directFailureFallsBackNeverRetries() {
        assertEquals(NavPlanner.Step.DONE_MARKER, NavPlanner.afterDirect(directSucceeded = true))
        assertEquals(NavPlanner.Step.FALLBACK, NavPlanner.afterDirect(directSucceeded = false))
    }

    @Test
    fun resultMappingCoversEveryPath() {
        val direct = NavPlanner.result("home", NavPlanner.Step.DONE_MARKER, locked = false, failure = null)
        assertTrue(direct.ok)
        assertEquals(NavStatus.LAUNCHED_DIRECT, direct.status)
        assertEquals("1600 Amphitheatre Pkwy, Mountain View, CA 94043", direct.query)
        assertFalse(direct.locked)
        assertNull(direct.reason)

        val fallback = NavPlanner.result("downtown", NavPlanner.Step.FALLBACK, locked = true, failure = null)
        assertTrue(fallback.ok)
        assertEquals(NavStatus.FALLBACK_NOTIFICATION, fallback.status)
        assertTrue(fallback.locked)
        assertNull(fallback.reason)

        val failed = NavPlanner.result("home", NavPlanner.Step.FALLBACK, locked = false, failure = "Maps missing")
        assertFalse(failed.ok)
        assertEquals(NavStatus.FAILED, failed.status)
        assertEquals("Maps missing", failed.reason)
    }
}

/** The JSON shape handed across the Python bridge and back. */
@RunWith(RobolectricTestRunner::class)
class NavResultTest {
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
    fun successShapeCarriesStatusLockedAndQuery() {
        val json = NavResult(true, NavStatus.FALLBACK_NOTIFICATION, true, "downtown").toJson()
        assertJsonEquals(
            """{"ok":true,"status":"fallback_notification","locked":true,"query":"downtown"}""",
            json,
        )
    }

    @Test
    fun failureShapeCarriesReason() {
        val json = NavResult(false, NavStatus.FAILED, false, "home", "Maps missing").toJson()
        assertJsonEquals(
            """{"ok":false,"status":"failed","locked":false,"query":"home","reason":"Maps missing"}""",
            json,
        )
    }

    @Test
    fun roundTripsAndMapsUnknownStatusToFailed() {
        val original = NavResult(true, NavStatus.LAUNCHED_DIRECT, true, "1600 Amphitheatre Pkwy, Mountain View, CA 94043")
        val parsed = NavResult.fromJson(original.toJson())
        assertEquals(original, parsed)

        val unknown = NavResult.fromJson("""{"ok":true,"status":"hijacked","locked":false,"query":"x"}""")
        // An unknown status string can never be trusted as a success marker.
        assertEquals(NavStatus.FAILED, unknown.status)
    }
}
