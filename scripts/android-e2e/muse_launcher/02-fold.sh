#!/usr/bin/env bash
# muse_launcher: both fold postures + fold/unfold cycling.
#
# Needs the real-device-profile fold AVD (two displays, posture support):
#   the e2e runner muse_launcher 02-fold --avd muse-launcher-e2e-fold
# On the standard phone AVD (no posture support) this scenario skips.
#
# The single-column status screen must render fully on the near-square
# unfolded inner display (2076x2152) and the narrow folded cover (1080x2424),
# with no status-bar overlap and no cut-off controls, and survive two
# fold/unfold cycles. Service + navigate still work after the churn.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:?}"
note() { echo "scenario: $*" >&2; }

# Clean start: a prior failed run may leave overrides stuck.
adb_e shell wm size reset >/dev/null 2>&1 || true
adb_e shell wm density reset >/dev/null 2>&1 || true
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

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

assert_top_intact() { # LABEL
    local label="$1"
    e2e_wait_text "Muse Launcher" 20
    e2e_wait_text "Session" 10
    e2e_screenshot_matching_display "fold-$label"
    note "$label OK ($(adb_e shell wm size | tr -dc '0-9x' | head -c 12))"
}

e2e_launch "$PKG/.MainActivity"
assert_top_intact "unfolded-initial"

# Two full fold/unfold cycles, re-checking layout each time (inset and
# padding bugs are stateful; a single static posture proves little).
adb_e emu fold >/dev/null 2>&1
sleep 3
assert_top_intact "folded-1"
adb_e emu unfold >/dev/null 2>&1
sleep 3
assert_top_intact "unfolded-2"
adb_e emu fold >/dev/null 2>&1
sleep 3
assert_top_intact "folded-2"
adb_e emu unfold >/dev/null 2>&1
sleep 3
assert_top_intact "unfolded-final"

# Service + debug navigate still work after the posture churn.
e2e_tap_text "Start service"
e2e_wait_text "unpaired" 120

# Scroll to the bottom of the page for the Last command card.
for i in $(seq 1 10); do
    if e2e_text_on_screen "Last command"; then break; fi
    adb_e shell input swipe 1038 1600 1038 700 250
    sleep 1.2
done
e2e_wait_text "None yet" 15

adb_e shell am start -n "$PKG/.MainActivity" -e debug_navigate work
sleep 3
e2e_wait_text "1 Infinite Loop" 20
adb_e shell "dumpsys notification --noredact | grep -q 'Tap to navigate'" ||
    { echo "e2e: no fallback notification posted" >&2; exit 1; }
e2e_screenshot_matching_display "fold-unfolded-navigate"

adb_e shell pidof "$PKG" >/dev/null || { echo "e2e: app process died" >&2; exit 1; }
echo "scenario: OK"
