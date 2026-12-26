#!/usr/bin/env python3
"""Draws the app icons from the Chekium mark (app/src/views.ts, MARK) in the dark palette.

Run from mobile/: python3 tools/make-icons.py. Needs Pillow. Writes the iOS icon and the
Android launcher icons in place.
"""
from pathlib import Path
from PIL import Image, ImageDraw

PAGE = "#0f1413"
MARK_A = "#ecefec"
ACCENT = "#5cc2a6"
ROOT = Path(__file__).resolve().parent.parent
SS = 4  # supersampling


def mark(size: int, share: float, background: str | None) -> Image.Image:
    """The mark on a square of `size` px, filling `share` of its side."""
    big = size * SS
    img = Image.new("RGBA", (big, big), background or (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    unit = big * share / 56  # the mark spans 4..60 of its 64 grid
    off = (big - 56 * unit) / 2 - 4 * unit
    box = lambda x, y, w, h: [off + x * unit, off + y * unit, off + (x + w) * unit, off + (y + h) * unit]
    d.rounded_rectangle(box(4, 4, 36, 36), radius=9 * unit, fill=MARK_A)
    d.rounded_rectangle(box(24, 24, 36, 36), radius=9 * unit, fill=ACCENT)
    # Where the two squares overlap, the page shows through.
    d.rounded_rectangle(box(24, 24, 16, 16), radius=9 * unit, fill=PAGE, corners=(True, False, True, False))
    return img.resize((size, size), Image.LANCZOS)


def circle(img: Image.Image) -> Image.Image:
    big = img.size[0] * SS
    mask = Image.new("L", (big, big), 0)
    ImageDraw.Draw(mask).ellipse([0, 0, big - 1, big - 1], fill=255)
    out = img.copy()
    out.putalpha(mask.resize(img.size, Image.LANCZOS))
    return out


def main() -> None:
    ios = ROOT / "ios/App/App/Assets.xcassets/AppIcon.appiconset/AppIcon-512@2x.png"
    mark(1024, 0.54, PAGE).convert("RGB").save(ios)
    res = ROOT / "android/app/src/main/res"
    for name, px in {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}.items():
        folder = res / f"mipmap-{name}"
        legacy = mark(px, 0.56, PAGE)
        legacy.save(folder / "ic_launcher.png")
        circle(legacy).save(folder / "ic_launcher_round.png")
        # The adaptive foreground is 108dp with the middle 66dp always visible.
        mark(px * 108 // 48, 0.40, None).save(folder / "ic_launcher_foreground.png")
    print("icons written")


if __name__ == "__main__":
    main()
