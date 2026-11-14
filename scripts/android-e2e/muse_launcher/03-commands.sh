#!/usr/bin/env bash
# muse_launcher v7: every new gadget command through the production
# dispatcher (GadgetCommands.invoke via the debug intent, the same object
# the Python bridge calls).
#
# Verifies, on the phone AVD:
#   - navigate by place name resolves "home" and, without the overlay
#     grant, reports fallback_notification with the resolved query
#   - places_set adds a place (visible in the Places card + persisted
#     places.json), navigate to that new place resolves it, places_list
#     returns the full map in the command result (logcat), and
#     places_delete removes it from both the card and the store
#   - open with an https URI reports fallback_notification, posts the
#     tap-to-open notification, and tapping it in the shade opens the
#     URI (handler activity lands in the stack)
#   - intent with typed extras (string, int, bool, string array, int
#     array) reports fallback_notification and tapping it opens the
#     target (Settings in the activity stack)
#   - a raw validation error surfaces in the failed result (logcat) and
#     in the Last command card
#
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:?}"
# e2e_node_bounds (used by e2e_scroll_to_text) matches node text by
# equality, not substring: scroll targets must be the exact full string.
FOOTER="Commands: navigate, open, intent, places_list, places_set, places_delete. No shell, file or generic commands are exposed to Muse."

# Fresh install + no stuck posture overrides from a failed run.
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm clear "$PKG" >/dev/null
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e logcat -c

e2e_launch "$PKG/.MainActivity"
# Cold-boot churn can ANR System UI and cover the window with a dialog;
# tap Wait and keep looking (same handling as 02-fold). A Close app tap
# would kill System UI, not our activity.
for i in $(seq 1 45); do
    if e2e_text_on_screen "System UI isn't responding"; then
        e2e_tap_text "Wait" || true
        sleep 2
    fi
    if e2e_text_on_screen "Allow wireless debugging on this network"; then
        e2e_tap_text "Allow" || true
        sleep 2
    fi
    e2e_text_on_screen "Muse Launcher" && break
    sleep 2
    [ "$i" = 45 ] && { echo "e2e: timed out waiting for Muse Launcher" >&2; exit 1; }
done
e2e_wait_text "Muse Launcher" 30
e2e_wait_text "Session" 15

run_command() { # COMMAND PARAMS_JSON
    adb_e shell "am start -n $PKG/.MainActivity --es debug_command '$1' --es debug_params '$2'" >/dev/null
}

# The card sits below the fold; one scroll puts the Last command and
# Places cards on screen. The fallback notification's full-screen-intent
# presentation OPENS THE SHADE over the app on this image, and a swipe
# meant for the column then scrolls the shade, so collapse it first.
# On failure, keep the dump in the artifacts so the screen state at
# failure time is readable.
scroll_to_cards() {
    adb_e shell cmd statusbar collapse >/dev/null 2>&1 || true
    sleep 1
    e2e_scroll_to_text "$FOOTER" 24 || {
        e2e_dump > "$E2E_OUT/failure-dump.xml" 2>/dev/null || true
        adb_e shell dumpsys window | tr -d '\r' | grep -E 'type=(ime|navigationBars|statusBars)' \
            > "$E2E_OUT/failure-env.txt" 2>/dev/null || true
        e2e_screenshot failure-screen || true
        return 1
    }
}

# The full-screen-intent fallback notifications accumulate across legs
# (one per command) and auto-group in the shade, which starves the tap of
# a stable target. Snooze every launcher notification before a shade leg
# so exactly zero stale rows remain, then the fresh command posts its one
# notification. Snooze = hidden for the given window; nothing is lost.
clear_fallbacks() {
    for key in $(adb_e shell dumpsys notification --noredact 2>/dev/null | tr -d '\r' | grep -oE 'key=0\|com\.connor\.muse_launcher\|[^ ]+' | sed 's/^key=//' | sort -u); do
        adb_e shell cmd notification snooze --for 3600000 "$key" >/dev/null 2>&1 || true
    done
    sleep 1
}

# Open the shade and tap the newest notification card, then require the
# launch to have happened (GREP_PATTERN in the activity stack). uiautomator
# cannot see shade rows on this image (its dump only ever shows the
# focused app window), so the tap is a fixed coordinate: on this AVD the
# shade's first card sits at ~(540,700) 1080x2340, newest notification on
# top, clear_fallbacks guarantees the fresh one is that card.
tap_fallback_notification() { # GREP_PATTERN (launch proof)
    local pattern="$1" i
    for i in $(seq 1 8); do
        adb_e shell cmd statusbar collapse >/dev/null 2>&1 || true
        sleep 1
        adb_e shell cmd statusbar expand-notifications >/dev/null
        sleep 2
        adb_e shell input tap 540 700
        sleep 2
        if adb_e shell "dumpsys activity activities | grep -qE '$pattern'"; then
            adb_e shell cmd statusbar collapse >/dev/null 2>&1 || true
            return 0
        fi
    done
    adb_e shell cmd statusbar collapse >/dev/null 2>&1 || true
    echo "e2e: notification tap did not launch ($pattern)" >&2
    e2e_screenshot notification-tap-failure || true
    exit 1
}

# ------------------------------------------------- navigate by place name
# Overlay NOT granted -> the fallback-notification path, target resolved.
run_command navigate '{"destination": "home"}'
sleep 8   # let the heads-up dismiss before swiping
scroll_to_cards
e2e_wait_text "1600 Amphitheatre Pkwy" 20
e2e_wait_text "fallback_notification" 20
e2e_wait_text "Command: navigate" 10
e2e_screenshot 01-navigate-place-name

# ----------------------------------------------------- places round trip
run_command places_set '{"name": "gym", "query": "1 Market St, San Francisco, CA 94105"}'
sleep 2
scroll_to_cards
e2e_wait_text "gym →" 20
# Persisted in the launcher's own store.
adb_e shell "run-as $PKG cat files/places.json" | grep -q "1 Market St" ||
    { echo "e2e: places_set did not persist to places.json" >&2; exit 1; }
e2e_screenshot 02-places-set

# The new place resolves for navigate (local map, second resolver).
run_command navigate '{"destination": "gym"}'
sleep 8
scroll_to_cards
e2e_wait_text "1 Market St" 20
e2e_wait_text "fallback_notification" 20
e2e_screenshot 03-navigate-new-place

# places_list returns the whole map in the command result (logcat).
run_command places_list '{}'
for i in $(seq 1 10); do
    adb_e logcat -d 2>/dev/null | grep -q 'places_list -> {"ok":true' && break
    sleep 1
    [ "$i" = 10 ] && { echo "e2e: no places_list result in logcat" >&2; exit 1; }
done
adb_e logcat -d | grep 'places_list ->' | grep -q '1 Market St' ||
    { echo "e2e: places_list payload lacks the set place" >&2; exit 1; }

# places_delete removes it from the card and the store.
run_command places_delete '{"name": "gym"}'
sleep 2
scroll_to_cards
for i in $(seq 1 10); do
    e2e_text_on_screen "gym →" || break
    sleep 1
    [ "$i" = 10 ] && { echo "e2e: gym still on the Places card after delete" >&2; exit 1; }
done
adb_e shell "run-as $PKG cat files/places.json" | grep -q "1 Market St" &&
    { echo "e2e: places_delete did not remove the place" >&2; exit 1; }
e2e_screenshot 04-places-deleted

# ---------------------------------------------------- raw error visibility
run_command navigate '{"destination": "   "}'
sleep 2
scroll_to_cards
e2e_wait_text "destination is required" 20
e2e_wait_text "failed" 10
e2e_screenshot 05-raw-error-in-card

# ------------------------------------------------------------ open: https
HTTPS_URL="https://example.com/muse-e2e"
# Only the tap-and-assert leg depends on a VIEW handler existing on the
# image; the result contract does not.
handler=""
for p in $(adb_e shell pm list packages 2>/dev/null | tr -d '\r' | sed 's/package://' | grep -E '^(com.android.chrome|org.chromium|com.android.browser|com.google.android.apps.chrome|org.mozilla)' || true); do
    handler="$p"; break
done
run_command open "{\"uri\": \"$HTTPS_URL\"}"
sleep 8
scroll_to_cards
e2e_wait_text "$HTTPS_URL" 20
e2e_wait_text "fallback_notification" 20
e2e_wait_text "Command: open" 10
e2e_screenshot 06-open-https

if [ -n "$handler" ]; then
    clear_fallbacks
    run_command open "{\"uri\": \"$HTTPS_URL\"}"
    sleep 8
    scroll_to_cards
    e2e_wait_text "$HTTPS_URL" 20
    e2e_wait_text "fallback_notification" 20
    e2e_wait_text "Command: open" 10
    e2e_screenshot 06-open-https
    # Chrome's first-run flow consumes the VIEW intent (its own activity
    # lands in the stack, not one carrying the URL), so accept the URL or
    # the https handler itself as launch proof.
    tap_fallback_notification "example.com/muse-e2e|chrome" && e2e_screenshot 06b-uri-opened
else
    echo "scenario: no https VIEW handler on this image, tap leg skipped (contract asserted above)" >&2
fi

# ------------------------------------------------- intent with typed extras
# Settings opens deterministically on any image; the typed extras
# (string, int, bool, string array, int array) ride the same intent the
# unit tests assert byte-for-byte.
INTENT_PARAMS='{"action": "android.settings.SETTINGS", "extras": {"from_muse": {"t": "s", "v": "e2e"}, "attempt": {"t": "i", "v": 7}, "enable": {"t": "b", "v": true}, "tags": {"t": "sa", "v": ["alpha", "beta"]}, "levels": {"t": "ia", "v": [1, 2]}}}'
clear_fallbacks
run_command intent "$INTENT_PARAMS"
sleep 8
scroll_to_cards
e2e_wait_text "Command: intent" 20
e2e_wait_text "fallback_notification" 20
e2e_screenshot 07-intent-typed-extras

# Settings lands on SettingsHomepageActivity on API 35, match the package.
tap_fallback_notification "com.android.settings/" && e2e_screenshot 07b-settings-opened

# Settings is foreground; bring the app back and prove it is front and the
# process lived. The column may sit scrolled (title pruned from dumps), so
# check foreground by activity record, not by a dump node.
e2e_launch "$PKG/.MainActivity"
sleep 2
adb_e shell "dumpsys activity activities | grep topResumedActivity | grep -q com.connor.muse_launcher" \
    || { echo "e2e: app did not come back to the front" >&2; exit 1; }
adb_e shell pidof "$PKG" >/dev/null || { echo "e2e: app process died" >&2; exit 1; }
echo "scenario: OK"
