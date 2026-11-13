#!/usr/bin/env bash
# muse_launcher: both fold postures + fold/unfold cycling.
#
# Needs the real-device-profile fold AVD (two displays, posture support):
#   the e2e runner muse_launcher 02-fold --avd muse-launcher-e2e-fold
# On the standard phone AVD (no posture support) this scenario skips.
#
# The single-column status screen must render fully on the near-square
# unfolded inner display (2076x2152) and the narrow folded cover (1080x2424),
# with no status-bar overlap and all sections present, and survive two
# fold/unfold cycles without losing state or breaking layout.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:?}"
note() { echo "scenario: $*" >&2; }

# Clean start: a prior failed run may leave overrides stuck.
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm clear "$PKG" >/dev/null
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.BLUETOOTH_ADVERTISE >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.BLUETOOTH_CONNECT >/dev/null 2>&1 || true

# Skip on non-foldable AVDs (no posture support there).
STATE=$(adb_e shell cmd device_state print-state 2>/dev/null | tr -dc '0-9')
if [ -z "$STATE" ]; then
    note "no foldable posture on this AVD, skipping (run with --avd muse-launcher-e2e-fold)"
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

# Status header, grants checklist, and pair card. The footer brings Pair
# and Last command on screen; scrolling back to the title returns to the
# top for the next posture.
shot_surfaces() { # LABEL
    local label="$1"
    # The title is the topmost node. After a fold the column can sit with
    # the title scrolled off and absent from the dump, while Start service
    # is still visible, scrolling to the button then never reveals it.
    e2e_scroll_up_to_text "Muse Launcher" 10
    e2e_wait_text "Muse Launcher" 20
    e2e_wait_text "Session" 10
    e2e_wait_text "Grants" 10
    e2e_screenshot_matching_display "${label}-status"
    e2e_scroll_to_text "Battery: Unrestricted" 12
    e2e_wait_text "Nearby devices" 10
    e2e_wait_text "Draw over other apps" 10
    e2e_wait_text "Full-screen navigation notifications" 10
    e2e_screenshot_matching_display "${label}-grants"
    e2e_scroll_to_text "Send code" 12
    e2e_wait_text "Email or phone" 10
    e2e_screenshot_matching_display "${label}-signin"
    e2e_scroll_to_text "One command only: navigate. No shell, file or generic commands are exposed to Muse." 12
    e2e_wait_text "SDK token configured" 120
    e2e_wait_text "Save token" 10
    e2e_wait_text "Pair (opens 10 min window)" 10
    e2e_wait_text "None yet" 10
    e2e_screenshot_matching_display "${label}-pair"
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
    if e2e_text_on_screen "Muse Launcher"; then
        break
    fi
    sleep 2
    [ "$i" = 45 ] && { echo "e2e: timed out waiting for Muse Launcher" >&2; exit 1; }
done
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
e2e_screenshot_matching_display "07-folded-service"
adb_e shell pidof "$PKG" >/dev/null || { echo "e2e: app process died after fold with service up" >&2; exit 1; }

# Debug navigate still resolves "work" after the posture churn. Overlay is
# not granted, so the result is the fallback notification.
adb_e emu unfold >/dev/null 2>&1
sleep 3
adb_e shell am start -n "$PKG/.MainActivity" -e debug_navigate work
sleep 2
e2e_scroll_to_text "One command only: navigate. No shell, file or generic commands are exposed to Muse." 12
e2e_wait_text "1 Infinite Loop" 30
e2e_wait_text "fallback_notification" 20
e2e_screenshot_matching_display "08-unfolded-navigate"
sleep 8
e2e_scroll_up_to_text "Stop service" 10
e2e_tap_text "Stop service"
for i in $(seq 1 20); do
    adb_e shell "dumpsys notification --noredact" | tr -d '\r' | grep -q 'pkg=com.connor.muse_launcher user=.* id=1 ' || break
    sleep 1
    [ "$i" = 20 ] && { echo "e2e: session notification did not clear after stop" >&2; exit 1; }
done
e2e_wait_text "Start service" 15

# Pairing window, not a completed pair. Needs a Muse agent app to finish.
adb_e shell svc bluetooth enable >/dev/null 2>&1 || true
for i in $(seq 1 20); do
    [ "$(adb_e shell settings get global bluetooth_on | tr -d '\r')" = "1" ] && break
    sleep 1
done
e2e_scroll_to_text "Pair (opens 10 min window)" 12
e2e_tap_text "Pair (opens 10 min window)"
# On the near-square inner display the status line sits under the button
# and Compose drops it until the footer is back on screen.
for i in $(seq 1 20); do
    e2e_scroll_to_text "One command only: navigate. No shell, file or generic commands are exposed to Muse." 4 || true
    if e2e_text_on_screen "Advertising as"; then
        break
    fi
    sleep 1
    [ "$i" = 20 ] && { echo "e2e: pairing window did not advertise" >&2; exit 1; }
done
e2e_screenshot_matching_display "09-pairing-window"

adb_e shell pidof "$PKG" >/dev/null || { echo "e2e: app process died" >&2; exit 1; }
echo "scenario: OK"
