"""Build docs/social-preview.png (1280x640): the image shown when the repo link is shared."""
from PIL import Image, ImageDraw, ImageFont, ImageFilter

W, H = 1280, 640
BG = (4, 8, 20)
ACCENT = (112, 148, 214)

img = Image.new("RGB", (W, H), BG)
# soft glow behind the phones
glow = Image.new("L", (W, H), 0)
ImageDraw.Draw(glow).ellipse((700, 40, 1260, 600), fill=70)
glow = glow.filter(ImageFilter.GaussianBlur(120))
img.paste(Image.new("RGB", (W, H), (30, 45, 90)), (0, 0), glow)

def phone(path, height):
    shot = Image.open(path).convert("RGB")
    w = int(shot.width * height / shot.height)
    shot = shot.resize((w, height), Image.LANCZOS)
    mask = Image.new("L", (w, height), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, w - 1, height - 1), radius=26, fill=255)
    framed = Image.new("RGBA", (w + 12, height + 12), (0, 0, 0, 0))
    ImageDraw.Draw(framed).rounded_rectangle((0, 0, w + 11, height + 11), radius=32, fill=(40, 44, 56, 255))
    framed.paste(shot, (6, 6), mask)
    return framed

a = phone("docs/screenshots/night-blue.png", 540)
b = phone("docs/screenshots/adhkar.png", 540)
img.paste(b, (1010, 62), b)
img.paste(a, (760, 38), a)

logo = Image.open("docs/logo.png").convert("RGBA").resize((150, 150), Image.LANCZOS)
img.paste(logo, (80, 92), logo)

d = ImageDraw.Draw(img)
title = ImageFont.truetype("C:/Windows/Fonts/segoeuil.ttf", 76)
sub = ImageFont.truetype("C:/Windows/Fonts/segoeui.ttf", 32)
small = ImageFont.truetype("C:/Windows/Fonts/segoeuisl.ttf", 26)
d.text((80, 270), "Rak'ah Counter", font=title, fill=(225, 232, 245))
d.text((84, 372), "Never lose count of your rak'ahs.", font=sub, fill=ACCENT)
d.text((84, 430), "Your phone on the floor counts for you,", font=small, fill=(150, 160, 185))
d.text((84, 466), "quietly, with a dim Arabic numeral.", font=small, fill=(150, 160, 185))
d.text((84, 540), "Free  ·  Fully offline  ·  Open source  ·  Android", font=small, fill=(110, 120, 150))

img.save("docs/social-preview.png", optimize=True)
print("saved docs/social-preview.png")
