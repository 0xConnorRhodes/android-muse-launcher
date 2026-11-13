package com.connor.muse_launcher

import android.bluetooth.BluetoothManager
import android.content.Context
import android.util.Log
import com.chaquo.python.Python
import java.io.File

/**
 * SDK token + pairing window control, called from the Compose screen.
 *
 * The token is typed by Connor at pairing time, validated against the
 * upstream SDK's own shape by the overlay (muselaunch.pairing.save_sdk_token)
 * and stored only in app-private storage. It is never logged and never
 * committed. Pairing itself mirrors muse-gadget-everywhere's PairActivity:
 * open a 10-minute BLE setup window with upstream's SetupController running
 * the crypto over the Kotlin GATT transport.
 */
object PairController {
    private const val TAG = "PairController"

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
            val app = context.applicationContext
            try {
                Startup.ensurePython(app)
                Python.getInstance().getModule("muselaunch.pairing")
                    .callAttr("save_sdk_token", app.filesDir.absolutePath, token)
                onDone(null)
            } catch (e: Exception) {
                onDone(e.message ?: e.javaClass.simpleName)
            }
        }, "save-token").start()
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
