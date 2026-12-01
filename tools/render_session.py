"""Render a recorded prayer (from the test build) as a video with the tracking drawn on top.

Usage:  python tools/render_session.py <session folder>   (contains frames.bin + meta.csv)
Writes <session folder>/<name>.mp4

Left: what the front camera saw (upright), face box + tracking points.
Right: what the app concluded: state, view-blocked meter, face size, sujood count, rak'ah,
events as they happen, and a timeline of the view signal.
"""
import csv
import os
import struct
import sys

import cv2
import numpy as np

session = sys.argv[1].rstrip("\\/")
name = os.path.basename(session)

# ---- read meta + events ----
rows, events = [], []
with open(os.path.join(session, "meta.csv"), encoding="utf-8") as fh:
    lines = fh.read().splitlines()
header = lines[0].split(",")
for line in lines[1:]:
    if line.startswith("#"):
        _, t, *text = line.split(" ")
        events.append((int(t), " ".join(text)))
    elif line.strip():
        rows.append(dict(zip(header, next(csv.reader([line])))))

# ---- read frames ----
frames = []
with open(os.path.join(session, "frames.bin"), "rb") as fh:
    while True:
        n = fh.read(4)
        if len(n) < 4:
            break
        size = struct.unpack(">i", n)[0]
        data = fh.read(size)
        if len(data) < size:
            break
        frames.append(data)
count = min(len(frames), len(rows))
if count == 0:
    sys.exit("no frames recorded")
print(f"{count} frames, {len(events)} events")

t0 = int(rows[0]["t"])
times = [int(r["t"]) for r in rows[:count]]
views = [float(r["view"]) for r in rows[:count]]
duration = (times[-1] - t0) / 1000 or 1
FPS = 12
SCALE = 2                      # draw the camera image 2x bigger
CAM_W, CAM_H = 240 * SCALE, 320 * SCALE    # upright frame (rotated 90 or 270)
PANEL_W = 420
OUT_W, OUT_H = CAM_W + PANEL_W, max(CAM_H, 640)

def upright(img, rot):
    if rot == 90: return cv2.rotate(img, cv2.ROTATE_90_CLOCKWISE)
    if rot == 180: return cv2.rotate(img, cv2.ROTATE_180)
    if rot == 270: return cv2.rotate(img, cv2.ROTATE_90_COUNTERCLOCKWISE)
    return img

def parse_faces(s):
    out = []
    for part in filter(None, s.split("|")):
        box, _, pts = part.partition("/")
        l, t, r, b = map(float, box.split(":"))
        points = [tuple(map(float, p.split(":"))) for p in filter(None, pts.split(";"))]
        out.append(((l, t, r, b), points))
    return out

def text(img, s, xy, scale=0.6, color=(220, 220, 220), thick=1):
    cv2.putText(img, s, xy, cv2.FONT_HERSHEY_SIMPLEX, scale, color, thick, cv2.LINE_AA)

out_path = os.path.join(session, name + ".mp4")
vw = cv2.VideoWriter(out_path, cv2.VideoWriter_fourcc(*"mp4v"), FPS, (OUT_W, OUT_H))

j = 0
total_out = int(duration * FPS) + 1
for k in range(total_out):
    now = t0 + k * 1000 / FPS
    while j + 1 < count and times[j + 1] <= now:
        j += 1
    r = rows[j]
    rot = int(r["rot"])
    gray = cv2.imdecode(np.frombuffer(frames[j], np.uint8), cv2.IMREAD_GRAYSCALE)
    cam = upright(gray, rot)
    s = min(CAM_W / cam.shape[1], CAM_H / cam.shape[0])      # fit any orientation
    cam = cv2.cvtColor(cv2.resize(cam, (int(cam.shape[1] * s), int(cam.shape[0] * s))), cv2.COLOR_GRAY2BGR)

    for (l, t, rr, b), pts in parse_faces(r["faces"]):
        cv2.rectangle(cam, (int(l * s), int(t * s)), (int(rr * s), int(b * s)), (80, 220, 80), 2)
        for (x, y) in pts:
            cv2.circle(cam, (int(x * s), int(y * s)), 4, (60, 200, 255), -1)
    # The app tries 4 rotations to find a face; turn the picture back to the camera's
    # fixed orientation so the video doesn't flip around when no face is visible.
    back = (rot - int(r.get("base", rot))) % 360
    cam = upright(cam, (360 - back) % 360)
    s2 = min(CAM_W / cam.shape[1], CAM_H / cam.shape[0], 1.0)
    if s2 < 1.0:
        cam = cv2.resize(cam, (int(cam.shape[1] * s2), int(cam.shape[0] * s2)))

    frame = np.full((OUT_H, OUT_W, 3), (20, 14, 10), np.uint8)
    ch, cw = cam.shape[:2]
    oy = (OUT_H - ch) // 2
    frame[oy:oy + ch, (CAM_W - cw) // 2:(CAM_W - cw) // 2 + cw] = cam

    # ---- panel ----
    x0 = CAM_W + 20
    sec = (times[j] - t0) / 1000
    down = r["state"] == "DOWN"
    text(frame, f"{name}", (x0, 30), 0.5, (150, 150, 150))
    text(frame, f"time {int(sec // 60):02d}:{sec % 60:04.1f}", (x0, 60))
    text(frame, "SUJOOD (down)" if down else "up", (x0, 100), 0.9, (80, 80, 255) if down else (200, 200, 200), 2)
    text(frame, f"rak'ah on screen: {r['rakah']}", (x0, 140), 0.8, (255, 210, 120), 2)
    text(frame, f"sujood counted: {r['sujood']}", (x0, 172))
    text(frame, f"armed: {r['armed']}   sitting: {r['sitting']}", (x0, 200), 0.55)
    face = float(r["face"])
    text(frame, f"face size: {face:.2f}" + ("" if face > 0 else "  (no face)"), (x0, 228), 0.55)

    # view-blocked meter: 1 = clear view, 0 = fully blocked by your body
    v = max(0.0, min(1.0, float(r["view"])))
    text(frame, "view (1 = clear, 0 = blocked)", (x0, 262), 0.5, (160, 160, 160))
    cv2.rectangle(frame, (x0, 272), (x0 + 360, 292), (60, 60, 60), 1)
    cv2.rectangle(frame, (x0, 272), (x0 + int(360 * v), 292), (80, 80, 255) if v < 0.35 else (200, 160, 80), -1)
    for thr, col in ((0.35, (80, 80, 255)), (0.55, (80, 200, 255))):
        xx = x0 + int(360 * thr); cv2.line(frame, (xx, 268), (xx, 296), col, 1)

    # recent events
    text(frame, "events", (x0, 330), 0.5, (160, 160, 160))
    recent = [e for e in events if e[0] <= times[j]][-6:]
    for i, (et, etext) in enumerate(reversed(recent)):
        age = (times[j] - et) / 1000
        col = (120, 255, 120) if age < 1.5 else (150, 150, 150)
        text(frame, f"{(et - t0) / 1000:6.1f}s  {etext[:34]}", (x0, 356 + i * 24), 0.48, col)
    if recent and (times[j] - recent[-1][0]) < 1200 and "sujood" in recent[-1][1]:
        cv2.rectangle(frame, (4, 4), (CAM_W - 4, OUT_H - 4), (120, 255, 120), 4)

    # timeline of the view signal (whole prayer), with a cursor
    gx, gy, gw, gh = x0, OUT_H - 110, 360, 80
    cv2.rectangle(frame, (gx, gy), (gx + gw, gy + gh), (60, 60, 60), 1)
    pts = [(gx + int(gw * (t - t0) / 1000 / duration), gy + gh - int(gh * max(0, min(1, vv))))
           for t, vv in zip(times, views)]
    cv2.polylines(frame, [np.array(pts, np.int32)], False, (200, 160, 80), 1)
    for et, etext in events:
        if "sujood" in etext:
            ex = gx + int(gw * (et - t0) / 1000 / duration); cv2.line(frame, (ex, gy), (ex, gy + 10), (120, 255, 120), 2)
    cx = gx + int(gw * sec / duration); cv2.line(frame, (cx, gy), (cx, gy + gh), (255, 255, 255), 1)

    vw.write(frame)

vw.release()
print(f"wrote {out_path}  ({total_out} frames, {duration:.0f} s)")
