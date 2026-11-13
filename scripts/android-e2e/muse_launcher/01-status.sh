#!/usr/bin/env bash
# muse_launcher: status screen, service lifecycle, and the debug navigate
# path (no real Muse account, no BLE pairing).
#
# Verifies, on the phone AVD:
#   - the status screen renders (session, grants, pair, last command cards)
#   - starting the service brings up the foreground session notification and
#     the Python observer reports "unpaired" (Chaquopy boots, SDK main runs)
#   - stopping the service (while still on the top of the page, no scroll
#     flakiness) clears the foreground service
#   - a debug navigate command resolves "home" to the saved address and,
#     without the overlay grant, lands on the fallback-notification path,
#     and the fallback's full-screen intent actually opens Maps
#   - the app never crashes with no token and no pairing present
#
# The debug navigate uses the production launch path (NavLauncher) via an
# explicit adb intent, same trust boundary as the Muse command path.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:?}"

# Pre-grant the notification permission (targetSdk 33+): a permission
# dialog would cover the UI and fail every dump assertion.
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Muse Launcher" 30
e2e_wait_text "Session" 15
e2e_wait_text "Start service" 15
e2e_screenshot 01-status-top

# ------------------------------------------------------------------ service
e2e_tap_text "Start service"
# First service start extracts the Python runtime and boots Chaquopy; the
# observer then pushes "unpaired" to the session chip.
e2e_wait_text "unpaired" 120
adb_e shell "dumpsys notification --noredact | grep -m1 'com.connor.muse_launcher'" >/dev/null ||
    { echo "e2e: no session notification posted" >&2; exit 1; }
e2e_wait_text "Stop service" 30
e2e_screenshot 02-service-running-unpaired

# Stop while the button is still on the visible top of the page.
e2e_tap_text "Stop service"
for i in $(seq 1 30); do
    adb_e shell "dumpsys activity services com.connor.muse_launcher | grep -q GadgetService" || break
    sleep 1
    [ "$i" = 30 ] && { echo "e2e: gadget service did not stop" >&2; exit 1; }
done
e2e_wait_text "Start service" 15
e2e_screenshot 03-service-stopped

# --------------------------------------------------- bottom of the screen
# One scroll down puts the Pair and Last command cards in view.
for i in $(seq 1 8); do
    if e2e_text_on_screen "Last command"; then break; fi
    adb_e shell input swipe 540 1700 540 900 250
    sleep 1.2
done
e2e_wait_text "Save token" 15
e2e_wait_text "Pair (opens 10 min window)" 15
e2e_wait_text "None yet" 15
e2e_screenshot 04-pair-and-last-command

# ------------------------------------------------------------ navigate path
# Overlay NOT granted on the emulator -> the command must take the
# fallback-notification path, and "home" must resolve to the saved address.
adb_e shell am start -n "$PKG/.MainActivity" -e debug_navigate home
sleep 3
# Re-anchor at the bottom in case the intent delivery shifted the page.
for i in $(seq 1 8); do
    if e2e_text_on_screen "Last command"; then break; fi
    adb_e shell input swipe 540 1700 540 900 250
    sleep 1.2
done
e2e_wait_text "1600 Amphitheatre Pkwy" 20
# The Result line can sit at the viewport cutoff while the fallback's
# heads-up notification overlays the top, so assert the fallback on the
# notification itself: posted, carrying the resolved address.
adb_e shell "dumpsys notification --noredact | grep -q 'Tap to navigate'" ||
    { echo "e2e: no fallback notification posted" >&2; exit 1; }
adb_e shell "dumpsys notification --noredact | grep -q '1600 Amphitheatre Pkwy'" ||
    { echo "e2e: fallback notification did not carry the resolved address" >&2; exit 1; }
e2e_wait_text "fallback_notification" 8 || echo "note: Result line below the dump cutoff; fallback verified via notification"
e2e_screenshot 05-navigate-fallback

# The fallback's full-screen intent must have actually launched Maps
# (LaunchProxyActivity trampoline -> ACTION_VIEW google.navigation:q=...).
# Maps shows its first-run setup on the emulator; its presence in the
# activity stack is the proof.
for i in $(seq 1 10); do
    adb_e shell "dumpsys activity activities | grep -q maps/com.google.android.maps.MapsActivity" && break
    sleep 1
    [ "$i" = 10 ] && { echo "e2e: fallback launch did not open Maps" >&2; exit 1; }
done

# The app process must still be alive (no crash anywhere above).
adb_e shell pidof "$PKG" >/dev/null || { echo "e2e: app process died" >&2; exit 1; }
echo "scenario: OK"
