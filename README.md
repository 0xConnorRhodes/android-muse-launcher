# Muse Launcher

A phone-side Muse Gadget: pairs with a Muse agent as a separate gadget
device and exposes a launcher capability set as typed gadget commands.
The agent can drive `navigate` (Maps turn-by-turn), `open` (any URI),
`intent` (the full arbitrary Android intent spec), and
`places_list` / `places_set` / `places_delete` over the launcher's own
places map. The persistent gadget session (Muse cloud channel) lives in
a foreground service, so commands arrive anywhere, locked screen
included.

Same-phone Bluetooth pairing does not show this gadget in the Muse
app's scan, so sign-in is the primary pairing path: it mints a device
token over the public Muse API and writes `pairing.json`. The scan
("Pair") remains as the other path.

## How the SDK is embedded

The upstream Python SDK (`facebookincubator/muse-gadget-sdk`, the
`linux/` Debian package) is vendored as a git submodule at
`vendor/muse-gadget-sdk`, pinned to the same commit
muse-gadget-everywhere ships against, and **never patched**. Chaquopy
17.0.0 (Python 3.11) runs it in the app process:

```
app/src/main/python/muselaunch/   <- Android overlay (env, pairing, service, commands, executor)
vendor/muse-gadget-sdk/linux/src  <- upstream musegadget, unmodified
app/src/main/java/…/              <- Kotlin: GATT transport, service, UI, navigate launch
```

- **BleTransport.kt** replaces the SDK's BlueZ server with
  BluetoothGattServer + BluetoothLeAdvertiser using upstream's GATT
  service/characteristic UUIDs, so the Muse app pairs unchanged
  (adapted from muse-gadget-everywhere, Apache-2.0). Pairing crypto and
  the cloud session stay upstream Python.
- State (identity.json, pairing.json, the SDK token) lives in
  app-private storage via `MUSEGADGET_STATE_DIR` pointed at
  `filesDir/musegadget`.
- The command catalog is replaced wholesale in `muselaunch.service.main`:
  Muse sees the six gadget commands only, and
  `muselaunch.compat.LauncherExecutor` refuses every other command by
  name (system.run, file.read, file.write, device.health never run).
- `navigate` resolves bare names against the launcher's own places map
  (Kotlin `Places`, seeded with clearly synthetic example addresses,
  editable via the places commands). A ready navigation link (a
  `google.navigation:` URI or a Maps directions URL) passes through
  unbuilt with Maps pinned. All three launch commands share one path:
  direct `startActivity` under the draw-over-other-apps grant, falling
  back to a high-importance full-screen-intent notification through
  `LaunchProxyActivity` (the notification carries the full IntentSpec
  JSON). Result (launched_direct / fallback_notification / failed +
  reason + locked) returns to Muse as the command result. Python calls
  Kotlin through the `GadgetBridge` object (JSON string in/out);
  `GadgetCommands.invoke` is the one dispatcher, also driven by the
  debug intent.
- The foreground service is `specialUse`: dataSync is capped at
  6h/24h on Android 15 and banned from boot starts; remoteMessaging and
  connectedDevice describe other use cases. A `BOOT_COMPLETED` receiver
  restarts the service only when `pairing.json` exists.

## Build

You need JDK 17, an Android SDK (platform 35, build-tools 35.0.0), and
a local Python 3.11 with pip for Chaquopy's buildPython (the repo's
`shell.nix` provides all three on Nix). After a fresh checkout:

```sh
git submodule update --init
./gradlew :app:assembleDebug
```

Unit tests: `./gradlew :app:testDebugUnitTest` (destination resolution,
intent-URI construction, result mapping) and, on any host Python with
`cryptography` + `websockets` installed:

```sh
PYTHONPATH=vendor/muse-gadget-sdk/linux/src:app/src/main/python \
    python3 -m pytest app/src/main/python/muselaunch/tests -q
```

## First-run setup

1. Install the APK.
2. Work through the Grants checklist in the app: Nearby devices, Draw
   over other apps, full-screen notifications for the Navigation
   channel, Battery: Unrestricted, Notifications.
3. On the Sign in card, paste the gadget SDK token for your Muse
   developer setup and tap **Save token**. The token is validated
   against the SDK's own token shape, stored in the app's private
   storage, and survives app updates. It is never logged.
4. Enter the email or phone on the Muse account and tap **Send code**.
   Enter the code that arrives and tap **Sign in**. The address and the
   code are not saved; the device token this app mints is.
5. The status chip should leave "unpaired". Bluetooth **Pair** is still
   there if you want to try a scan; same-phone scans often find
   nothing.
6. Ask your Muse agent to "navigate home" and watch the Last command
   card.

Unpair keeps the identity (the BLE name stays stable across re-pairs)
and the saved token; both survive app updates. `allowBackup` is off, so
the pairing does not escape the device either way.

## Licences

This repo is MIT. It embeds unmodified upstream code:

- [muse-gadget-sdk](https://github.com/facebookincubator/muse-gadget-sdk)
  (Apache-2.0), vendored as a git submodule, never patched.
- The BLE transport and the sign-in flow are adapted from
  [muse-gadget-everywhere](https://github.com/hypery11/muse-gadget-everywhere)
  and [hatch-login](https://github.com/jmccardle/hatch-login), both
  Apache-2.0; the adaptations carry their notices in the source files.
