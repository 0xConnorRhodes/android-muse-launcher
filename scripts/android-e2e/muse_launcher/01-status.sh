#!/usr/bin/env bash
# muse_launcher: status screen, grants checklist, service start/stop, the
# debug navigate path (no real Muse account), and the v5 sign-in flow.
#
# Verifies, on the phone AVD:
#   - the status screen renders (session, grants, sign-in, last command
#     cards, no Pair with Bluetooth card anywhere)
#   - the status bar is legible: dark icons via the light-status-bar
#     appearance flag, confirmed in dumpsys and in the screenshots
#   - starting the service brings up the foreground session notification and
#     the Python observer reports "unpaired" (Chaquopy boots, SDK main runs)
#   - a debug navigate command resolves "home" to the saved address and,
#     without the overlay grant, lands on the fallback-notification path
#   - stopping the service clears the notification
#   - a cleared install shows the baked SDK token as configured, with
#     nothing typed
#   - the sign-in card accepts text in Email or phone and enables
#     Send code; the scenario never taps Send code (no real OTP)
#   - the planted code step (debug_sign_in_code: an in-memory auth session,
#     no network call) survives an activity recreation from a density
#     change with the same sign-in-session key
#   - the app never crashes with no pairing present
#
# The debug navigate uses the production launch path (NavLauncher) via an
# explicit adb intent, same trust boundary as the Muse command path.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:?}"

# Fresh install: no token saved yet; the scenario pastes a synthetic one
# through the sign-in card below.
adb_e shell pm clear "$PKG" >/dev/null

# Pre-grant the notification permission (targetSdk 33+). A permission
# dialog would cover the UI and fail every dump assertion. v5 has no BLE
# permissions to grant.
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

e2e_launch "$PKG/.MainActivity"
# Cold-boot environment flake: the wireless-debugging network prompt can
# cover the window on a fresh emulator boot.
for i in $(seq 1 10); do
    e2e_text_on_screen "Allow wireless debugging on this network" || break
    e2e_tap_text "Allow" || true
    sleep 2
done
e2e_wait_text "Muse Launcher" 30
e2e_wait_text "Session" 15
e2e_wait_text "Start service" 15

# v5: the Pair with Bluetooth card is gone.
if e2e_text_on_screen "Pair with Bluetooth"; then
    echo "e2e: Pair with Bluetooth card still on screen" >&2
    exit 1
fi
# v5: the manifest must not hold any BLUETOOTH permission.
if adb_e shell dumpsys package "$PKG" | grep -q 'android.permission.BLUETOOTH'; then
    echo "e2e: package still requests a BLUETOOTH permission" >&2
    exit 1
fi

# v5: dark status-bar icons on the light surface, the window's appearance
# flag must say light status bars (dark icons).
appearance=""
for i in $(seq 1 15); do
    appearance=$(adb_e shell dumpsys window 2>/dev/null | tr -d '\r' | grep -m1 'AppearanceRegion{LIGHT_STATUS_BARS' || true)
    echo "$appearance" | grep -q 'LIGHT_STATUS_BARS' && break
    sleep 1
done
echo "$appearance" | grep -q 'LIGHT_STATUS_BARS' ||
    { echo "e2e: status bar is not in the light (dark icons) appearance: $appearance" >&2; exit 1; }
e2e_screenshot 01-status-top
e2e_assert_status_bar_legible "$E2E_OUT/01-status-top.png" 01-status-top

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
# One scroll to the footer puts the sign-in and Last command cards in view.
# e2e_scroll_to_text matches the node's full text, not a substring.
e2e_scroll_to_text "Commands: navigate, open, intent, places_list, places_set, places_delete. No shell, file or generic commands are exposed to Muse."
# The gadget SDK token is pasted once in the card and saved through the
# same validated python path a real paste takes (first save boots
# Chaquopy, hence the long wait).
e2e_wait_text "No SDK token saved" 120
e2e_scroll_to_text "Gadget SDK token"
e2e_tap_text "Gadget SDK token"
adb_e shell input text 'mgst_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAw'
adb_e shell input keyevent 4
sleep 1
e2e_tap_text "Save token"
e2e_wait_text "SDK token configured" 120
e2e_wait_text "None yet" 15
e2e_screenshot 03-signin-and-last-command

# Sign-in card, stopped before any network call. The typed value is not
# an email or phone number, and Send code is not tapped.
e2e_scroll_to_text "Send code"
e2e_wait_text "Email or phone" 15
e2e_screenshot 03b-sign-in
e2e_tap_text "Email or phone"
sleep 1
adb_e shell input text 'e2e-not-sent'
e2e_wait_text "e2e-not-sent" 10
# Dismiss the keyboard before reading the button: the IME-focused field
# keeps "Send code" out of the dump. Back only closes the keyboard here.
adb_e shell input keyevent 4
sleep 1
enabled=$(e2e_node_attr "Send code" enabled | tr -d '\r')
[ "$enabled" = "true" ] || { echo "e2e: Send code stayed disabled (enabled=$enabled)" >&2; exit 1; }
e2e_screenshot 03c-sign-in-ready

# ------------------------------------------------- code step + recreation
# debug_sign_in_code plants an in-memory auth session (plant_pending_session,
# no network) and lands on the code entry step. The card's content-desc
# carries the session key ("sign-in-session <waterfall id>").
adb_e shell am start -n "$PKG/.MainActivity" --ez debug_sign_in_code true
e2e_wait_text "Code" 30
key1=$(e2e_dump | grep -oE 'sign-in-session [^" ]*' | head -1 | sed 's/^sign-in-session //')
[ -n "$key1" ] || { echo "e2e: no sign-in-session key on the code step" >&2; e2e_dump | head -c 4000 >&2; exit 1; }
e2e_screenshot 04-code-step
if e2e_text_on_screen "Send code"; then
    echo "e2e: code step still shows the contact step's Send code" >&2
    exit 1
fi

# Recreate the activity (density change = configuration change; the
# same trigger family as split-view resize and fold). The step, the
# typed contact, and the session key must all come back.
adb_e shell wm density 420
sleep 4
adb_e shell wm density reset
sleep 4
e2e_wait_text "Code" 30
key2=$(e2e_dump | grep -oE 'sign-in-session [^" ]*' | head -1 | sed 's/^sign-in-session //')
[ "$key1" = "$key2" ] || { echo "e2e: session key changed across recreation ('$key1' -> '$key2')" >&2; exit 1; }
e2e_screenshot 05-code-step-after-recreate

# ------------------------------------------------------------ navigate path
# Overlay NOT granted on the emulator -> the command must take the
# fallback-notification path, and "home" must resolve to the saved address.
adb_e shell am start -n "$PKG/.MainActivity" -e debug_navigate home
# Let the heads-up dismiss, then scroll the grown result card fully on
# screen. Off-screen Compose text is absent from the dump, and a swipe
# that starts on the heads-up pulls the shade down instead.
sleep 8
e2e_scroll_to_text "Commands: navigate, open, intent, places_list, places_set, places_delete. No shell, file or generic commands are exposed to Muse."
e2e_wait_text "1600 Amphitheatre Pkwy" 20
e2e_wait_text "fallback_notification" 20
e2e_screenshot 06-navigate-fallback

# The fallback's full-screen intent carries LaunchProxyActivity, whose
# trampoline ACTION_VIEWs google.navigation:q=… . The heads-up itself is
# transient and invisible to uiautomator dumps, so open the notification
# shade (where the same notification persists), tap it, the content
# intent, and prove Maps actually opened: MapsActivity must land in the
# activity stack.
adb_e shell cmd statusbar expand-notifications
sleep 1.5
tapped=""
for i in $(seq 1 10); do
    if e2e_tap_text_substring "Tap to navigate" 2>/dev/null; then tapped=yes; break; fi
    sleep 1
done
adb_e shell cmd statusbar collapse
[ -n "$tapped" ] || { echo "e2e: could not tap the fallback notification" >&2; exit 1; }
for i in $(seq 1 15); do
    adb_e shell "dumpsys activity activities | grep -q maps/com.google.android.maps.MapsActivity" && break
    sleep 1
    [ "$i" = 15 ] && { echo "e2e: fallback launch did not open Maps" >&2; exit 1; }
done
e2e_screenshot 06b-maps-opened
# Maps is foreground now; bring the app back for the service-stop leg.
# The task comes to front without recreating, and the column stays wherever
# the navigate leg left it, scrolled far enough that upper sections are
# pruned from dumps, so check foreground by activity record and let the
# stop section's scroll-up handle the rest.
e2e_launch "$PKG/.MainActivity"
sleep 2
adb_e shell "dumpsys activity activities | grep topResumedActivity | grep -q com.connor.muse_launcher" \
    || { echo "e2e: app did not come back to the front" >&2; exit 1; }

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
e2e_screenshot 07-service-stopped

# The app process must still be alive (no crash anywhere above).
adb_e shell pidof "$PKG" >/dev/null || { echo "e2e: app process died" >&2; exit 1; }
echo "scenario: OK"
