"""Draw the app icon: Amiri Quran ١ with soft edges, a faint glow and edge particles."""
import random, sys, math
from PIL import Image, ImageDraw, ImageFont, ImageFilter, ImageChops

font_path, out_fg, out_legacy, out_preview = sys.argv[1:5]
S = 432                                   # adaptive icon foreground, 108dp @ xxxhdpi
COLOR = (112, 148, 214)
random.seed(7)

def glyph_mask(size_px):
    font = ImageFont.truetype(font_path, size_px)
    m = Image.new("L", (S, S), 0)
    d = ImageDraw.Draw(m)
    l, t, r, b = d.textbbox((0, 0), "١", font=font)
    d.text(((S - (r - l)) / 2 - l, (S - (b - t)) / 2 - t), "١", font=font, fill=255)
    return m

# grow the font until the glyph is ~225 px tall (inside the launcher's safe zone)
size = 200
while True:
    mask = glyph_mask(size)
    bb = mask.getbbox()
    if bb[3] - bb[1] >= 225: break
    size += 10

# soft core: slightly blurred edges
core = mask.filter(ImageFilter.GaussianBlur(2.2))
# faint glow around it
glow = mask.filter(ImageFilter.GaussianBlur(14)).point(lambda v: int(v * 0.55))

# particles drifting off the edge
edge = ImageChops.subtract(mask, mask.filter(ImageFilter.MinFilter(5)))
px = edge.load()
edge_pts = [(x, y) for y in range(S) for x in range(S) if px[x, y] > 128]
cx = sum(p[0] for p in edge_pts) / len(edge_pts); cy = sum(p[1] for p in edge_pts) / len(edge_pts)
parts = Image.new("L", (S, S), 0)
pd = ImageDraw.Draw(parts)
for _ in range(420):
    x, y = random.choice(edge_pts)
    ang = math.atan2(y - cy, x - cx) + random.uniform(-0.9, 0.9)
    dist = random.random() ** 1.7 * 46 + 2
    r = random.uniform(0.6, 2.2) * (1 - dist / 60)
    a = int(255 * (1 - dist / 50) * random.uniform(0.5, 1))
    if a <= 0 or r <= 0.3: continue
    qx, qy = x + math.cos(ang) * dist, y + math.sin(ang) * dist
    pd.ellipse((qx - r, qy - r, qx + r, qy + r), fill=a)
parts = parts.filter(ImageFilter.GaussianBlur(0.7))

alpha = ImageChops.lighter(ImageChops.lighter(core, glow), parts)
fg = Image.new("RGBA", (S, S), COLOR + (0,))
fg.putalpha(alpha)
fg.save(out_fg)

# legacy (Android 7 and older): black circle + the same mark, 192 px
leg = Image.new("RGBA", (S, S), (0, 0, 0, 0))
ImageDraw.Draw(leg).ellipse((0, 0, S - 1, S - 1), fill=(0, 0, 0, 255))
leg.alpha_composite(fg)
leg.resize((192, 192), Image.LANCZOS).save(out_legacy)

# preview as a launcher would show it (black circle), larger for checking
prev = Image.new("RGBA", (S, S), (40, 40, 44, 255))
circ = Image.new("RGBA", (S, S), (0, 0, 0, 0))
ImageDraw.Draw(circ).ellipse((20, 20, S - 21, S - 21), fill=(0, 0, 0, 255))
prev.alpha_composite(circ); prev.alpha_composite(fg)
prev.save(out_preview)
print("ok", len(edge_pts), "edge px")
