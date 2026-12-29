#!/usr/bin/env python3
"""Builds the Android launcher icon and the Play Store icon from the artwork.

Android masks the icon to whatever shape the phone uses and only promises to
show the middle 61% of the canvas, so the ring is scaled to fit inside that.
The artwork's flat navy becomes the background layer; the foreground is the
artwork itself, faded out just past the ring's shadow so no edge can show.

Usage:  python3 Android/scripts/build_icons.py     (needs Pillow)
"""
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

ANDROID = Path(__file__).resolve().parent.parent
RES = ANDROID / "app/src/main/res"
SOURCE = Image.open(ANDROID.parent / "Resources/icon-source.png").convert("RGB")
# The ring's outer edge spans 70% of the artwork, off-centre by a few pixels.
RING_CENTRE = (637, 625)
RING_RADIUS = 436
# How much of the 108dp canvas the ring spans: 62 of the 66 always shown.
RING_SPAN = 62 / 108
DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}


def foreground(size: int) -> Image.Image:
    half = RING_RADIUS / RING_SPAN
    x, y = RING_CENTRE
    # The canvas reaches past the artwork; extend it with its own navy.
    side = int(half * 2)
    canvas = Image.new("RGB", (side, side), SOURCE.getpixel((8, 8)))
    canvas.paste(SOURCE, (int(half - x), int(half - y)))
    mask = Image.new("L", (side, side), 0)
    reach = RING_RADIUS * 1.18
    ImageDraw.Draw(mask).ellipse((half - reach, half - reach, half + reach, half + reach), fill=255)
    mask = mask.filter(ImageFilter.GaussianBlur(28))
    canvas.putalpha(mask)
    return canvas.resize((size, size), Image.LANCZOS)


for density, scale in DENSITIES.items():
    folder = RES / f"mipmap-{density}"
    folder.mkdir(parents=True, exist_ok=True)
    foreground(round(108 * scale)).save(folder / "ic_launcher_foreground.png", optimize=True)

colour = "#%02X%02X%02X" % SOURCE.getpixel((8, 8))
(RES / "values").mkdir(exist_ok=True)
(RES / "values/ic_launcher_background.xml").write_text(
    '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n'
    f'    <color name="ic_launcher_background">{colour}</color>\n</resources>\n'
)
store = ANDROID / "store"
store.mkdir(exist_ok=True)
SOURCE.resize((512, 512), Image.LANCZOS).save(store / "icon-512.png", optimize=True)
print("navy", colour)
