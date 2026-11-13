#!/usr/bin/env bash
# muse_launcher: status screen, grants checklist, service start/stop, and
# the debug navigate path (no real Muse account, no BLE pairing).
#
# Verifies, on the phone AVD:
#   - the status screen renders (session, grants, pair, last command cards)
#   - starting the service brings up the foreground session notification and
#     the Python observer reports "unpaired" (Chaquopy boots, SDK main runs)
#   - a debug navigate command resolves "home" to the saved address and,
#     without the overlay grant, lands on the fallback-notification path
#   - stopping the service clears the notification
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
e2e_wait_text "Grants" 15
e2e_wait_text "Pair" 15
e2e_wait_text "Last command" 15
e2e_wait_text "Start service" 15
e2e_screenshot 01-status-fresh

# ------------------------------------------------------------------ service
e2e_tap_text "Start service"
# First service start extracts the Python runtime and boots Chaquopy; the
# observer then pushes "unpaired" to the session chip.
e2e_wait_text "unpaired" 120
adb_e shell "dumpsys notification --noredact | grep -m1 'com.connor.muse_launcher'" >/dev/null ||
    { echo "e2e: no session notification posted" >&2; exit 1; }
e2e_wait_text "Stop service" 30
e2e_screenshot 02-service-running-unpaired

# ------------------------------------------------------------ navigate path
# Overlay NOT granted on the emulator -> the command must take the
# fallback-notification path, and "home" must resolve to the saved address.
adb_e shell am start -n "$PKG/.MainActivity" -e debug_navigate home
e2e_wait_text "1600 Amphitheatre Pkwy" 30
e2e_wait_text "fallback_notification" 30
e2e_screenshot 03-navigate-fallback

# ------------------------------------------------------------- service stop
e2e_tap_text "Stop service"
for i in $(seq 1 20); do
    adb_e shell "dumpsys notification --noredact | grep -q 'com.connor.muse_launcher'" || break
    sleep 1
    [ "$i" = 20 ] && { echo "e2e: session notification did not clear after stop" >&2; exit 1; }
done
e2e_wait_text "Start service" 15
e2e_screenshot 04-service-stopped

# The app process must still be alive (no crash anywhere above).
adb_e shell pidof "$PKG" >/dev/null || { echo "e2e: app process died" >&2; exit 1; }
echo "scenario: OK"
