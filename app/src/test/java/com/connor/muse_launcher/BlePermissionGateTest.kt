package com.connor.muse_launcher

import android.Manifest
import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Pair must request Nearby devices and must not open GATT until both
 * runtime grants are held. The checklist uses the same check.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BlePermissionGateTest {
    @Test
    fun missingConnectDoesNotOpenGatt() {
        assertEquals(
            PairController.PairTap.RequestNearby,
            PairController.pairTap(connectGranted = false, advertiseGranted = true),
        )
    }

    @Test
    fun missingAdvertiseDoesNotOpenGatt() {
        assertEquals(
            PairController.PairTap.RequestNearby,
            PairController.pairTap(connectGranted = true, advertiseGranted = false),
        )
    }

    @Test
    fun neitherGrantDoesNotOpenGatt() {
        assertEquals(
            PairController.PairTap.RequestNearby,
            PairController.pairTap(connectGranted = false, advertiseGranted = false),
        )
    }

    @Test
    fun bothGrantsOpenPairing() {
        assertEquals(
            PairController.PairTap.OpenPairing,
            PairController.pairTap(connectGranted = true, advertiseGranted = true),
        )
    }

    @Test
    fun checklistFollowsCheckSelfPermissionForEachPermission() {
        val app = RuntimeEnvironment.getApplication() as Application
        val denied = Startup.bleGrants(app)
        assertFalse(denied.connect)
        assertFalse(denied.advertise)
        assertEquals(
            PairController.PairTap.RequestNearby,
            PairController.pairTap(denied.connect, denied.advertise),
        )
        assertEquals(
            listOf(
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT,
            ),
            Startup.missingBlePermissions(app),
        )

        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        val connectOnly = Startup.bleGrants(app)
        assertTrue(connectOnly.connect)
        assertFalse(connectOnly.advertise)
        assertEquals(
            PairController.PairTap.RequestNearby,
            PairController.pairTap(connectOnly.connect, connectOnly.advertise),
        )

        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_ADVERTISE)
        val both = Startup.bleGrants(app)
        assertTrue(both.connect)
        assertTrue(both.advertise)
        assertEquals(
            PairController.PairTap.OpenPairing,
            PairController.pairTap(both.connect, both.advertise),
        )
        assertTrue(Startup.missingBlePermissions(app).isEmpty())
    }
}
