# Muse Launcher

A Muse Gadget on the phone: pairs with a Muse agent as a separate gadget
device and exposes the old Launcher system's capability set as typed gadget
commands: `navigate` (Maps turn-by-turn), `open` (any URI), `intent` (the
full arbitrary Android intent spec), and `places_list` / `places_set` /
`places_delete` over the launcher's own places map. The persistent gadget
session (Muse cloud channel) lives in a foreground service, so commands
arrive anywhere, locked screen included.

Same-phone Bluetooth pairing does not show this gadget in the Muse app's
scan. Sign-in (adapted from [hatch-login](https://github.com/jmccardle/hatch-login),
Apache-2.0) mints a device token over `https://api.muse.ai` and writes
`pairing.json`. Bluetooth Pair remains as the other path.

## How the SDK is embedded

The upstream Python SDK (`facebookincubator/muse-gadget-sdk`, the `linux/`
Debian package) is vendored as a git submodule at
`vendor/muse-gadget-sdk`, pinned to the same commit muse-gadget-everywhere
ships against, and **never patched**. Chaquopy 17.0.0 (Python 3.11) runs it
in the app process:

```
app/src/main/python/muselaunch/   <- Android overlay (env, pairing, service, commands, executor)
vendor/muse-gadget-sdk/linux/src  <- upstream musegadget, unmodified
app/src/main/java/…/              <- Kotlin: GATT transport, service, UI, navigate launch
```

- **BleTransport.kt** replaces the SDK's BlueZ server with
  BluetoothGattServer + BluetoothLeAdvertiser using upstream's GATT
  service/characteristic UUIDs, so the Muse app pairs unchanged (adapted
  from muse-gadget-everywhere, Apache-2.0). Pairing crypto and the cloud
  session stay upstream Python.
- State (identity.json, pairing.json, sdk_token) lives in app-private
  storage via `MUSEGADGET_STATE_DIR` pointed at `filesDir/musegadget`.
- The command catalog is replaced wholesale in `muselaunch.service.main`:
  Muse sees the six gadget commands only, and `muselaunch.compat.LauncherExecutor`
  refuses every other command by name (system.run, file.read, file.write,
  device.health never run).
- navigate resolves bare names against the launcher's own places map
  (Kotlin `Places`, seeded home/work/church, editable via the places
  commands); Muse resolves your own places store first, caller-side,
  and sends the resolved address. A ready navigation link (a
  `google.navigation:` URI or a Maps directions URL) passes through
  unbuilt with Maps pinned, the same wire shape the retired backend's
  `navigation_spec` shipped; the agent's payload doc is
  `the payload doc`. All three launch commands share the
  proven path from `the retired in-fleet launcher app`: direct `startActivity` under
  the draw-over-other-apps exemption, falling back to a high-importance
  full-screen-intent notification through `LaunchProxyActivity` (the
  notification carries the full IntentSpec JSON). Result
  (launched_direct / fallback_notification / failed + reason + locked)
  returns to Muse as the command result. Python calls Kotlin through the
  `GadgetBridge` object (JSON string in/out); `GadgetCommands.invoke` is
  the one dispatcher, also driven by the debug intent.
- The foreground service is `specialUse`: dataSync is capped at 6h/24h on
  Android 15 and banned from boot starts; remoteMessaging and
  connectedDevice describe other use cases. A `BOOT_COMPLETED` receiver
  restarts the service only when `pairing.json` exists.

## Build

the build host is the build host (see `configs/agents/skills/android-dev`). It
carries `python3.11` + pip via `modules/the build tooling` because Chaquopy's
buildPython must match the bundled Python 3.11 (override elsewhere with
`MUSE_BUILD_PYTHON`). After a fresh checkout or a submodule bump:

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

Release + deploy: `the release tooling muse_launcher` (builds in
the dedicated clone; the delegate path initializes submodules since
2026-11).

## First-run setup (what Connor does)

1. Install the APK from the phone sync folder.
2. Work through the Grants checklist in the app: Nearby devices,
   Draw over other apps, full-screen notifications for the Navigation
   channel, Battery: Unrestricted, Notifications.
3. On the Sign in card, enter the email or phone on the Muse account
   and tap **Send code**. Enter the code that arrives and tap **Sign in**.
   The address and the code are not saved. The SDK token is already baked
   in (`the shared SDK token`) and the device id is this install's node id.
4. The status chip should leave "unpaired". Bluetooth **Pair** is still
   there if you want to try a scan; same-phone scans often find nothing.
5. Ask Muse to "navigate home" and watch the Last command card.

Unpair keeps the identity (BLE name stable across re-pairs) and the saved
token; both survive app updates. `allowBackup` is off, so the pairing does
not escape the device either way.
