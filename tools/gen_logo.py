#!/usr/bin/env python3
"""Generate the app launcher icon (mipmap ic_launcher) from the logo design.

Logo design: rounded dark square (#0A0E14) + orange->red thermometer glyph.
"""
import os
from PIL import Image, ImageDraw

S = 512
OUT = "app/src/main/res"


def build_512():
    # vertical gradient: top #FF9100 (orange) -> bottom #FF5252 (red)
    g = Image.new("RGB", (S, S))
    for y in range(S):
        t = min(max(y / S, 0.0), 1.0)
        r, gg, bb = 0xFF, int(0x91 + (0x52 - 0x91) * t), int(0x00 + (0x52 - 0x00) * t)
        for x in range(S):
            g.putpixel((x, y), (r, gg, bb))
    bg = (10, 14, 20)
    mask = Image.new("L", (S, S), 0)
    d = ImageDraw.Draw(mask)
    d.polygon([(140, 140), (372, 140), (352, 400), (160, 400)], fill=255)  # body
    d.polygon([(186, 140), (326, 140), (256, 70)], fill=255)                # tip (touches body top)
    d.ellipse([192, 400, 320, 468], fill=255)                             # bulb (touches body bottom)
    out = Image.new("RGB", (S, S), bg)
    return Image.composite(g, out, mask)


def main():
    sizes = {
        "mdpi": 48,
        "hdpi": 72,
        "xhdpi": 96,
        "xxhdpi": 144,
        "xxxhdpi": 192,
    }
    os.makedirs(OUT, exist_ok=True)
    base = build_512()
    for d, s in sizes.items():
        d_ = os.path.join(OUT, f"mipmap-{d}")
        os.makedirs(d_, exist_ok=True)
        base.resize((s, s), Image.LANCZOS).save(os.path.join(d_, "ic_launcher.png"))
        print(f"mipmap-{d}/ic_launcher.png {s}x{s}")


if __name__ == "__main__":
    main()
