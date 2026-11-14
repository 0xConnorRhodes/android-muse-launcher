package com.connor.muse_launcher

import android.content.Intent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The arbitrary-intent spec: the exact JSON shape the retired Launcher
 * backend signed ( IntentSpec.kt from the retired in-fleet launcher app, archived
 * 2026-11-13), now parsed and built on-device. Structural validation only
 *, no allowlist, by design.
 */
@RunWith(RobolectricTestRunner::class)
class IntentSpecTest {
    private fun parse(json: String): IntentSpec = IntentSpec.parse(JSONObject(json))

    @Test
    fun parsesMinimalActionOnlySpec() {
        val spec = parse("""{"action": "android.settings.SETTINGS"}""")
        assertEquals("android.settings.SETTINGS", spec.action)
        assertNull(spec.data)
        assertNull(spec.pkg)
        assertNull(spec.component)
        assertNull(spec.type)
        assertTrue(spec.categories.isEmpty())
        assertTrue(spec.flags.isEmpty())
        assertTrue(spec.extras.isEmpty())
    }

    @Test
    fun rejectsBlankAction() {
        try {
            parse("""{"action": "   "}""")
            fail("blank action must be rejected")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("action"))
        }
    }

    @Test
    fun buildIntentSetsDataAndTypeTogether() {
        // The old launcher's recorded gotcha: setType clears the data URI.
        // A spec carrying both must end up with BOTH on the intent.
        val intent = parse(
            """{"action": "android.intent.action.VIEW", "data": "muse-e2e://x", "type": "text/plain"}""",
        ).buildIntent()
        assertEquals("muse-e2e://x", intent.data.toString())
        assertEquals("text/plain", intent.type)
    }

    @Test
    fun buildIntentDataOnlyKeepsTypeNull() {
        val intent = parse("""{"action": "android.intent.action.VIEW", "data": "https://example.com"}""").buildIntent()
        assertEquals("https://example.com", intent.data.toString())
        assertNull(intent.type)
    }

    @Test
    fun buildIntentAlwaysAddsNewTaskAndOrsSpecFlags() {
        val intent = parse(
            """{"action": "a", "flags": ["FLAG_ACTIVITY_CLEAR_TOP", 268435456]}""",
        ).buildIntent()
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
    }

    @Test
    fun rejectsUnknownFlagNames() {
        try {
            parse("""{"action": "a", "flags": ["FLAG_NOT_A_REAL_FLAG"]}""").buildIntent()
            fail("unknown flag name must be rejected")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("unknown flag name"))
        }
    }

    @Test
    fun buildIntentExpandsComponentShorthand() {
        val intent = parse(
            """{"action": "a", "component": "com.connor.muse_launcher/.MainActivity"}""",
        ).buildIntent()
        assertEquals("com.connor.muse_launcher", intent.component!!.packageName)
        assertEquals("com.connor.muse_launcher.MainActivity", intent.component!!.className)
    }

    @Test
    fun buildIntentAcceptsFullyQualifiedComponent() {
        val intent = parse(
            """{"action": "a", "component": "com.other.pkg/com.other.pkg.TheClass"}""",
        ).buildIntent()
        assertEquals("com.other.pkg.TheClass", intent.component!!.className)
    }

    @Test
    fun rejectsMalformedComponent() {
        try {
            parse("""{"action": "a", "component": "just-a-package"}""").buildIntent()
            fail("component without a class must be rejected")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("package/class"))
        }
    }

    @Test
    fun buildIntentPutsTypedExtrasWithExactJavaTypes() {
        val intent = parse(
            """
            {"action": "a", "extras": {
                "s": {"t": "s", "v": "text"},
                "i": {"t": "i", "v": 7},
                "f": {"t": "f", "v": 1.5},
                "b": {"t": "b", "v": true},
                "sa": {"t": "sa", "v": ["a", "b"]},
                "ia": {"t": "ia", "v": [1, 2]}
            }}
            """.trimIndent(),
        ).buildIntent()
        assertEquals("text", intent.getStringExtra("s"))
        assertEquals(7, intent.getIntExtra("i", 0))
        assertEquals(1.5, intent.getDoubleExtra("f", 0.0), 0.0)
        assertEquals(true, intent.getBooleanExtra("b", false))
        assertTrue(intent.getStringArrayExtra("sa")!!.contentEquals(arrayOf("a", "b")))
        assertTrue(intent.getIntArrayExtra("ia")!!.contentEquals(intArrayOf(1, 2)))
    }

    @Test
    fun buildIntentInfersPlainExtrasLikeTheOldBackend() {
        val intent = parse(
            """
            {"action": "a", "extras": {
                "s": "inferred string",
                "b": false,
                "i": 3,
                "f": 2.25,
                "sa": ["x", "y"],
                "ia": [4, 5]
            }}
            """.trimIndent(),
        ).buildIntent()
        assertEquals("inferred string", intent.getStringExtra("s"))
        assertEquals(false, intent.getBooleanExtra("b", true))
        assertEquals(3, intent.getIntExtra("i", 0))
        assertEquals(2.25, intent.getDoubleExtra("f", 0.0), 0.0)
        assertTrue(intent.getStringArrayExtra("sa")!!.contentEquals(arrayOf("x", "y")))
        assertTrue(intent.getIntArrayExtra("ia")!!.contentEquals(intArrayOf(4, 5)))
    }

    @Test
    fun rejectsUnknownExtraTagAndHeterogeneousArrays() {
        for (bad in listOf(
            """{"action": "a", "extras": {"x": {"t": "z", "v": 1}}}""",
            """{"action": "a", "extras": {"x": {"t": "i", "v": "not-an-int"}}}""",
            """{"action": "a", "extras": {"x": ["a", 1]}}""",
            """{"action": "a", "extras": {"x": {"nested": true}}}""",
        )) {
            try {
                parse(bad)
                fail("must reject: $bad")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun addsCategoriesVerbatim() {
        val intent = parse(
            """{"action": "a", "categories": ["android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"]}""",
        ).buildIntent()
        assertTrue(intent.categories.contains("android.intent.category.DEFAULT"))
        assertTrue(intent.categories.contains("android.intent.category.BROWSABLE"))
    }

    @Test
    fun summaryPrefersDataThenComponentThenPackage() {
        assertEquals("VIEW muse-e2e://x", parse("""{"action": "android.intent.action.VIEW", "data": "muse-e2e://x"}""").summary())
        assertEquals("SETTINGS com.x/.Y", parse("""{"action": "android.settings.SETTINGS", "component": "com.x/.Y"}""").summary())
        assertEquals("VIEW", parse("""{"action": "android.intent.action.VIEW"}""").summary())
    }
}
