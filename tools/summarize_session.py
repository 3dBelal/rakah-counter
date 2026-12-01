"""Print a compact timeline of a recorded prayer: per few seconds, the lowest 'view'
(0 = blocked), the biggest face, whether the app was DOWN, and the events."""
import csv, sys, os

session = sys.argv[1]
step = float(sys.argv[2]) if len(sys.argv) > 2 else 3.0
rows, events = [], []
with open(os.path.join(session, "meta.csv"), encoding="utf-8") as fh:
    lines = fh.read().splitlines()
header = lines[0].split(",")
for line in lines[1:]:
    if line.startswith("#"):
        _, t, *txt = line.split(" "); events.append((int(t), " ".join(txt)))
    elif line.strip():
        rows.append(dict(zip(header, next(csv.reader([line])))))
t0 = int(rows[0]["t"])
print(f"{len(rows)} frames over {(int(rows[-1]['t']) - t0) / 1000:.0f}s, armed at start: {rows[0]['armed']}")
for et, tx in events: print(f"  event {(et - t0) / 1000:6.1f}s  {tx}")
bins = {}
for r in rows:
    b = int((int(r["t"]) - t0) / 1000 // step)
    bins.setdefault(b, []).append(r)
print(" time   viewMin viewMax  faceMax  faces  down  armed  rot")
for b in sorted(bins):
    rs = bins[b]
    v = [float(r["view"]) for r in rs]; f = [float(r["face"]) for r in rs]
    nf = sum(1 for r in rs if r["faces"])
    print(f"{b * step:5.0f}s  {min(v):6.2f}  {max(v):6.2f}   {max(f):5.2f}   {nf:2d}/{len(rs):2d}  "
          f"{sum(r['state'] == 'DOWN' for r in rs):3d}   {rs[-1]['armed'][0]}     {rs[-1]['rot']}")
