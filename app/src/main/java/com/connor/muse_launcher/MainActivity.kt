package com.connor.muse_launcher

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/**
 * Status screen: gadget session state, the grants checklist, sign-in, and
 * the last navigate command. Pairing is the in-app code flow. The gadget
 * session itself lives in the foreground service.
 */
class MainActivity : ComponentActivity() {
    private val signIn: SignInViewModel by viewModels()
    private var tokenSaved by mutableStateOf(false)

    /** A settings bundle opened from outside, waiting on the import
     *  section (see [captureImportIntent]). */
    private var pendingImportUri by mutableStateOf<android.net.Uri?>(null)
    private var gadgetPaired by mutableStateOf(false)
    private var grants by mutableStateOf(GrantState())

    data class GrantState(
        val overlay: Boolean = false,
        val fullScreen: Boolean = false,
        val battery: Boolean = false,
        val notifications: Boolean = false,
    ) {
        val allGranted: Boolean
            get() = overlay && fullScreen && battery && notifications
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SystemBars.applyTheme(window, SystemBars.isDarkTheme(resources.configuration))
        Notifier.ensureChannels(this)
        gadgetPaired = PairController.isPaired(this)
        captureImportIntent(intent)
        askForMissingNotificationPermission()
        // A configuration change recreates this activity with the same
        // intent. Planting again would replace the auth session. The
        // ViewModel and the Python session already survived.
        if (savedInstanceState == null) handleLaunchIntent(intent)
        else reconcileSignIn()
        setContent {
            val darkTheme = isSystemInDarkTheme()
            MaterialTheme(
                colorScheme = if (darkTheme) darkColorScheme() else lightColorScheme(),
            ) { StatusScreen() }
        }
        refreshPairingFacts()
        lifecycleScope.launch {
            // Cheap poll: grants change in system Settings (this activity is
            // then paused).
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
        setIntent(intent)
        captureImportIntent(intent)
        handleLaunchIntent(intent)
    }

    /** A settings bundle opened from outside (the synced settings
     *  folder, any file manager): park it for the sign-in card, which
     *  offers one approval tap, then this clears. */
    private fun captureImportIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { pendingImportUri = it }
        }
    }

    /** Debug/testing entry (explicit adb intent, same trust boundary as
     *  the Muse command path): run one gadget command through the exact
     *  production dispatcher ([GadgetCommands], the same object the
     *  Python bridge calls), or sit on the code step with an in-memory
     *  auth session and no network call.
     *
     *  debug_navigate is the v6 shorthand for the navigate command;
     *  debug_command + debug_params JSON covers every command. */
    private fun handleLaunchIntent(intent: Intent?) {
        val destination = intent?.getStringExtra("debug_navigate")
        if (destination != null) {
            lifecycleScope.launch(Dispatchers.IO) {
                GadgetCommands.invoke(
                    this@MainActivity,
                    "navigate",
                    org.json.JSONObject().put("destination", destination).toString(),
                )
            }
        }
        val command = intent?.getStringExtra("debug_command")
        if (command != null) {
            val params = intent.getStringExtra("debug_params") ?: "{}"
            lifecycleScope.launch(Dispatchers.IO) {
                GadgetCommands.invoke(this@MainActivity, command, params)
            }
        }
        if (intent?.getBooleanExtra("debug_sign_in_code", false) == true) {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val key = HatchLogin.plantPending(this@MainActivity)
                    withContext(Dispatchers.Main) { signIn.showCodeStep(key) }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        signIn.status = e.message ?: e.javaClass.simpleName
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        SystemBars.applyTheme(window, SystemBars.isDarkTheme(resources.configuration))
        gadgetPaired = PairController.isPaired(this)
        refreshPairingFacts()
        grants = readGrants()
        lifecycleScope.launch(Dispatchers.IO) {
            GadgetState.places.value = PlacesStore.get(this@MainActivity).list()
        }
        if (signIn.step != "contact") reconcileSignIn()
    }

    /** Keep the code step only while the same in-memory auth session exists. */
    private fun reconcileSignIn() {
        lifecycleScope.launch(Dispatchers.IO) {
            val live = try {
                HatchLogin.pendingKey(this@MainActivity)
            } catch (e: Exception) {
                return@launch
            }
            withContext(Dispatchers.Main) { signIn.reconcile(live) }
        }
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
        return GrantState(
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
                            tokenSaved -> "Not paired. Sign in below with the code Muse sends you."
                            else -> "Not paired. Save the gadget SDK token in the sign-in card below."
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
                    Text("Last command", style = MaterialTheme.typography.titleMedium)
                    val cmd = lastCommand
                    if (cmd == null) {
                        Text("None yet. Muse invokes navigate, open or intent on this gadget.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("Command: ${cmd.command}")
                        if (cmd.input != cmd.target && cmd.input.isNotBlank()) {
                            Text("Input: ${cmd.input}")
                        }
                        Text("Target: ${cmd.target}")
                        Text(
                            "Result: ${cmd.status.name.lowercase()}${if (cmd.reason != null) " (${cmd.reason})" else ""}" +
                                ", locked=${cmd.locked}",
                        )
                        Text(
                            DateFormat.getDateTimeInstance().format(Date(cmd.atMs)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            Card {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Places", style = MaterialTheme.typography.titleMedium)
                    val places by GadgetState.places.collectAsState()
                    if (places.isEmpty()) {
                        Text("No saved places.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        for (p in places) {
                            Text("${p.name} → ${p.query}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text(
                        "navigate resolves bare names against this map; the caller " +
                            "(your agent) may resolve its own places store first and pass " +
                            "addresses through.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            Text(
                "Commands: navigate, open, intent, places_list, places_set, places_delete. " +
                    "No shell, file or generic commands are exposed to Muse.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    @Composable
    private fun SignInCard(onPaired: () -> Unit) {
        val step = signIn.step
        val sessionKey = signIn.sessionKey
        Card {
            Column(
                Modifier
                    .padding(12.dp)
                    .semantics {
                        if (sessionKey.isNotEmpty()) {
                            contentDescription = "sign-in-session $sessionKey"
                        }
                    },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Sign in", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Muse emails or texts a code. The address and the code stay in memory only. " +
                        "Nothing is written except the device token this app mints.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (tokenSaved) {
                    Text(
                        "SDK token configured. It is stored in this app's private storage.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    var testResult by rememberSaveable { mutableStateOf("") }
                    var testing by rememberSaveable { mutableStateOf(false) }
                    Button(
                        onClick = {
                            testing = true
                            Thread {
                                val result = ConnectionTest.gadget(this@MainActivity)
                                runOnUiThread {
                                    testResult = result
                                    testing = false
                                }
                            }.start()
                        },
                        enabled = !testing,
                    ) { Text(if (testing) "Testing" else "Test connection") }
                    if (testResult.isNotEmpty()) {
                        Text(
                            testResult,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (testResult.startsWith("OK")) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error,
                        )
                    }
                } else {
                    val tokenField = rememberSaveable { mutableStateOf("") }
                    var savingToken by rememberSaveable { mutableStateOf(false) }
                    OutlinedTextField(
                        value = tokenField.value,
                        onValueChange = { tokenField.value = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Gadget SDK token") },
                        singleLine = true,
                    )
                    Button(
                        onClick = {
                            savingToken = true
                            PairController.saveToken(this@MainActivity, tokenField.value.trim()) { error ->
                                runOnUiThread {
                                    savingToken = false
                                    if (error != null) signIn.status = error
                                    tokenField.value = ""
                                    refreshPairingFacts()
                                }
                            }
                        },
                        enabled = !savingToken && tokenField.value.isNotBlank(),
                    ) { Text(if (savingToken) "Saving" else "Save token") }
                    Text(
                        "Paste the gadget SDK token once; it is validated, stored in " +
                            "this app's private storage, and survives app updates.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                ImportSection(
                    pendingUri = pendingImportUri,
                    onPendingConsumed = { pendingImportUri = null },
                    onApplied = { refreshPairingFacts() },
                )
                if (step == "contact") {
                    OutlinedTextField(
                        value = signIn.contact,
                        onValueChange = { signIn.contact = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Email or phone") },
                        singleLine = true,
                    )
                    Button(
                        onClick = {
                            signIn.busy = true
                            signIn.status = ""
                            HatchLogin.sendCode(this@MainActivity, signIn.contact) { key, error ->
                                runOnUiThread {
                                    signIn.busy = false
                                    if (error == null && !key.isNullOrBlank()) signIn.showCodeStep(key)
                                    else signIn.status = error ?: "sign-in returned no session"
                                }
                            }
                        },
                        enabled = !signIn.busy && signIn.contact.isNotBlank(),
                    ) { Text("Send code") }
                }
                if (step == "code" || step == "two_factor") {
                    OutlinedTextField(
                        value = signIn.code,
                        onValueChange = { signIn.code = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Code") },
                        singleLine = true,
                    )
                    Button(
                        onClick = {
                            signIn.busy = true
                            signIn.status = ""
                            HatchLogin.submitCode(this@MainActivity, signIn.code) { next, names, error ->
                                runOnUiThread {
                                    signIn.busy = false
                                    when {
                                        error != null -> signIn.status = error
                                        next == "two_factor" -> signIn.showTwoFactor(names)
                                        next == "paired" -> {
                                            signIn.clearSecrets()
                                            onPaired()
                                        }
                                        else -> signIn.status = next.ifBlank { "sign-in returned no step" }
                                    }
                                }
                            }
                        },
                        enabled = !signIn.busy && signIn.code.isNotBlank() && step == "code",
                    ) { Text("Sign in") }
                }
                if (step == "two_factor") {
                    Text("A second code is required. Choose how Muse should send it.", style = MaterialTheme.typography.bodySmall)
                    signIn.methods.forEachIndexed { index, label ->
                        OutlinedButton(
                            onClick = {
                                signIn.busy = true
                                signIn.status = ""
                                HatchLogin.sendTwoFactor(this@MainActivity, index) { error ->
                                    runOnUiThread {
                                        signIn.busy = false
                                        if (error == null) signIn.showSecondCode() else signIn.status = error
                                    }
                                }
                            },
                            enabled = !signIn.busy,
                        ) { Text(label) }
                    }
                }
                if (step == "second_code") {
                    OutlinedTextField(
                        value = signIn.secondCode,
                        onValueChange = { signIn.secondCode = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Second code") },
                        singleLine = true,
                    )
                    Button(
                        onClick = {
                            signIn.busy = true
                            signIn.status = ""
                            HatchLogin.finishTwoFactor(this@MainActivity, signIn.secondCode) { next, _, error ->
                                runOnUiThread {
                                    signIn.busy = false
                                    when {
                                        error != null -> signIn.status = error
                                        next == "paired" -> {
                                            signIn.clearSecrets()
                                            onPaired()
                                        }
                                        else -> signIn.status = next.ifBlank { "sign-in returned no step" }
                                    }
                                }
                            }
                        },
                        enabled = !signIn.busy && signIn.secondCode.isNotBlank(),
                    ) { Text("Confirm code") }
                }
                if (signIn.status.isNotEmpty()) {
                    Text(signIn.status, style = MaterialTheme.typography.bodySmall)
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
