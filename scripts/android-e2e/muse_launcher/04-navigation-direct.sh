#!/usr/bin/env bash
# muse_launcher: navigation command opens Maps DIRECTLY (the 2026-11-20
# "navigate to church" incident).
#
# the agent's command must open the navigation activity with zero user
# intervention, no tap-to-launch fallback, and come back launched_direct.
# 03-commands only ever proves the fallback path (no overlay grant on the
# runner AVD); this scenario grants the draw-over-apps exemption and drives
# the launcher SERVICE seam (clock-intent-delivery.sh's harness: the exact
# posture of the Muse gadget session, no launcher activity in front).
#
# Legs, all through GadgetCommands.invoke via --es debug_command:
#   1. the exact intent payload the agent copies from
#      the payload doc (ACTION_VIEW + google.navigation:q=
#      + Maps pinned, no component/extras)  -> launched_direct, Maps foreground
#   2. navigate with a bare place name (church) -> launched_direct, Maps
#   3. navigate carrying a google.navigation: link (pass-through) -> launched_direct, Maps
#   4. navigate carrying a Maps directions URL -> launched_direct, Maps
#   5. overlay revoked: the same intent command reports
#      fallback_notification (the shade fallback exists; the direct-only
#      rule is about the GRANTED case, and the reason must say why the
#      direct start was skipped)
#
# The result JSON (logcat GadgetService:) is the delivery contract; the
# foreground check is dumpsys activity's ResumedActivity line. Maps must be
# present (google_apis image).
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:?}"
note() { echo "scenario: $*" >&2; }

adb_e shell pm list packages | tr -d '\r' > /tmp/nav-pkgs.txt || true
grep -q '^package:com.google.android.apps.maps$' /tmp/nav-pkgs.txt \
    || { echo "scenario: Google Maps missing from the AVD (needs the google_apis image)" >&2; exit 1; }

# ---------------------------------------------------------------- setup
adb_e root >/dev/null 2>&1 || true; sleep 2
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell settings put system screen_off_timeout 6000000 >/dev/null
adb_e shell svc power stayon true >/dev/null
adb_e shell input keyevent KEYCODE_WAKEUP >/dev/null
adb_e shell cmd statusbar collapse >/dev/null 2>&1 || true
# the direct-first path needs the draw-over-apps exemption (the phone holds
# it; that is what made the 2026-11-13 navigate-home delivery launched_direct)
adb_e shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow >/dev/null

fire_command() { # COMMAND PARAMS_JSON ; echoes the gadget result JSON
    adb_e logcat -c
    adb_e shell "am start-foreground-service -n $PKG/.GadgetService \
        --es debug_command '$1' --es debug_params '$2'" >/dev/null
    local i=0
    until adb_e logcat -d -s GadgetService:* 2>/dev/null | grep -o '{.*}' | grep -q status; do
        [ "$i" -lt 30 ] || { echo "scenario: gadget result never logged for $1" >&2; return 1; }
        sleep 1; i=$((i + 1))
    done
    adb_e logcat -d -s GadgetService:* 2>/dev/null | grep -oE '\{"ok".*\}' | tail -1
}

maps_foreground() { # wait for Maps to be the resumed activity
    local dump
    for i in $(seq 1 30); do
        dump=$(adb_e shell "dumpsys activity activities 2>/dev/null | grep -E 'ResumedActivity'" | tr -d '\r' || true)
        if echo "$dump" | grep -q com.google.android.apps.maps; then
            return 0
        fi
        sleep 1
    done
    adb_e shell "dumpsys activity activities 2>/dev/null | grep -E 'ResumedActivity|mFocusedApp'" | tr -d '\r' >&2
    e2e_screenshot maps-not-foreground || true
    return 1
}

assert_direct() { # RESULT COMMAND_LABEL
    echo "$1" | grep -q '"status":"launched_direct"' \
        || { echo "scenario: $2 did not report launched_direct: $1" >&2; exit 1; }
    echo "$1" | grep -q '"locked":false' || true
    note "$2: launched_direct"
}

CHURCH_Q="350%205th%20Ave%2C%20New%20York%2C%20NY%2010118"

# ------------------------- leg 1: the agent's exact intent payload (direct)
R=$(fire_command intent "{\"action\":\"android.intent.action.VIEW\",\"data\":\"google.navigation:q=$CHURCH_Q\",\"package\":\"com.google.android.apps.maps\"}")
assert_direct "$R" "intent navigation payload"
maps_foreground || { echo "scenario: Maps navigation activity did not open (intent payload)" >&2; exit 1; }
sleep 4   # let Maps paint (first frame can lag ResumedActivity by seconds)
e2e_screenshot 01-intent-navigation-maps
note "Maps foreground after intent navigation payload"
adb_e shell input keyevent KEYCODE_HOME >/dev/null; sleep 2

# ------------------- leg 2: navigate with a bare place name (direct too)
R=$(fire_command navigate '{"destination": "church"}')
assert_direct "$R" "navigate place name"
echo "$R" | grep -q '350 5th Ave' \
    || { echo "scenario: navigate result target lacks the resolved church address: $R" >&2; exit 1; }
maps_foreground || { echo "scenario: Maps did not open for navigate church" >&2; exit 1; }
sleep 4
e2e_screenshot 02-navigate-place-maps
adb_e shell input keyevent KEYCODE_HOME >/dev/null; sleep 2

# ---------------- leg 3: navigate carrying a google.navigation: link
R=$(fire_command navigate "{\"destination\": \"google.navigation:q=$CHURCH_Q\"}")
assert_direct "$R" "navigate google.navigation link"
maps_foreground || { echo "scenario: Maps did not open for the google.navigation link" >&2; exit 1; }
sleep 4
e2e_screenshot 03-navigate-navlink-maps
adb_e shell input keyevent KEYCODE_HOME >/dev/null; sleep 2

# ---------------------- leg 4: navigate carrying a directions URL
R=$(fire_command navigate '{"destination": "https://www.google.com/maps/dir/?api=1&destination=350+5th+Ave+New+York+NY"}')
assert_direct "$R" "navigate directions URL"
maps_foreground || { echo "scenario: Maps did not open for the directions URL" >&2; exit 1; }
sleep 4
e2e_screenshot 04-navigate-directions-url-maps
adb_e shell input keyevent KEYCODE_HOME >/dev/null; sleep 2

# ------- leg 5: no overlay grant -> fallback with the reason (honest)
adb_e shell appops set "$PKG" SYSTEM_ALERT_WINDOW default >/dev/null   # revoke
sleep 1
R=$(fire_command intent "{\"action\":\"android.intent.action.VIEW\",\"data\":\"google.navigation:q=$CHURCH_Q\",\"package\":\"com.google.android.apps.maps\"}")
echo "$R" | grep -q '"status":"fallback_notification"' \
    || { echo "scenario: revoked overlay should report fallback_notification: $R" >&2; exit 1; }
echo "$R" | grep -q 'no draw-over-apps grant' \
    || { echo "scenario: fallback result lost its reason: $R" >&2; exit 1; }
note "overlay revoked: fallback_notification with reason"

adb_e shell cmd statusbar collapse >/dev/null 2>&1 || true
note "all legs passed"
