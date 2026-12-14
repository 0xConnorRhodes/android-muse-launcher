# muse_launcher (Android, Kotlin + Chaquopy Python)

A phone-side Muse Gadget: pairs with a Muse agent as a separate gadget
device and drives `navigate`, `open`, full intent specs, and a saved
places map on the phone. `applicationId com.connor.muse_launcher` (the
on-device install identity; it must never change, or installs stop
being updates).

## Layout

```
app/src/main/java/com/connor/muse_launcher/
  GadgetService.kt     # the specialUse foreground service holding the
                       # blocking Python session on a dedicated thread
  GadgetBridge.kt      # the Python->Kotlin JSON bridge
  GadgetCommands.kt    # the one command dispatcher (navigate, open,
                       # intent, places_*)
  Launcher.kt          # direct-start vs full-screen-intent fallback
                       # launch path + result building
  IntentSpec.kt        # the arbitrary intent spec parser/validation
  Places.kt            # the on-device named-places map (places.json)
  HatchLogin.kt        # sign-in: contact + OTP, mints the device token
  PairController.kt    # SDK token save/state, pairing file, unpair
  MainActivity.kt      # status screen: session, grants, sign-in, last command
  Notifier.kt / SystemBars.kt / Startup.kt / BootReceiver.kt
app/src/main/python/muselaunch/
  service.py           # catalog replacement + SDK main() wiring
  commands.py          # the six-command catalog Muse reads
  compat.py            # LauncherExecutor: refuses every non-catalog command
  pairing.py / hatch_login.py / env.py
app/src/test/          # JVM unit tests (Robolectric where framework bits are needed)
app/src/main/python/muselaunch/tests/   # host pytest suite
scripts/android-e2e/   # e2e scenarios + lib.sh (the shared helper library)
scripts/bin/run-checks # the push gate: a thin pointer to the central check suite
vendor/muse-gadget-sdk # upstream SDK, git submodule, never patched
```

## Invariants worth keeping

- `applicationId com.connor.muse_launcher` and the signing key are the
  install identity: changing either turns every update into a fresh
  install and wipes on-device pairing and places.
- The build bakes no credentials. The gadget SDK token is pasted once
  in the sign-in card and stored in app-private storage (the same
  files the upstream SDK reads); anything that needs a secret must
  follow that pattern, not add a BuildConfig field.
- The vendored SDK is never patched: overlay and replacements live in
  `muselaunch/` and the Kotlin layer, upstream stays at the submodule
  pin.
- The executor refuses every command outside the six-command catalog by
  name. Don't widen that surface casually: the catalog is what the
  agent sees.
- Launch paths report honestly: `launched_direct` means startActivity
  returned, `fallback_notification` means the trampoline notification
  was posted. Delivery is proven, not Maps route state.

## Working on it

```
git submodule update --init              # first checkout
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest         # the JVM suite
PYTHONPATH=vendor/muse-gadget-sdk/linux/src:app/src/main/python \
  python3 -m pytest app/src/main/python/muselaunch/tests -q
scripts/bin/run-checks                   # the push gate (full check on demand)
```

The e2e scenarios under `scripts/android-e2e/muse_launcher/` are bash
scripts driven by `lib.sh`; they run against a device or emulator over
adb (`ANDROID_SERIAL`, `E2E_OUT`, `E2E_PKG` environment variables, and
lib.sh's device-session helpers). `shell.nix` pins JDK 17, platform 35,
and the Chaquopy buildPython (Python 3.11 with pip).

Version lives in gitignored version.properties (read at configure
time); releases bump it through the maintainer's release tooling, which
also commits the changelog.org entry.

Changelog: changelog.org, newest first, one entry per shipped change.
