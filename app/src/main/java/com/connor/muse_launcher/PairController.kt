package com.connor.muse_launcher

import android.bluetooth.BluetoothManager
import android.content.Context
import android.util.Log
import com.chaquo.python.Python
import java.io.File

/**
 * SDK token + pairing window control, called from the Compose screen.
 *
 * A fresh install with no saved token adopts BuildConfig.BAKED_TOKEN through
 * the same save path as a paste. A token already in app-private storage
 * wins, so a manual override survives. The value is validated against the
 * upstream SDK's own shape by muselaunch.pairing.save_sdk_token. It is
 * never logged. Pairing itself mirrors muse-gadget-everywhere's
 * PairActivity: open a 10-minute BLE setup window with upstream's
 * SetupController running the crypto over the Kotlin GATT transport.
 */
object PairController {
    private const val TAG = "PairController"
    /** Placeholder the old secrets loader uses when no age key is present. */
    internal const val FAKE_SECRET = "test-secret-unavailable"

    /**
     * True only when nothing is saved yet and the build supplied a real
     * token. A saved token, a blank field, and the unit-test fake all skip
     * the write so a manual override is never replaced.
     */
    internal fun shouldAdoptBakedToken(alreadySaved: Boolean, baked: String): Boolean =
        !alreadySaved && baked.isNotBlank() && baked != FAKE_SECRET

    /** What a Pair tap does with the current Nearby-devices grants. */
    internal enum class PairTap { RequestNearby, OpenPairing }

    /**
     * Open the GATT server only when both runtime grants are already held.
     * Either miss means request the system prompt and do not touch BLE.
     */
    internal fun pairTap(connectGranted: Boolean, advertiseGranted: Boolean): PairTap =
        if (connectGranted && advertiseGranted) PairTap.OpenPairing else PairTap.RequestNearby

    fun pairingFile(context: Context): File = File(context.filesDir, "musegadget/pairing.json")
    fun isPaired(context: Context): Boolean = pairingFile(context).isFile

    /** Non-null when BLE peripheral mode can't work; the text says why. */
    fun peripheralBlocker(context: Context): String? {
        return try {
            val manager = context.getSystemService(BluetoothManager::class.java)
            val adapter = manager?.adapter ?: return "No Bluetooth adapter"
            if (!adapter.isEnabled) return "Bluetooth is off"
            // Null advertiser is the only veto: a single-advertisement
            // chipset still runs our one advertisement fine.
            if (adapter.bluetoothLeAdvertiser == null) return "This device cannot advertise BLE"
            null
        } catch (e: SecurityException) {
            "Bluetooth permission revoked (${e.javaClass.simpleName})"
        }
    }

    /** Save the token via the overlay (validates the upstream shape).
     *  Runs on a worker thread; [onDone] gets null on success, else the
     *  error message. The token value itself is never included in any
     *  callback or log line. */
    fun saveToken(context: Context, token: String, onDone: (String?) -> Unit) {
        Thread({
            try {
                writeToken(context, token)
                onDone(null)
            } catch (e: Exception) {
                onDone(e.message ?: e.javaClass.simpleName)
            }
        }, "save-token").start()
    }

    /**
     * On a fresh install, persist the baked token via [saveToken]'s writer.
     * Does nothing when a token is already saved. [onDone] runs either way
     * and never receives the token.
     */
    fun adoptBakedTokenIfUnset(context: Context, onDone: () -> Unit) {
        val baked = BuildConfig.BAKED_TOKEN
        if (!shouldAdoptBakedToken(alreadySaved = false, baked)) {
            onDone()
            return
        }
        Thread({
            try {
                if (!hasToken(context)) writeToken(context, baked)
            } catch (e: Exception) {
                Log.w(TAG, "baked token was not saved: ${e.javaClass.simpleName}")
            }
            onDone()
        }, "baked-token").start()
    }

    private fun writeToken(context: Context, token: String) {
        val app = context.applicationContext
        Startup.ensurePython(app)
        Python.getInstance().getModule("muselaunch.pairing")
            .callAttr("save_sdk_token", app.filesDir.absolutePath, token)
    }

    fun hasToken(context: Context): Boolean {
        return try {
            Startup.ensurePython(context.applicationContext)
            Python.getInstance().getModule("muselaunch.pairing")
                .callAttr("get_sdk_token", context.filesDir.absolutePath) != null
        } catch (e: Exception) {
            false
        }
    }

    /** Gadget identity name (MuseGadgetXXXXXX); needs the Python runtime. */
    fun bleName(context: Context): String? {
        return try {
            Startup.ensurePython(context.applicationContext)
            Python.getInstance().getModule("muselaunch.pairing")
                .callAttr("get_ble_name", context.filesDir.absolutePath).toString()
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Open the pairing window (blocking, worker thread). [onStatus] gets
     * progress text; [onDone] true when paired. Transport is always shut
     * down, on every exit path.
     */
    fun startPairing(context: Context, onStatus: (String) -> Unit, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        Thread({
            var transport: BleTransport? = null
            try {
                // Hard gate: the UI requests first, and this thread still
                // refuses to open the GATT server if the grant is absent.
                val ble = Startup.bleGrants(app)
                if (pairTap(ble.connect, ble.advertise) != PairTap.OpenPairing) {
                    onStatus("Nearby devices permission is not granted")
                    onDone(false)
                    return@Thread
                }
                Startup.ensurePython(app)
                val py = Python.getInstance()
                val filesDir = app.filesDir.absolutePath
                val module = py.getModule("muselaunch.pairing")
                val savedToken = module.callAttr("get_sdk_token", filesDir)?.toJava(String::class.java)
                    ?: throw IllegalStateException("Save an SDK token first (from gadgets.muse.ai)")
                onStatus("Starting BLE setup…")
                val bleName = module.callAttr("get_ble_name", filesDir).toString()
                val blocker = peripheralBlocker(app)
                if (blocker != null) {
                    onStatus("Cannot pair: $blocker")
                    onDone(false)
                    return@Thread
                }
                transport = BleTransport()
                transport.open(app, bleName)
                if (Thread.currentThread().isInterrupted) {
                    transport.shutdown()
                    return@Thread
                }
                onStatus("Advertising as $bleName, pair from the Muse app (10 min window)")
                val paired = module
                    .callAttr("run_pairing", transport, filesDir, savedToken, 600)
                    .toJava(Boolean::class.java)
                onStatus(if (paired) "Paired" else "Pairing window closed without a pair")
                onDone(paired)
            } catch (e: Exception) {
                Log.w(TAG, "pairing failed: ${e.javaClass.simpleName}")
                onStatus("Pairing failed: ${e.message ?: e.javaClass.simpleName}")
                onDone(false)
            } finally {
                try {
                    transport?.shutdown()
                } catch (_: Exception) {
                }
            }
        }, "pairing").start()
    }

    /** fleett the Muse account binding (identity and token survive). */
    fun unpair(context: Context, onDone: () -> Unit) {
        val app = context.applicationContext
        Thread({
            try {
                Startup.ensurePython(app)
                Python.getInstance().getModule("muselaunch.pairing")
                    .callAttr("reset_pairing", app.filesDir.absolutePath)
            } catch (e: Exception) {
                Log.w(TAG, "unpair failed: ${e.javaClass.simpleName}")
            }
            onDone()
        }, "unpair").start()
    }
}
