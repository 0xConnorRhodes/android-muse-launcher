package com.connor.muse_launcher

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.chaquo.python.Python
import java.lang.ref.WeakReference

/**
 * One in-process gadget runtime with observable connection state and a
 * graceful stop. The blocking Python service main() (the vendored SDK's
 * cloud session) runs on a dedicated thread; Android-side work goes through
 * [GadgetBridge].
 *
 * Foreground service type is specialUse (see the manifest comment): the
 * persistent Muse cloud session matches no platform category.
 * dataSync is specifically excluded, Android 15 caps dataSync foreground
 * services at 6h/24h and forbids starting them from BOOT_COMPLETED, both
 * fatal for a gadget that must hold its session all day and restart at
 * boot. remoteMessaging describes user-to-user messaging apps;
 * connectedDevice is scoped to companion/comms device profiles. specialUse
 * is the platform's documented bucket for a long-lived custom session, and
 * this app is sideloaded, so there is no Play policy review to satisfy.
 */
class GadgetService : Service() {
    companion object {
        private const val TAG = "GadgetService"
        private const val CHANNEL = "session"
        private const val NOTIFICATION_ID = Notifier.SESSION_NOTIFICATION_ID

        /** e2e debug seam extras (see [handleDebugCommand]). */
        const val DEBUG_COMMAND = "debug_command"
        const val DEBUG_PARAMS = "debug_params"

        private var instance = WeakReference<GadgetService>(null)
        @Volatile private var runner: Thread? = null
        @Volatile var lastState = "stopped"
            private set

        fun start(context: Context): Boolean = try {
            val intent = Intent(context, GadgetService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
            true
        } catch (_: RuntimeException) {
            Toast.makeText(context, "Could not start the gadget service", Toast.LENGTH_LONG).show()
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GadgetService::class.java))
        }

        /**
         * Stop the running session and start a new one once its thread has
         * exited, so a pairing.json written while the unpaired poll was
         * sleeping is picked up immediately.
         */
        fun restart(context: Context) {
            val app = context.applicationContext
            stop(app)
            Thread({
                val deadline = System.currentTimeMillis() + 8_000
                while (runner?.isAlive == true && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(100)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
                Handler(Looper.getMainLooper()).post { start(app) }
            }, "gadget-restart").start()
        }

        /** Python observer pushes its session state through GadgetBridge. */
        fun onSessionState(state: String) {
            instance.get()?.setSession(state)
        }

        fun isPaired(context: Context): Boolean =
            java.io.File(context.filesDir, "musegadget/pairing.json").exists()
    }

    private var bridge: GadgetBridge? = null
    /** Kotlin service lifecycle: stopped/starting/running/error. */
    private var state = "stopped"
    /** Python observer's session state; drives the notification + chip. */
    @Volatile private var sessionState: String? = null
    @Volatile private var destroyed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = WeakReference(this)
        setState("starting")
        Notifier.ensureChannels(this)
        foreground()
        if (!destroyed && runner?.isAlive != true) bridge = GadgetBridge(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (destroyed) return START_NOT_STICKY
        handleDebugCommand(intent)
        if (bridge == null) {
            setState("stopping")
            Handler(Looper.getMainLooper()).postDelayed({
                if (!destroyed) {
                    if (runner?.isAlive == true) onStartCommand(intent, flags, startId)
                    else {
                        bridge = GadgetBridge(this)
                        onStartCommand(intent, flags, startId)
                    }
                }
            }, 250)
            return START_STICKY
        }
        if (runner?.isAlive != true) {
            runner = Thread({ runLoop(startId) }, "musegadget").apply { start() }
            setState("running")
        } else if (GadgetBridge.current !== bridge) {
            setState("stopping")
            stopSelf(startId)
        }
        return START_STICKY
    }

    /**
     * Debug seam for e2e: `am start-foreground-service -n <pkg>/.GadgetService
     * --es debug_command <cmd> --es debug_params '<json>'` dispatches through
     * the SAME [GadgetCommands.invoke] the Muse session drives (one trust
     * boundary), but from the service with no activity of this app in front
     *, which is exactly how the gadget session runs it. The MainActivity
     * debug intent runs the same dispatcher while an activity is up, which
     * is NOT a background start; scenarios asserting the direct-launch path
     * (the overlay exemption under real background conditions) must fire
     * through the service instead. The result JSON (contract + raw reason)
     * lands in logcat under this tag.
     */
    private fun handleDebugCommand(intent: Intent?) {
        val command = intent?.getStringExtra(DEBUG_COMMAND) ?: return
        val params = intent.getStringExtra(DEBUG_PARAMS) ?: "{}"
        Thread({
            val result = GadgetCommands.invoke(this, command, params)
            Log.i(TAG, "debug command dispatched: $result")
        }, "gadget-debug").start()
    }

    private fun runLoop(startId: Int) {
        try {
            Startup.ensurePython(applicationContext)
            if (destroyed) return
            val py = Python.getInstance()
            val displayIdentity = py.getModule("muselaunch.pairing")
                .callAttr("get_ble_name", filesDir.absolutePath)
                .toString()
            Handler(Looper.getMainLooper()).post { bridge?.setBleName(displayIdentity) }
            val module = py.getModule("muselaunch.service")
            module.callAttr("prepare_start")
            if (destroyed) {
                module.callAttr("stop")
                return
            }
            module.callAttr(
                "main",
                filesDir.absolutePath,
                cacheDir.absolutePath,
                "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                bridge,
            )
        } catch (e: Exception) {
            // Do not assign `state` here. setState() no-ops when the field
            // already equals the new value, so a background write of "error"
            // would drop the main-thread publish and leave the UI on
            // "running". Messages can embed command parameters (and, if a
            // token were ever interpolated, the token): log the class and
            // the stack frames, never the message text.
            Log.e(TAG, "Runtime stopped: ${e.javaClass.simpleName}")
            if (BuildConfig.DEBUG) Log.e(TAG, "python frames:\n${debugFrames(e)}")
            Notifier.postError(this, "Gadget session stopped: ${e.javaClass.simpleName}")
            Handler(Looper.getMainLooper()).post {
                // A dead runtime must not keep a stale observer word
                // ("unpaired", "connected") masking the lifecycle error.
                sessionState = null
                GadgetState.session.value = null
                setState("error")
            }
        } finally {
            stopSelf(startId)
        }
    }

    /** Stack locations only. Exception messages can carry command
     *  parameters, so they stay out of logcat even on debug builds. */
    private fun debugFrames(error: Throwable): String =
        error.stackTraceToString().lineSequence()
            .map { it.trimStart() }
            .filter { it.startsWith("at ") || it.startsWith("File \"") }
            .joinToString("\n")
            .take(2000)

    private fun setState(value: String) {
        if (state == value || destroyed) return
        state = value
        lastState = value
        GadgetState.service.value = value
        foreground()
    }

    private fun setSession(value: String) {
        if (destroyed || sessionState == value) return
        sessionState = value
        GadgetState.session.value = value
        foreground()
    }

    /** The notification shows the session state when Python has one,
     *  else the Kotlin service lifecycle. */
    private fun notificationState(): String = sessionState ?: state

    private fun foreground() {
        if (destroyed) return
        try {
            startForeground(NOTIFICATION_ID, Notifier.sessionNotification(this, notificationState()))
        } catch (_: RuntimeException) {
            destroyed = true
            Toast.makeText(this, "Could not start the gadget service", Toast.LENGTH_LONG).show()
            stopSelf()
        }
    }

    override fun onDestroy() {
        destroyed = true
        if (state != "error") lastState = "stopped"
        GadgetState.service.value = "stopped"
        // Clear the python session state too: the chip must show stopped,
        // not a stale "unpaired"/"connected" from a dead session.
        GadgetState.session.value = null
        try {
            if (bridge != null && Python.isStarted()) {
                Python.getInstance().getModule("muselaunch.service").callAttr("stop")
            }
        } catch (_: Exception) {
        }
        bridge?.close()
        bridge = null
        if (instance.get() === this) instance.clear()
        super.onDestroy()
    }
}
