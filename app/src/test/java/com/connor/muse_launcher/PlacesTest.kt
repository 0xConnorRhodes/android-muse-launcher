package com.connor.muse_launcher

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Muse Launcher's own places map: seeding, case-insensitive set/delete,
 *  resolution precedence, persistence across store instances. */
@RunWith(RobolectricTestRunner::class)
class PlacesTest {
    private fun newStore(): Pair<Places, File> {
        val dir = Files.createTempDirectory("places-test").toFile()
        val file = File(dir, Places.FILE_NAME)
        return Places(file) to file
    }

    @Test
    fun freshStoreIsSeededWithHomeWorkChurch() {
        val (store, _) = newStore()
        assertEquals(listOf("church", "home", "work"), store.list().map { it.name.lowercase() })
        assertEquals("1600 Amphitheatre Pkwy, Mountain View, CA 94043", store.resolve("home"))
        assertEquals("1 Infinite Loop, Cupertino, CA 95014", store.resolve("WORK"))
        assertEquals("350 5th Ave, New York, NY 10118", store.resolve(" Church "))
    }

    @Test
    fun setAddsAndOverwritesCaseInsensitively() {
        val (store, _) = newStore()
        store.set("gym", "1 Market St, San Francisco, CA 94105")
        assertEquals("1 Market St, San Francisco, CA 94105", store.resolve("GYM"))
        store.set("Gym", "410 Terry Ave N, Seattle, WA 98109")
        assertEquals("410 Terry Ave N, Seattle, WA 98109", store.resolve(" gym "))
        // One gym row only, the first spelling is kept as display name.
        assertEquals(1, store.list().count { it.name.equals("gym", ignoreCase = true) })
        assertEquals(4, store.list().size)
    }

    @Test
    fun setTrimsAndValidates() {
        val (store, _) = newStore()
        val p = store.set("  pool  ", "  1 Ferry Building, San Francisco, CA 94111  ")
        assertEquals("pool", p.name)
        assertEquals("1 Ferry Building, San Francisco, CA 94111", p.query)
        try {
            store.set("   ", "q"); fail("blank name must be rejected")
        } catch (e: IllegalArgumentException) { /* expected */ }
        try {
            store.set("x", "  "); fail("blank query must be rejected")
        } catch (e: IllegalArgumentException) { /* expected */ }
        try {
            store.set("x".repeat(Places.MAX_NAME_LEN + 1), "q"); fail("oversized name must be rejected")
        } catch (e: IllegalArgumentException) { /* expected */ }
    }

    @Test
    fun deleteRemovesAndReports() {
        val (store, _) = newStore()
        store.set("gym", "1 Market St")
        assertTrue(store.delete(" GYM "))
        assertNull(store.resolve("gym"))
        assertFalse(store.delete("gym"))
        // Seeds delete like anything else.
        assertTrue(store.delete("home"))
        assertNull(store.resolve("home"))
    }

    @Test
    fun listIsSortedCaseInsensitively() {
        val (store, _) = newStore()
        store.set("Zoo", "z")
        store.set("apple", "a")
        assertEquals(listOf("apple", "church", "home", "work", "Zoo"), store.list().map { it.name })
    }

    @Test
    fun persistsAcrossInstances() {
        val (store, file) = newStore()
        store.set("gym", "1 Market St")
        store.delete("work")
        val reopened = Places(file)
        assertEquals("1 Market St", reopened.resolve("gym"))
        assertNull(reopened.resolve("work"))
        assertEquals("1600 Amphitheatre Pkwy, Mountain View, CA 94043", reopened.resolve("home"))
    }

    @Test
    fun unreadableStoreFallsBackToSeed() {
        val dir = Files.createTempDirectory("places-test").toFile()
        val file = File(dir, Places.FILE_NAME)
        file.writeText("{not json at all")
        val store = Places(file)
        assertEquals("1600 Amphitheatre Pkwy, Mountain View, CA 94043", store.resolve("home"))
    }
}
