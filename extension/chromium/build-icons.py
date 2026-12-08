# Generates icons/icon{16,32,48,128}.png (a key on a ring, white on teal). Run: python3 extension/chromium/build-icons.py   (needs Pillow)
from PIL import Image, ImageDraw
import os

S = 1024  # drawn large, scaled down for smooth edges
img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
d = ImageDraw.Draw(img)
d.rounded_rectangle((0, 0, S - 1, S - 1), radius=int(S * 0.22), fill=(11, 94, 87, 255))
white = (255, 255, 255, 255)
cx, cy, r, w = int(S * 0.34), int(S * 0.5), int(S * 0.20), int(S * 0.085)
d.ellipse((cx - r, cy - r, cx + r, cy + r), outline=white, width=w)           # the ring (bow of the key)
sx0, sx1, sh = cx + r - w // 2, int(S * 0.84), int(S * 0.085)
d.rectangle((sx0, cy - sh // 2, sx1, cy + sh // 2), fill=white)                # the shaft
for tx in (int(S * 0.62), int(S * 0.76)):                                       # two teeth
    d.rectangle((tx, cy, tx + int(S * 0.07), cy + int(S * 0.17)), fill=white)
here = os.path.join(os.path.dirname(os.path.abspath(__file__)), "icons")
os.makedirs(here, exist_ok=True)
for n in (16, 32, 48, 128):
    img.resize((n, n), Image.LANCZOS).save(os.path.join(here, f"icon{n}.png"), optimize=True)
print("wrote", sorted(os.listdir(here)))
