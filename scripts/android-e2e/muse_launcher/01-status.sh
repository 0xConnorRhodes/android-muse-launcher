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
#   - a cleared install shows the baked SDK token as configured, with
#     nothing typed
#   - the sign-in card accepts text in Email or phone and enables
#     Send code; the scenario does not tap Send code
#   - with Nearby devices revoked, Pair raises the system prompt and
#     does not open GATT; after Allow, the advertising window opens
#   - the app never crashes with no pairing present
#
# The debug navigate uses the production launch path (NavLauncher) via an
# explicit adb intent, same trust boundary as the Muse command path.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:?}"

# Fresh install: drop any previously saved token so the baked one has to
# be adopted through the normal save path.
adb_e shell pm clear "$PKG" >/dev/null

# Pre-grant the notification permission (targetSdk 33+) and the BLE
# permissions the pairing window needs. A permission dialog would cover
# the UI and fail every dump assertion.
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.BLUETOOTH_ADVERTISE >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.BLUETOOTH_CONNECT >/dev/null 2>&1 || true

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

# --------------------------------------------------- bottom of the screen
# One scroll to the footer puts the Pair and Last command cards in view.
# e2e_scroll_to_text matches the node's full text, not a substring.
e2e_scroll_to_text "One command only: navigate. No shell, file or generic commands are exposed to Muse."
# First launch boots Chaquopy to persist the baked token. Nothing is typed.
e2e_wait_text "SDK token configured" 120
e2e_wait_text "Save token" 15
e2e_wait_text "Pair (opens 10 min window)" 15
e2e_wait_text "None yet" 15
e2e_screenshot 03-pair-and-last-command

# Sign-in card, stopped before any network call. The typed value is not
# an email or phone number, and Send code is not tapped.
e2e_scroll_to_text "Send code"
e2e_wait_text "Email or phone" 15
e2e_screenshot 03b-sign-in
e2e_tap_text "Email or phone"
sleep 1
adb_e shell input text 'e2e-not-sent'
e2e_wait_text "e2e-not-sent" 10
enabled=$(e2e_node_attr "Send code" enabled | tr -d '\r')
[ "$enabled" = "true" ] || { echo "e2e: Send code stayed disabled (enabled=$enabled)" >&2; exit 1; }
e2e_screenshot 03c-sign-in-ready
# First back clears the field focus and the keyboard. Do not tap Send code.
adb_e shell input keyevent 4
sleep 1

# ------------------------------------------------------------ navigate path
# Overlay NOT granted on the emulator -> the command must take the
# fallback-notification path, and "home" must resolve to the saved address.
adb_e shell am start -n "$PKG/.MainActivity" -e debug_navigate home
# Let the heads-up dismiss, then scroll the grown result card fully on
# screen. Off-screen Compose text is absent from the dump, and a swipe
# that starts on the heads-up pulls the shade down instead.
sleep 8
e2e_scroll_to_text "One command only: navigate. No shell, file or generic commands are exposed to Muse."
e2e_wait_text "1600 Amphitheatre Pkwy" 20
e2e_wait_text "fallback_notification" 20
e2e_screenshot 04-navigate-fallback

# The fallback's full-screen intent must have actually opened Maps
# (LaunchProxyActivity trampoline -> ACTION_VIEW google.navigation:q=...).
# Maps shows its first-run setup on the emulator; its presence in the
# activity stack is the proof.
for i in $(seq 1 10); do
    adb_e shell "dumpsys activity activities | grep -q maps/com.google.android.maps.MapsActivity" && break
    sleep 1
    [ "$i" = 10 ] && { echo "e2e: fallback launch did not open Maps" >&2; exit 1; }
done

# ------------------------------------------------------------- service stop
# The fallback "Tap to navigate" notification is a different record and
# may still be posted; only the ongoing session notification (id=1) must
# clear. Its title stays "Muse Gadget".
# The sign-in card lengthens the column; the default 8 swipes stop short.
e2e_scroll_up_to_text "Stop service" 20
e2e_tap_text "Stop service"
for i in $(seq 1 20); do
    adb_e shell "dumpsys notification --noredact" | tr -d '\r' | grep -q 'pkg=com.connor.muse_launcher user=.* id=1 ' || break
    sleep 1
    [ "$i" = 20 ] && { echo "e2e: session notification did not clear after stop" >&2; exit 1; }
done
e2e_wait_text "Start service" 15
e2e_screenshot 05-service-stopped

# ------------------------------------------------------------- pairing window
# Nearby devices starts revoked. Pair must raise the system prompt and
# must not open GATT until Allow is tapped. A real pair still needs
# a Muse agent app; stop once the window is advertising.
adb_e shell svc bluetooth enable >/dev/null 2>&1 || true
for i in $(seq 1 20); do
    [ "$(adb_e shell settings get global bluetooth_on | tr -d '\r')" = "1" ] && break
    sleep 1
done
# Do not touch the status bar here. Collapsing the navigate heads-up
# opens the shade, and later swipes never reach the app.
# pm revoke backgrounds the activity; bring it back before reading the row.
adb_e shell pm revoke "$PKG" android.permission.BLUETOOTH_CONNECT >/dev/null
adb_e shell pm revoke "$PKG" android.permission.BLUETOOTH_ADVERTISE >/dev/null
e2e_launch "$PKG/.MainActivity"
e2e_wait_text "Muse Launcher" 30
e2e_scroll_to_text "Nearby devices (Bluetooth)"
e2e_wait_text "Grant" 15
e2e_screenshot 06-nearby-missing

e2e_scroll_to_text "Pair (opens 10 min window)"
e2e_tap_text "Pair (opens 10 min window)"
# The permission controller's deny button is the stable signal the
# prompt is up (its allow label is also a substring of the deny label).
prompt=""
for i in $(seq 1 25); do
    if e2e_text_on_screen "Don’t allow" || e2e_text_on_screen "Don't allow"; then
        prompt=deny
        break
    fi
    if e2e_text_on_screen "While using the app"; then
        prompt=while
        break
    fi
    sleep 1
    [ "$i" = 25 ] && { echo "e2e: Nearby devices prompt did not appear" >&2; e2e_dump | head -c 4000 >&2; exit 1; }
done
e2e_screenshot 07-permission-prompt
if e2e_text_on_screen "AttributionSource" || e2e_text_on_screen "GattServiceBinder" || e2e_text_on_screen "Pairing failed"; then
    echo "e2e: pairing error shown before the grant" >&2
    exit 1
fi
if [ "$prompt" = "while" ]; then
    e2e_tap_text "While using the app"
else
    e2e_tap_text "Allow"
fi
e2e_wait_text "Advertising as" 90
if e2e_text_on_screen "AttributionSource" || e2e_text_on_screen "GattServiceBinder" || e2e_text_on_screen "Pairing failed"; then
    echo "e2e: SecurityException after the grant" >&2
    exit 1
fi
e2e_screenshot 08-pairing-window

# The app process must still be alive (no crash anywhere above).
adb_e shell pidof "$PKG" >/dev/null || { echo "e2e: app process died" >&2; exit 1; }
echo "scenario: OK"
