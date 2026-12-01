"""Turn a phone screen recording (demo.mp4) into docs/demo.gif.

Usage: python tools/make_demo_gif.py path/to/demo.mp4
Keeps the top 80% of the screen (prayer name + number), trims the still start/end,
and writes a looping GIF at 15 fps.
"""
import sys
import cv2
import numpy as np
from PIL import Image

src = sys.argv[1]
cap = cv2.VideoCapture(src)
fps = cap.get(cv2.CAP_PROP_FPS) or 30
frames = []
while True:
    ok, f = cap.read()
    if not ok:
        break
    frames.append(f)
cap.release()
print(f"{len(frames)} frames at {fps:.1f} fps")

# Find where the number changes (big difference in the center) to trim dead time.
h, w = frames[0].shape[:2]
center = lambda f: cv2.cvtColor(f[int(h * .3):int(h * .7), int(w * .2):int(w * .8)], cv2.COLOR_BGR2GRAY).astype(np.int16)
diffs = [0] + [int(np.abs(center(frames[i]) - center(frames[i - 1])).mean() * 100) for i in range(1, len(frames))]
active = [i for i, d in enumerate(diffs) if d > 30]
start = max(0, active[0] - int(fps * 0.8)) if active else 0
end = min(len(frames), active[-1] + int(fps * 1.2)) if active else len(frames)
print("transition frames:", active[:1], "...", active[-1:], f"-> using {start}..{end}")

step = max(1, round(fps / 15))
out = []
for f in frames[start:end:step]:
    crop = f[int(h * .04):int(h * .82), :]                       # name + number, skip slider
    img = Image.fromarray(cv2.cvtColor(crop, cv2.COLOR_BGR2RGB))
    img = img.resize((360, int(360 * img.height / img.width)), Image.LANCZOS)
    out.append(img.quantize(colors=128, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE))

# hold the last frame a bit before looping
durations = [int(1000 / 15)] * len(out)
durations[-1] = 1200
out[0].save("docs/demo.gif", save_all=True, append_images=out[1:], duration=durations, loop=0, optimize=True)
import os
print(f"docs/demo.gif: {len(out)} frames, {os.path.getsize('docs/demo.gif') / 1024:.0f} KB")
