"""Replay a recorded prayer through the counting rules (a Python copy of SujoodTracker)
to check rule changes against real data before installing them.

Usage: python tools/replay_session.py <session folder> [expected_rakahs]
Note: meta.csv stores the app's already-smoothed 'view', so this is a close approximation.
"""
import csv, os, sys

session = sys.argv[1]
expected = int(sys.argv[2]) if len(sys.argv) > 2 else 4
with open(os.path.join(session, "meta.csv"), encoding="utf-8") as fh:
    lines = fh.read().splitlines()
header = lines[0].split(",")
rows = [dict(zip(header, next(csv.reader([l])))) for l in lines[1:] if l.strip() and not l.startswith("#")]
place_events = [int(l.split(" ")[1]) for l in lines[1:] if l.startswith("#") and "placed" in l]

BLOCK_K, CLEAR_K, SIT_RATIO, FACE_RECENT, SIT_ALERT = 0.70, 0.85, 1.6, 500, 2000
BLOCKED, CLEAR = 0.65, 0.80     # replaced by calibration
MAX_FACE, LEAN_FACE, SIT_MIN = 0.38, 0.30, 0.14
STAND_MS = 1000
MIN_SUJOOD_MS, DEPTH_K = 1250, 0.60     # a sujood must last this long and dip below DEPTH_K x standing view
dip_min = 1.0
stand_view = 0.9
SIT_RATIO = 1.4
t0 = int(rows[0]["t"])
state, view, suj, confirmed = "UP", 1.0, 0, 0
armed, calib_start, clear_since, calib_faces, stand_face = False, -1, -1, [], 0.11
calib_views = []
pending, down_since, last_face, stand_since = -1, 0, -1, -1
watch, watch_start, sit_since = False, 0, -1
log = lambda t, s: print(f"{(t - t0) / 1000:7.1f}s  {s}")

for r in rows:
    t, v_in, raw_face = int(r["t"]), float(r["view"]), float(r["face"])
    face = 0.0 if raw_face > MAX_FACE else raw_face      # bigger than any real face from the floor = false detection
    if any(abs(t - p) < 90 for p in place_events):
        armed, calib_start, clear_since, calib_faces = False, -1, -1, []
        log(t, "phone placed -> waiting to calibrate")
    if face > 0: last_face = t
    view = v_in            # meta.csv already holds the app's smoothed view
    if not armed:
        clear = view > 0.75
        if calib_start < 0:
            if clear:
                clear_since = t if clear_since < 0 else clear_since
                if t - clear_since >= 1500: calib_start = t
            else: clear_since = -1
            continue
        if not clear or raw_face > LEAN_FACE: calib_start, clear_since, calib_faces, calib_views = -1, -1, [], []; continue   # still leaning in: start over
        if 0 < face <= 0.2: calib_faces.append(face)
        calib_views.append(view)
        if t - calib_start >= 2500:
            if len(calib_faces) >= 4: stand_face = sorted(calib_faces)[len(calib_faces) // 2]
            stand_view = sorted(calib_views)[len(calib_views) // 2]
            BLOCKED, CLEAR = stand_view * BLOCK_K, stand_view * CLEAR_K
            armed = True; calib_views = []
            log(t, f"CALIBRATED standing face = {stand_face:.3f} ({len(calib_faces)} samples), standing view = {stand_view:.2f} -> sujood below {BLOCKED:.2f}")
        continue
    sitting = face > 0 and face >= max(stand_face * SIT_RATIO, SIT_MIN)
    standing = view > max(0.75, stand_view * 0.92) and (face == 0 or face < max(stand_face * 1.35, SIT_MIN))
    face_recent = last_face >= 0 and t - last_face < FACE_RECENT
    completed = suj // 2
    if state == "UP" and confirmed < completed and completed < expected:
        if standing:
            stand_since = t if stand_since < 0 else stand_since
            if t - stand_since >= STAND_MS:
                confirmed = completed; stand_since = -1
                log(t, "  stood up" + ("  -> tashahhud over, screen shows 3" if completed == 2 and expected > 2 else ""))
        else: stand_since = -1
    if state == "UP":
        if view < BLOCKED and not face_recent:
            pending = t if pending < 0 else pending
            if t - pending >= 400:
                state, down_since, pending, watch = "DOWN", pending, -1, False
                dip_min = view
                confirmed = completed
        else: pending = -1
        if watch:
            if t - watch_start > 12000 or confirmed >= completed: watch = False
            elif sitting:
                sit_since = t if sit_since < 0 else sit_since
                if t - sit_since >= SIT_ALERT: watch = False; log(t, "  !!! SIT WARNING (should stand)")
            else: sit_since = -1
    else:
        dip_min = min(dip_min, view)
        if view > CLEAR or face > 0:
            pending = t if pending < 0 else pending
            if t - pending >= 300:
                dur = pending - down_since; state, pending = "UP", -1
                if dur < MIN_SUJOOD_MS or dip_min > stand_view * DEPTH_K:
                    log(t, f"  (ignored dip: {dur / 1000:.1f}s, lowest view {dip_min:.2f})")
                if dur >= MIN_SUJOOD_MS and dip_min <= stand_view * DEPTH_K:
                    suj += 1
                    k = suj // 2
                    tash = suj % 2 == 0 and k == 2 and expected > 2
                    shown = "2 + tashahhud" if tash else str(min(k + 1, expected))
                    log(t, f"SUJOOD {suj}  -> screen shows {shown}" + ("  (prayer complete)" if k >= expected else ""))
                    if suj % 2 == 0 and not ((k == 2 and expected > 2) or k >= expected):
                        watch, watch_start, sit_since = True, t, -1
        else: pending = -1
print(f"total sujood: {suj}")
