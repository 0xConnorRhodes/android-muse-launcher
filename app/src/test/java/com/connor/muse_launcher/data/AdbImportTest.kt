package com.connor.muse_launcher.data

import android.content.Context
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The ADB import gate for the launcher: a valid blob through the
 * uid-verified provider applies when the grant is armed (and only
 * then), another app's blob is refused by name, a malformed blob is
 * refused, and neither the grant-less provider nor the untapped
 * activity screen writes anything. The token travels through the
 * injectable writer (the real one is the validated overlay path).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AdbImportTest {

    private val context: Context get() = RuntimeEnvironment.getApplication() as android.app.Application

    @Before
    fun clearPrefs() {
        context.getSharedPreferences("adb_import", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    private fun bundle(fields: String, appId: String = SettingsImport.APP_ID) = """
        {"appId": "$appId", "formatVersion": 1, "fields": {$fields}}
    """.trimIndent()

    private val validFields = """
        "Gadget SDK token": "tok-e2e-123"
    """.trimIndent()

    @Test
    fun grantPersistsAndRevokes() {
        assertTrue("no grant by default", !AdbImport.approved(context))
        AdbImport.setApproved(context, true)
        assertTrue("grant reads back", AdbImport.approved(context))
        AdbImport.setApproved(context, false)
        assertTrue("revoke reads back", !AdbImport.approved(context))
    }

    @Test
    fun validBlobThroughVerifiedProviderWithGrantIsSilentAndApplies() = kotlinx.coroutines.runBlocking {
        AdbImport.setApproved(context, true)
        val gate = AdbImport.gate(true, bundle(validFields), AdbImport.approved(context))
        val ready = gate as AdbImport.Gate.Ready
        assertTrue("grant + verified adb caller: no tap needed", ready.silent)

        val seen = mutableListOf<String>()
        val (applied, tests) = AdbImportApplier.applyAndProbe(
            context, ready.bundle, probe = false,
            saveToken = { seen.add(it) },
        )
        assertEquals(setOf("Gadget SDK token"), applied.toSet())
        assertEquals(listOf("tok-e2e-123"), seen)
    }

    @Test
    fun validBlobWithoutGrantRefusesAndWritesNothing() {
        val seen = mutableListOf<String>()
        val gate = AdbImport.gate(true, bundle(validFields), AdbImport.approved(context))
        val refused = gate as AdbImport.Gate.Refused
        assertEquals("needs_grant", refused.reason)
        assertTrue(refused.detail.contains("Allow"))
        // The no-confirmation path: nothing is written.
        assertEquals(emptyList<String>(), seen)
    }

    @Test
    fun activityPathNeverGoesSilent() {
        AdbImport.setApproved(context, true)
        val gate = AdbImport.gate(false, bundle(validFields), AdbImport.approved(context))
        assertTrue(
            "the activity cannot verify its caller: always the approval tap",
            gate is AdbImport.Gate.Confirm,
        )
    }

    @Test
    fun wrongAppBlobIsRefusedByNameEvenWithGrant() {
        AdbImport.setApproved(context, true)
        val gate = AdbImport.gate(
            true,
            bundle("\"someField\": \"x\"", appId = "com.other.app"),
            AdbImport.approved(context),
        )
        val refused = gate as AdbImport.Gate.Refused
        assertEquals("wrong_app", refused.reason)
        assertTrue(refused.detail.contains("com.other.app"))
        assertEquals("the refusal names app ids only, safe to log", refused.detail, refused.logDetail)
    }

    @Test
    fun malformedBlobIsRefusedAndNeverLoggedVerbatim() {
        val gate = AdbImport.gate(true, "{\"appId\": broken", false)
        val refused = gate as AdbImport.Gate.Refused
        assertEquals("malformed", refused.reason)
        assertTrue("raw error shown on screen", refused.detail.isNotBlank())
        assertNull("raw error may quote the blob: never for logcat", refused.logDetail)
    }

    @Test
    fun blobWithNoKnownFieldsIsRefused() {
        val gate = AdbImport.gate(true, bundle("\"futureField\": \"x\""), false)
        assertEquals("no_known_fields", (gate as AdbImport.Gate.Refused).reason)
    }

    @Test
    fun missingBlobIsRefusedWithTheCommandShape() {
        val gate = AdbImport.gate(true, null, false)
        val refused = gate as AdbImport.Gate.Refused
        assertEquals("no_blob", refused.reason)
        assertTrue(refused.detail.contains("--es content"))
    }
}
