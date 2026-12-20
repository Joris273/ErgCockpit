"""Erzeugt die PNG-Fallbacks des App-Symbols (mdpi bis xxxhdpi) aus derselben Geometrie
wie die Vektor-Dateien des Adaptive Icons.

Aufruf:  python tools/make_icons.py
Benötigt Pillow. Die Vektor-Dateien unter app/src/main/res/drawable bleiben die Quelle;
ändert sich dort die Form, müssen die Werte hier nachgezogen werden.
"""
from __future__ import annotations

import math
from pathlib import Path

from PIL import Image, ImageDraw

RES = Path(__file__).resolve().parent.parent / "app" / "src" / "main" / "res"
SIZES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
SUPERSAMPLE = 4

BACKGROUND_INNER = (27, 36, 48)
BACKGROUND_OUTER = (11, 14, 19)
ARC = (45, 212, 191)
LIMIT = (255, 138, 61)
LINE = (244, 247, 250)

# Geometrie im 108er-Raster des Adaptive Icons
CENTER = (54.0, 56.0)
RADIUS = 24.0
ARC_WIDTH = 5.0
ECG = [(36, 58), (44, 58), (47.5, 53), (51, 66), (55.5, 39), (59.5, 62), (62, 58), (72, 58)]
ECG_WIDTH = 3.4
# Altes Symbolformat zeigt nur die inneren 72 Einheiten
VISIBLE_FROM, VISIBLE_SIZE = 18.0, 72.0


def render(size: int, round_mask: bool) -> Image.Image:
    px = size * SUPERSAMPLE
    scale = px / VISIBLE_SIZE

    def pt(x: float, y: float) -> tuple[float, float]:
        return (x - VISIBLE_FROM) * scale, (y - VISIBLE_FROM) * scale

    # Hintergrund mit radialem Verlauf
    image = Image.new("RGB", (px, px), BACKGROUND_OUTER)
    pixels = image.load()
    cx, cy = pt(54, 46)
    reach = 70 * scale
    for y in range(px):
        for x in range(px):
            t = min(1.0, math.hypot(x - cx, y - cy) / reach)
            pixels[x, y] = tuple(round(a + (b - a) * t) for a, b in zip(BACKGROUND_INNER, BACKGROUND_OUTER))
    draw = ImageDraw.Draw(image)

    def dot(x: float, y: float, width: float, color: tuple[int, int, int]) -> None:
        px_x, px_y = pt(x, y)
        r = width * scale / 2
        draw.ellipse((px_x - r, px_y - r, px_x + r, px_y + r), fill=color)

    def arc(start_deg: float, end_deg: float, color: tuple[int, int, int]) -> None:
        x0, y0 = pt(CENTER[0] - RADIUS - ARC_WIDTH / 2, CENTER[1] - RADIUS - ARC_WIDTH / 2)
        x1, y1 = pt(CENTER[0] + RADIUS + ARC_WIDTH / 2, CENTER[1] + RADIUS + ARC_WIDTH / 2)
        draw.arc((x0, y0, x1, y1), start_deg, end_deg, fill=color, width=round(ARC_WIDTH * scale))
        for angle in (start_deg, end_deg):
            rad = math.radians(angle)
            dot(CENTER[0] + RADIUS * math.cos(rad), CENTER[1] + RADIUS * math.sin(rad), ARC_WIDTH, color)

    arc(150, 330, ARC)
    arc(345, 390, LIMIT)

    draw.line([pt(x, y) for x, y in ECG], fill=LINE, width=round(ECG_WIDTH * scale), joint="curve")
    for ex, ey in ECG:
        dot(ex, ey, ECG_WIDTH, LINE)

    # Maske: abgerundetes Quadrat oder Kreis
    mask = Image.new("L", (px, px), 0)
    mask_draw = ImageDraw.Draw(mask)
    if round_mask:
        mask_draw.ellipse((0, 0, px - 1, px - 1), fill=255)
    else:
        mask_draw.rounded_rectangle((0, 0, px - 1, px - 1), radius=px * 0.22, fill=255)
    result = Image.new("RGBA", (px, px), (0, 0, 0, 0))
    result.paste(image, (0, 0), mask)
    return result.resize((size, size), Image.LANCZOS)


def main() -> None:
    for density, size in SIZES.items():
        folder = RES / f"mipmap-{density}"
        folder.mkdir(parents=True, exist_ok=True)
        render(size, round_mask=False).save(folder / "ic_launcher.png", optimize=True)
        render(size, round_mask=True).save(folder / "ic_launcher_round.png", optimize=True)
        print(f"{density}: {size} px")


if __name__ == "__main__":
    main()
