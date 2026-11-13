package com.connor.muse_launcher

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Status screen: gadget session state, the grants checklist, the SDK token
 * + pair controls, and the last navigate command. Everything else about
 * this app lives in the foreground service.
 */
class MainActivity : ComponentActivity() {
    private var pairStatus by mutableStateOf("Idle")
    private var pairingActive by mutableStateOf(false)
    private var tokenSaved by mutableStateOf(false)
    private var gadgetPaired by mutableStateOf(false)
    private var grants by mutableStateOf(GrantState())

    /** Set only by the Pair button, so the checklist's Grant does not start pairing. */
    private var startPairingAfterGrant = false

    private val nearbyPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        grants = readGrants()
        val proceed = startPairingAfterGrant
        startPairingAfterGrant = false
        if (!proceed) return@registerForActivityResult
        // The callback map is not the source of truth; re-read the grants.
        val ble = Startup.bleGrants(this)
        if (PairController.pairTap(ble.connect, ble.advertise) == PairController.PairTap.OpenPairing) {
            beginPairing()
        } else {
            pairingActive = false
            pairStatus = "Nearby devices permission was not granted"
        }
    }

    data class GrantState(
        val nearby: Boolean = false,
        val overlay: Boolean = false,
        val fullScreen: Boolean = false,
        val battery: Boolean = false,
        val notifications: Boolean = false,
    ) {
        val allGranted: Boolean
            get() = nearby && overlay && fullScreen && battery && notifications
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Notifier.ensureChannels(this)
        gadgetPaired = PairController.isPaired(this)
        askForMissingNotificationPermission()
        handleLaunchIntent(intent)
        setContent { MaterialTheme { StatusScreen() } }
        PairController.adoptBakedTokenIfUnset(this) {
            runOnUiThread { refreshPairingFacts() }
        }
        lifecycleScope.launch {
            // Cheap poll: grants change in system Settings (this activity is
            // then paused), and pairing changes under the pairing thread.
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    val fresh = readGrants()
                    // Data-class equality: don't recompose every second.
                    if (fresh != grants) grants = fresh
                    delay(1000)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLaunchIntent(intent)
    }

    /** Debug/testing entry (explicit adb intent, same trust boundary as
     *  the Muse command path): run one navigate command through the exact
     *  production launch path. Used by the e2e scenario to verify the
     *  fallback flow without a real Muse account. */
    private fun handleLaunchIntent(intent: Intent?) {
        val destination = intent?.getStringExtra("debug_navigate") ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            NavLauncher.navigate(this@MainActivity, destination)
        }
    }

    override fun onResume() {
        super.onResume()
        gadgetPaired = PairController.isPaired(this)
        refreshPairingFacts()
        grants = readGrants()
    }

    private fun refreshPairingFacts() {
        lifecycleScope.launch(Dispatchers.IO) {
            tokenSaved = PairController.hasToken(this@MainActivity)
            val name = PairController.bleName(this@MainActivity)
            name?.let { GadgetState.bleName.value = it }
        }
    }

    private fun readGrants(): GrantState {
        val pm = getSystemService(PowerManager::class.java)
        val nm = getSystemService(android.app.NotificationManager::class.java)
        val channel = nm?.getNotificationChannel(Notifier.CHANNEL_NAV)
        val ble = Startup.bleGrants(this)
        return GrantState(
            nearby = PairController.pairTap(ble.connect, ble.advertise) ==
                PairController.PairTap.OpenPairing,
            overlay = Settings.canDrawOverlays(this),
            fullScreen = Build.VERSION.SDK_INT < 34 ||
                nm?.canUseFullScreenIntent() == true,
            battery = pm?.isIgnoringBatteryOptimizations(packageName) == true,
            notifications = Startup.missingNotificationPermissions(this).isEmpty(),
        )
    }

    private fun askForMissingNotificationPermission() {
        val missing = Startup.missingNotificationPermissions(this)
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1)
        }
    }

    /**
     * Fire the system Nearby-devices prompt for whatever of
     * BLUETOOTH_CONNECT and BLUETOOTH_ADVERTISE is still denied.
     * [pairAfter] continues into the GATT window only when the result
     * comes back granted.
     */
    private fun requestNearby(pairAfter: Boolean) {
        val missing = Startup.missingBlePermissions(this)
        if (missing.isEmpty()) {
            if (pairAfter) beginPairing()
            return
        }
        startPairingAfterGrant = pairAfter
        if (pairAfter) {
            pairingActive = true
            pairStatus = "Requesting Nearby devices permission…"
        }
        nearbyPermissionLauncher.launch(missing.toTypedArray())
    }

    private fun beginPairing() {
        pairingActive = true
        pairStatus = "Opening pairing window…"
        PairController.startPairing(
            this,
            onStatus = { s -> runOnUiThread { pairStatus = s } },
            onDone = { ok ->
                runOnUiThread {
                    pairingActive = false
                    refreshPairingFacts()
                    if (ok) GadgetService.start(this)
                }
            },
        )
    }

    @Composable
    private fun StatusScreen() {
        val serviceState by GadgetState.service.collectAsState()
        val sessionState by GadgetState.session.collectAsState()
        val bleName by GadgetState.bleName.collectAsState()
        val lastCommand by GadgetState.lastCommand.collectAsState()
        val g = grants
        val paired = gadgetPaired

        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Muse Launcher", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.weight(1f))
                SuggestionChip(onClick = {}, label = { Text(sessionLabel(serviceState, sessionState)) })
            }
            if (bleName != null) {
                Text("Gadget identity: $bleName", style = MaterialTheme.typography.bodySmall)
            }

            Card {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Session", style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            paired -> "Paired as a Muse Gadget. The service holds the session; Muse can invoke navigate."
                            tokenSaved -> "Not paired. Sign in below with the code Muse sends you. Bluetooth Pair is the other path."
                            else -> "Not paired. The SDK token is still saving. Sign in is below; Bluetooth Pair is the other path."
                        }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (serviceState == "running" || serviceState == "starting") {
                            OutlinedButton(onClick = { GadgetService.stop(this@MainActivity) }) { Text("Stop service") }
                        } else {
                            Button(onClick = { GadgetService.start(this@MainActivity) }) { Text("Start service") }
                        }
                        if (paired) {
                            OutlinedButton(onClick = {
                                PairController.unpair(this@MainActivity) {
                                    runOnUiThread {
                                        gadgetPaired = PairController.isPaired(this@MainActivity)
                                        refreshPairingFacts()
                                    }
                                }
                            }) { Text("Unpair") }
                        }
                    }
                }
            }

            Card {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Grants", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (g.allGranted) "All grants in place."
                        else "The gadget session and the navigation launch need each of these.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    GrantRow(
                        label = "Nearby devices (Bluetooth)",
                        done = g.nearby,
                        actionLabel = if (g.nearby) null else "Grant",
                        onAction = { requestNearby(pairAfter = false) },
                    )
                    GrantRow(
                        label = "Draw over other apps",
                        done = g.overlay,
                        actionLabel = if (g.overlay) null else "Open Settings",
                        onAction = { Notifier.openOverlaySettings(this@MainActivity) },
                    )
                    GrantRow(
                        label = "Full-screen navigation notifications",
                        done = g.fullScreen,
                        actionLabel = if (g.fullScreen) null else "Open Settings",
                        onAction = { Notifier.openFullScreenSettings(this@MainActivity) },
                    )
                    GrantRow(
                        label = "Battery: Unrestricted",
                        done = g.battery,
                        actionLabel = if (g.battery) null else "Open Settings",
                        onAction = { Notifier.openBatterySettings(this@MainActivity) },
                    )
                    GrantRow(
                        label = "Notifications",
                        done = g.notifications,
                        actionLabel = if (g.notifications) null else "Grant",
                        onAction = { askForMissingNotificationPermission() },
                    )
                }
            }

            if (!paired) {
                SignInCard(onPaired = {
                    gadgetPaired = true
                    GadgetService.restart(this@MainActivity)
                })
            }

            Card {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Pair with Bluetooth", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (tokenSaved) {
                            "SDK token configured. It is stored in this app's private storage. " +
                                "Paste a different token below only to replace it."
                        } else {
                            "Paste the SDK token for THIS device from gadgets.muse.ai (Developer > Devices > SDK token). " +
                                "It is stored in this app's private storage only."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    var token by remember { mutableStateOf("") }
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("SDK token") },
                        singleLine = true,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                pairingActive = true
                                PairController.saveToken(this@MainActivity, token) { err ->
                                    runOnUiThread {
                                        pairingActive = false
                                        pairStatus = if (err == null) "SDK token saved" else "Invalid token: $err"
                                        refreshPairingFacts()
                                    }
                                }
                            },
                            enabled = !pairingActive && token.isNotBlank(),
                        ) { Text("Save token") }
                    }
                    HorizontalDivider()
                    Text(
                        "Optional. Same-phone Bluetooth scans often find nothing. Sign in above does not use Bluetooth. " +
                            "To try this path, tap Pair and open the Muse app: Settings > Devices > Developer mode > Add Device.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(
                        onClick = { requestNearby(pairAfter = true) },
                        enabled = !pairingActive && tokenSaved,
                    ) { Text("Pair (opens 10 min window)") }
                    Text(pairStatus, style = MaterialTheme.typography.bodySmall)
                }
            }

            Card {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Last command", style = MaterialTheme.typography.titleMedium)
                    val cmd = lastCommand
                    if (cmd == null) {
                        Text("None yet. Muse invokes navigate on this gadget.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("Destination: ${cmd.destination}")
                        Text("Maps query: ${cmd.query}")
                        Text(
                            "Result: ${cmd.status.name.lowercase()}${if (cmd.reason != null) " (${cmd.reason})" else ""}" +
                                ", locked=${cmd.locked}"
                        )
                        Text(
                            DateFormat.getDateTimeInstance().format(Date(cmd.atMs)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            Text(
                "One command only: navigate. No shell, file or generic commands are exposed to Muse.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    @Composable
    private fun SignInCard(onPaired: () -> Unit) {
        var contact by remember { mutableStateOf("") }
        var code by remember { mutableStateOf("") }
        var secondCode by remember { mutableStateOf("") }
        var step by remember { mutableStateOf("contact") }
        var methods by remember { mutableStateOf(listOf<String>()) }
        var status by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }

        fun clearSecrets() {
            contact = ""
            code = ""
            secondCode = ""
            methods = emptyList()
        }

        Card {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Sign in", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Muse emails or texts a code. The address and the code stay in memory only. " +
                        "Nothing is written except the device token this app mints.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (step == "contact") {
                    OutlinedTextField(
                        value = contact,
                        onValueChange = { contact = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Email or phone") },
                        singleLine = true,
                    )
                    Button(
                        onClick = {
                            busy = true
                            status = ""
                            HatchLogin.sendCode(this@MainActivity, contact) { error ->
                                runOnUiThread {
                                    busy = false
                                    if (error == null) step = "code" else status = error
                                }
                            }
                        },
                        enabled = !busy && contact.isNotBlank(),
                    ) { Text("Send code") }
                }
                if (step == "code" || step == "two_factor") {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Code") },
                        singleLine = true,
                    )
                    Button(
                        onClick = {
                            busy = true
                            status = ""
                            HatchLogin.submitCode(this@MainActivity, code) { next, names, error ->
                                runOnUiThread {
                                    busy = false
                                    when {
                                        error != null -> status = error
                                        next == "two_factor" -> {
                                            methods = names
                                            step = "two_factor"
                                            status = ""
                                        }
                                        next == "paired" -> {
                                            clearSecrets()
                                            onPaired()
                                        }
                                        else -> status = next.ifBlank { "sign-in returned no step" }
                                    }
                                }
                            }
                        },
                        enabled = !busy && code.isNotBlank() && step == "code",
                    ) { Text("Sign in") }
                }
                if (step == "two_factor") {
                    Text("A second code is required. Choose how Muse should send it.", style = MaterialTheme.typography.bodySmall)
                    methods.forEachIndexed { index, label ->
                        OutlinedButton(
                            onClick = {
                                busy = true
                                status = ""
                                HatchLogin.sendTwoFactor(this@MainActivity, index) { error ->
                                    runOnUiThread {
                                        busy = false
                                        if (error == null) step = "second_code" else status = error
                                    }
                                }
                            },
                            enabled = !busy,
                        ) { Text(label) }
                    }
                }
                if (step == "second_code") {
                    OutlinedTextField(
                        value = secondCode,
                        onValueChange = { secondCode = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Second code") },
                        singleLine = true,
                    )
                    Button(
                        onClick = {
                            busy = true
                            status = ""
                            HatchLogin.finishTwoFactor(this@MainActivity, secondCode) { next, _, error ->
                                runOnUiThread {
                                    busy = false
                                    when {
                                        error != null -> status = error
                                        next == "paired" -> {
                                            clearSecrets()
                                            onPaired()
                                        }
                                        else -> status = next.ifBlank { "sign-in returned no step" }
                                    }
                                }
                            }
                        },
                        enabled = !busy && secondCode.isNotBlank(),
                    ) { Text("Confirm code") }
                }
                if (status.isNotEmpty()) {
                    Text(status, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    private fun sessionLabel(serviceState: String, sessionState: String?): String = when {
        sessionState != null -> sessionState
        serviceState == "running" || serviceState == "starting" -> "starting"
        else -> serviceState
    }

    @Composable
    private fun GrantRow(label: String, done: Boolean, actionLabel: String?, onAction: () -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (done) "✓" else "·", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(8.dp))
            Text(label, modifier = Modifier.weight(1f))
            if (actionLabel != null) {
                Button(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}
