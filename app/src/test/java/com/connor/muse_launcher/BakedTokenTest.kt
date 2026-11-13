package com.connor.muse_launcher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A saved token wins; the build-time token is only adopted when none is saved. */
@RunWith(RobolectricTestRunner::class)
class BakedTokenTest {
    @Test
    fun adoptsOnlyWhenNothingIsSaved() {
        assertTrue(PairController.shouldAdoptBakedToken(false, "mgst_example"))
    }

    @Test
    fun savedTokenWinsOverTheBakedOne() {
        assertFalse(PairController.shouldAdoptBakedToken(true, "mgst_example"))
        assertFalse(PairController.shouldAdoptBakedToken(true, ""))
    }

    @Test
    fun blankAndTheUnitTestFakeAreNotAdopted() {
        assertFalse(PairController.shouldAdoptBakedToken(false, ""))
        assertFalse(PairController.shouldAdoptBakedToken(false, "   "))
        assertFalse(PairController.shouldAdoptBakedToken(false, PairController.FAKE_SECRET))
    }
}
