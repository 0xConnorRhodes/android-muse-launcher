#!/usr/bin/env bash
# muse_launcher: both fold postures + fold/unfold cycling.
#
# Needs the real-device-profile fold AVD (two displays, posture support):
#   the e2e runner muse_launcher 02-fold --avd muse-launcher-e2e-fold
# On the standard phone AVD (no posture support) this scenario skips.
#
# The single-column status screen must render fully on the near-square
# unfolded inner display (2076x2152) and the narrow folded cover (1080x2424),
# with a legible status bar (dark icons), no status-bar overlap and all
# sections present, and survive two fold/unfold cycles without losing the
# sign-in code step (same in-memory auth session) or breaking layout.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:?}"
note() { echo "scenario: $*" >&2; }

# Clean start: a prior failed run may leave overrides stuck.
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm clear "$PKG" >/dev/null
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

# Skip on non-foldable AVDs (no posture support there). print-state alone
# is NOT a foldability test, a plain phone AVD answers state 0 (DEFAULT);
# gate on the -fold AVD name too (fold-avd-created-without-device-profile.md).
AVD_NAME=$(adb emu avd name 2>/dev/null | head -1 | tr -d '\r')
STATE=$(adb_e shell cmd device_state print-state 2>/dev/null | tr -dc '0-9')
if [ -z "$STATE" ] || ! echo "$AVD_NAME" | grep -q -- '-fold'; then
    note "no foldable posture on this AVD ($AVD_NAME), skipping (run with --device-class fold)"
    exit 0
fi

# Screenshot the display the app is ON (see podcasts/30-fold-queue-icon.sh):
# while folded plain screencap grabs a stale display-0 buffer.
e2e_screenshot_matching_display() { # NAME
    local name="$1" want f
    want=$(adb_e shell wm size | tr -dc '0-9x' | head -c 12)
    adb_e shell "rm -f /data/local/tmp/e2e_cap*.png" >/dev/null 2>&1 || true
    for d in $(adb_e shell dumpsys SurfaceFlinger --display-id 2>/dev/null \
        | grep -oE 'Display [0-9]+' | grep -oE '[0-9]+'); do
        adb_e shell screencap -d "$d" -p "/data/local/tmp/e2e_cap-$d.png" >/dev/null 2>&1 || true
    done
    for f in $(adb_e shell "ls /data/local/tmp/e2e_cap*.png 2>/dev/null" | tr -d '\r'); do
        adb_e pull "$f" "$E2E_OUT/$(basename "$f")" >/dev/null 2>&1 || true
    done
    python3 - "$E2E_OUT" "$want" "$name" <<'PY'
import os, struct, sys
out, want, name = sys.argv[1], sys.argv[2], sys.argv[3]
wx, wy = map(int, want.split("x"))
match = None
for fn in sorted(os.listdir(out)):
    if not (fn.startswith("e2e_cap-") and fn.endswith(".png")):
        continue
    p = os.path.join(out, fn)
    with open(p, "rb") as f:
        head = f.read(24)
    if not head.startswith(b"\x89PNG"):
        continue
    w, h = struct.unpack(">II", head[16:24])
    if (w, h) == (wx, wy):
        match = p
        break
if not match:
    sys.exit(f"no display screenshot matches {want}")
os.replace(match, os.path.join(out, name + ".png"))
PY
    adb_e shell "rm -f /data/local/tmp/e2e_cap*.png" >/dev/null 2>&1 || true
    [ -f "$E2E_OUT/$name.png" ]
}

# Session key of the planted code step ("sign-in-session <waterfall id>").
session_key() {
    e2e_dump | grep -oE 'sign-in-session [^" ]*' | head -1 | sed 's/^sign-in-session //'
}

# Status header, grants checklist, sign-in code step, Last command card.
# The footer brings Last command on screen; scrolling back to the title
# returns to the top for the next posture. Every posture re-checks the
# light-status-bar appearance, the code step, and the session key.
EXPECT_KEY=""
shot_surfaces() { # LABEL
    local label="$1" key
    # The title is the topmost node. After a fold the column can sit with
    # the title scrolled off and absent from the dump, while Start service
    # is still visible, scrolling to the button then never reveals it.
    e2e_scroll_up_to_text "Muse Launcher" 10
    e2e_wait_text "Muse Launcher" 20
    e2e_wait_text "Session" 10
    e2e_wait_text "Grants" 10
    appearance=$(adb_e shell dumpsys window 2>/dev/null | tr -d '\r' | grep -m1 'AppearanceRegion{LIGHT_STATUS_BARS' || true)
    echo "$appearance" | grep -q 'LIGHT_STATUS_BARS' ||
        { echo "e2e: $label, status bar not in light (dark icons) appearance: $appearance" >&2; exit 1; }
    e2e_screenshot_matching_display "${label}-status"
    e2e_assert_status_bar_legible "$E2E_OUT/${label}-status.png" "$label"
    e2e_scroll_to_text "Battery: Unrestricted" 12
    e2e_wait_text "Draw over other apps" 10
    e2e_wait_text "Full-screen navigation notifications" 10
    e2e_screenshot_matching_display "${label}-grants"
    e2e_scroll_to_text "Commands: navigate, open, intent, places_list, places_set, places_delete. No shell, file or generic commands are exposed to Muse." 12
    e2e_wait_text "SDK token configured" 120
    e2e_wait_text "None yet" 10
    # Last command card + Places card (seeded home/work/church in v7).
    e2e_screenshot_matching_display "${label}-cards"
    # The code step must still be the code step, same session.
    e2e_wait_text "Code" 10
    key=$(session_key)
    [ -n "$key" ] || { echo "e2e: $label, no sign-in-session key on the code step" >&2; exit 1; }
    if [ -z "$EXPECT_KEY" ]; then
        EXPECT_KEY="$key"
    elif [ "$key" != "$EXPECT_KEY" ]; then
        echo "e2e: $label, session key changed ('$EXPECT_KEY' -> '$key')" >&2
        exit 1
    fi
    e2e_screenshot_matching_display "${label}-signin-code"
    e2e_scroll_up_to_text "Muse Launcher" 10
    adb_e shell pidof "$PKG" >/dev/null || { echo "e2e: app process died during $label" >&2; exit 1; }
    note "$label OK ($(adb_e shell wm size | tr -d '\r' | sed -n 's/.*: \([0-9]*x[0-9]*\).*/\1/p' | tail -1))"
}

e2e_launch "$PKG/.MainActivity"
# pm clear forces a cold start. Chaquopy's first load delays the first
# frame; scrolling before the title exists swipes the launcher instead.
# A System UI ANR on a loaded emulator covers the window; tap Wait and
# keep looking. Close app would kill the system UI, not our activity.
for i in $(seq 1 45); do
    if e2e_text_on_screen "System UI isn't responding"; then
        e2e_tap_text "Wait" || true
        sleep 2
    fi
    # Cold-boot environment flake: the wireless-debugging network prompt
    # covers the window on a fresh emulator boot.
    if e2e_text_on_screen "Allow wireless debugging on this network"; then
        e2e_tap_text "Allow" || true
        sleep 2
    fi
    if e2e_text_on_screen "Muse Launcher"; then
        break
    fi
    sleep 2
    [ "$i" = 45 ] && { echo "e2e: timed out waiting for Muse Launcher" >&2; exit 1; }
done

# v5: plant the in-memory auth session (no network, no real OTP) and sit
# on the code entry step. debug_sign_in_code only plants on a fresh
# activity; the fold cycles below recreate via configuration change.
if e2e_text_on_screen "Pair with Bluetooth"; then
    echo "e2e: Pair with Bluetooth card still on screen" >&2
    exit 1
fi
adb_e shell am start -n "$PKG/.MainActivity" --ez debug_sign_in_code true
e2e_wait_text "Code" 30
[ -n "$(session_key)" ] || { echo "e2e: planted session missing" >&2; exit 1; }

shot_surfaces "01-unfolded"

# Two full fold/unfold cycles. Inset bugs pass a single static shot and
# drift on the later cycle, so re-screenshot every posture.
adb_e emu fold >/dev/null 2>&1
sleep 3
shot_surfaces "02-folded"
adb_e emu unfold >/dev/null 2>&1
sleep 3
shot_surfaces "03-unfolded"
adb_e emu fold >/dev/null 2>&1
sleep 3
shot_surfaces "04-folded"
adb_e emu unfold >/dev/null 2>&1
sleep 3
shot_surfaces "05-unfolded"

# Service + notification in both postures. Token is configured; not paired.
e2e_scroll_to_text "Start service" 12
e2e_tap_text "Start service"
e2e_wait_text "unpaired" 120
e2e_wait_text "Stop service" 30
adb_e shell "dumpsys notification --noredact | grep -m1 'com.connor.muse_launcher'" >/dev/null ||
    { echo "e2e: no session notification posted (unfolded)" >&2; exit 1; }
e2e_screenshot_matching_display "06-unfolded-service"
adb_e emu fold >/dev/null 2>&1
sleep 3
e2e_wait_text "unpaired" 20
e2e_wait_text "Stop service" 15
adb_e shell "dumpsys notification --noredact | grep -m1 'com.connor.muse_launcher'" >/dev/null ||
    { echo "e2e: session notification gone after fold" >&2; exit 1; }
# The code step must survive the fold with the service up, too.
e2e_wait_text "Code" 15
key=$(session_key)
[ "$key" = "$EXPECT_KEY" ] || { echo "e2e: session key changed after fold ('$EXPECT_KEY' -> '$key')" >&2; exit 1; }
e2e_screenshot_matching_display "07-folded-service"
adb_e shell pidof "$PKG" >/dev/null || { echo "e2e: app process died after fold with service up" >&2; exit 1; }

# Debug navigate still resolves "work" after the posture churn. Overlay is
# not granted, so the result is the fallback notification.
adb_e emu unfold >/dev/null 2>&1
sleep 3
adb_e shell am start -n "$PKG/.MainActivity" -e debug_navigate work
sleep 2
e2e_scroll_to_text "Commands: navigate, open, intent, places_list, places_set, places_delete. No shell, file or generic commands are exposed to Muse." 12
e2e_wait_text "1 Infinite Loop" 30
e2e_wait_text "fallback_notification" 20
e2e_screenshot_matching_display "08-unfolded-navigate"

# v7: places_set lands on the Places card in the unfolded posture...
adb_e shell "am start -n $PKG/.MainActivity --es debug_command places_set --es debug_params '{\"name\": \"gym\", \"query\": \"1 Market St, San Francisco, CA 94105\"}'"
sleep 2
e2e_scroll_to_text "Commands: navigate, open, intent, places_list, places_set, places_delete. No shell, file or generic commands are exposed to Muse." 12
e2e_wait_text "gym →" 20
e2e_screenshot_matching_display "09-unfolded-places"
# ...and the folded posture shows the same cards with the place set.
adb_e emu fold >/dev/null 2>&1
sleep 3
e2e_scroll_to_text "gym → 1 Market St, San Francisco, CA 94105" 12
e2e_wait_text "1 Market St" 15
e2e_wait_text "fallback_notification" 15
e2e_screenshot_matching_display "10-folded-places"
# Clean up the store so the scenario is repeatable.
adb_e shell "am start -n $PKG/.MainActivity --es debug_command places_delete --es debug_params '{\"name\": \"gym\"}'"
sleep 2
adb_e shell "run-as $PKG cat files/places.json" | grep -q "1 Market St" &&
    { echo "e2e: places_delete did not remove the place" >&2; exit 1; }
adb_e emu unfold >/dev/null 2>&1
sleep 3
sleep 8
e2e_scroll_up_to_text "Stop service" 10
e2e_tap_text "Stop service"
for i in $(seq 1 20); do
    adb_e shell "dumpsys notification --noredact" | tr -d '\r' | grep -q 'pkg=com.connor.muse_launcher user=.* id=1 ' || break
    sleep 1
    [ "$i" = 20 ] && { echo "e2e: session notification did not clear after stop" >&2; exit 1; }
done
e2e_wait_text "Start service" 15

adb_e shell pidof "$PKG" >/dev/null || { echo "e2e: app process died" >&2; exit 1; }
echo "scenario: OK"
