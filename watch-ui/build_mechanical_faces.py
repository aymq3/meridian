#!/usr/bin/env python3
"""
Mechanical watchface generator for the 410x502 AMOLED SF32LB551 watch (KW333_MI).

Every element is drawn at 4x and reduced with LANCZOS. All drawing coordinates are in
display pixels relative to the dial centre (x right, y down), so hands and dials share
one coordinate system.

Outputs per face: dist/<NAME>.zip, previews/<NAME>_preview.png, and copies of both in
the Android app's assets/watchfaces/.

Usage: build_mechanical_faces.py [NAME ...]     (default: all faces)
"""

from __future__ import annotations

import math
import re
import shutil
import struct
import sys
import tempfile
import zipfile
from dataclasses import dataclass
from pathlib import Path

import numpy as np
from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

import pack_qjs

ROOT = Path(__file__).resolve().parent
DIST = ROOT / "dist"
PREVIEWS = ROOT / "previews"
ASSETS = ROOT.parent / "meridian-android/app/src/main/assets/watchfaces"

S = 4  # supersampling factor
W, H = 410, 502
CX, CY = 205, 251
CORNER = 108
THUMB_W, THUMB_H, THUMB_CORNER = 244, 300, 64
MAX_ZIP_BYTES = 650_000

CF_TRUE_COLOR = 4
CF_TRUE_COLOR_ALPHA = 5

PREVIEW_TIME = (10, 10, 32)
PREVIEW_DATE = "25"

FONTS = {
    "roman": ("noto/NotoSerifDisplay-Bold.ttf", "liberation/LiberationSerif-Bold.ttf", "TTF/DejaVuSerif-Bold.ttf"),
    "serif": ("noto/NotoSerif-Medium.ttf", "liberation/LiberationSerif-Regular.ttf", "TTF/DejaVuSerif.ttf"),
    "sans": ("noto/NotoSans-Medium.ttf", "liberation/LiberationSans-Regular.ttf", "TTF/OpenSans-Regular.ttf"),
    "sansbold": ("noto/NotoSans-Bold.ttf", "liberation/LiberationSans-Bold.ttf", "TTF/OpenSans-Bold.ttf"),
}


def font(kind: str, size: float) -> ImageFont.FreeTypeFont:
    """Load a font at `size` display pixels, scaled for supersampling."""
    for rel in FONTS[kind]:
        path = Path("/usr/share/fonts") / rel
        if path.exists():
            return ImageFont.truetype(str(path), round(size * S))
    raise FileNotFoundError(f"No font installed for '{kind}': {FONTS[kind]}")


# --------------------------------------------------------------------------- geometry


def direction(deg: float) -> tuple[float, float]:
    """Unit vector for a clock angle: 0 is 12 o'clock, clockwise."""
    t = math.radians(deg)
    return math.sin(t), -math.cos(t)


def rr_sdf(x: float, y: float, a: float, b: float, r: float) -> float:
    qx, qy = abs(x) - (a - r), abs(y) - (b - r)
    return math.hypot(max(qx, 0), max(qy, 0)) + min(max(qx, qy), 0) - r


def rr_ray(deg: float, a: float, b: float, r: float) -> tuple[float, float]:
    """Where a hand at `deg` crosses a rounded rectangle with half-size (a, b)."""
    dx, dy = direction(deg)
    lo, hi = 0.0, math.hypot(a, b)
    for _ in range(40):
        mid = (lo + hi) / 2
        if rr_sdf(dx * mid, dy * mid, a, b, r) < 0:
            lo = mid
        else:
            hi = mid
    return dx * lo, dy * lo


def rr_normal(x: float, y: float, a: float, b: float, r: float) -> float:
    """Clock angle of the outward normal at a point of a rounded rectangle."""
    e = 0.01
    nx = rr_sdf(x + e, y, a, b, r) - rr_sdf(x - e, y, a, b, r)
    ny = rr_sdf(x, y + e, a, b, r) - rr_sdf(x, y - e, a, b, r)
    return math.degrees(math.atan2(nx, -ny))


def rotate(pts, deg: float, x: float = 0, y: float = 0):
    """Rotate points clockwise by `deg`, then move them to (x, y)."""
    c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
    return [(x + px * c - py * s, y + px * s + py * c) for px, py in pts]


# --------------------------------------------------------------------------- drawing


class Mask:
    """Supersampled 8-bit coverage mask."""

    def __init__(self, canvas: "Canvas"):
        self.c = canvas
        self.im = Image.new("L", (canvas.w * S, canvas.h * S), 0)
        self.d = ImageDraw.Draw(self.im)

    def _pt(self, x: float, y: float) -> tuple[float, float]:
        return (x + self.c.ox) * S - 0.5, (y + self.c.oy) * S - 0.5

    def poly(self, pts, fill: int = 255) -> "Mask":
        self.d.polygon([self._pt(*p) for p in pts], fill=fill)
        return self

    def circle(self, x: float, y: float, r: float, fill: int = 255) -> "Mask":
        self.d.ellipse([self._pt(x - r, y - r), self._pt(x + r, y + r)], fill=fill)
        return self

    def rrect(self, x: float, y: float, a: float, b: float, r: float = 0, fill: int = 255) -> "Mask":
        """Rounded rectangle centred on (x, y) with half-size (a, b)."""
        self.d.rounded_rectangle([self._pt(x - a, y - b), self._pt(x + a, y + b)], radius=r * S, fill=fill)
        return self

    def ring(self, x, y, a, b, r, width) -> "Mask":
        self.rrect(x, y, a, b, r)
        return self.rrect(x, y, a - width, b - width, max(r - width, 0), fill=0)

    def line(self, p, q, width: float) -> "Mask":
        length = math.hypot(q[0] - p[0], q[1] - p[1])
        nx, ny = -(q[1] - p[1]) / length * width / 2, (q[0] - p[0]) / length * width / 2
        return self.poly([(p[0] + nx, p[1] + ny), (q[0] + nx, q[1] + ny), (q[0] - nx, q[1] - ny), (p[0] - nx, p[1] - ny)])

    def ray(self, deg: float, r0: float, r1: float, width: float, x: float = 0, y: float = 0) -> "Mask":
        dx, dy = direction(deg)
        return self.line((x + dx * r0, y + dy * r0), (x + dx * r1, y + dy * r1), width)

    def text(self, s, x, y, kind, size, angle=0.0, width=None, height=None, spacing=0.0) -> "Mask":
        """Text whose ink box is centred on (x, y), optionally stretched to width/height."""
        f = font(kind, size)
        advances = [f.getlength(ch) + spacing * S for ch in s]
        tile = Image.new("L", (int(sum(advances)) + 8 * S, int(size * S * 2)), 0)
        d, pen = ImageDraw.Draw(tile), 4.0 * S
        for ch, adv in zip(s, advances):
            d.text((pen, size * S * 0.25), ch, font=f, fill=255)
            pen += adv
        tile = tile.crop(tile.getbbox())
        if width or height:
            tile = tile.resize((round(width * S) if width else tile.width,
                                round(height * S) if height else tile.height), Image.LANCZOS)
        if angle % 360:
            tile = tile.rotate(-angle, Image.BICUBIC, expand=True)
        px, py = (x + self.c.ox) * S, (y + self.c.oy) * S
        full = Image.new("L", self.im.size, 0)
        full.paste(tile, (round(px - tile.width / 2), round(py - tile.height / 2)))
        self.im.paste(ImageChops.lighter(self.im, full))
        return self

    def arr(self) -> np.ndarray:
        return np.asarray(self.im, np.float32) / 255

    def blurred(self, radius: float, dx: float = 0, dy: float = 0) -> np.ndarray:
        im = self.im.filter(ImageFilter.GaussianBlur(radius * S))
        if dx or dy:
            im = ImageChops.offset(im, round(dx * S), round(dy * S))
        return np.asarray(im, np.float32) / 255


class Canvas:
    """Premultiplied float canvas at 4x, with its origin at (ox, oy) display pixels."""

    def __init__(self, w: int, h: int, ox: int, oy: int, bg=None):
        self.w, self.h, self.ox, self.oy = w, h, ox, oy
        self.rgb = np.zeros((h * S, w * S, 3), np.float32)
        self.a = np.zeros((h * S, w * S), np.float32)
        if bg is not None:
            self.rgb[:] = bg
            self.a[:] = 1
        self.x = ((np.arange(w * S, dtype=np.float32) + 0.5) / S - ox)[None, :]
        self.y = ((np.arange(h * S, dtype=np.float32) + 0.5) / S - oy)[:, None]

    def mask(self) -> Mask:
        return Mask(self)

    def over(self, alpha: np.ndarray, color) -> None:
        a = alpha[..., None]
        self.rgb = self.rgb * (1 - a) + np.asarray(color, np.float32) * a
        self.a = self.a * (1 - alpha) + alpha

    def paint(self, m: Mask, color, opacity: float = 1.0) -> None:
        self.over(m.arr() * opacity, color)

    def shadow(self, m: Mask, dx=1.2, dy=2.0, blur=2.0, opacity=0.5) -> None:
        self.over(m.blurred(blur, dx, dy) * opacity, (0, 0, 0))

    def glow(self, m: Mask, blur: float, color, opacity: float) -> None:
        self.over(m.blurred(blur) * opacity, color)

    def bevel(self, m: Mask, width=1.2, strength=0.7, sunken=False) -> None:
        """Light the edges of a shape from the upper left."""
        gy, gx = np.gradient(m.blurred(width / 2))
        shade = np.clip((gx * 0.5 + gy * 0.86) * width * S * 1.3, -1, 1) * m.arr() * strength
        if sunken:
            shade = -shade
        self.over(np.maximum(shade, 0), (255, 255, 255))
        self.over(np.maximum(-shade, 0), (0, 0, 0))

    def image(self) -> Image.Image:
        """Straight-alpha RGBA at 4x."""
        rgb = self.rgb / np.maximum(self.a, 1e-4)[..., None]
        out = np.dstack([rgb, self.a * 255])
        return Image.fromarray(np.clip(out + 0.5, 0, 255).astype(np.uint8), "RGBA")


# Colour fields: arrays that can be passed to Canvas.paint as the colour.


def mix(c0, c1, t: np.ndarray) -> np.ndarray:
    t = np.clip(t, 0, 1)[..., None]
    return np.asarray(c0, np.float32) * (1 - t) + np.asarray(c1, np.float32) * t


def brushed(c: Canvas, light, dark, amount=0.35, vertical=False, seed=1) -> np.ndarray:
    """Satin metal: long streaks over a soft diagonal gradient."""
    h, w = c.a.shape
    rng = np.random.default_rng(seed)
    along, across = (h, w) if vertical else (w, h)
    noise = Image.fromarray((rng.random((across, max(along // 160, 4))) * 255).astype(np.uint8), "L")
    streaks = np.asarray(noise.resize((along, across), Image.BICUBIC), np.float32) / 255
    if vertical:
        streaks = streaks.T
    diag = 0.5 + 0.5 * np.sin((c.x / c.w * 1.3 + c.y / c.h * 2.1) * math.pi)
    return mix(light, dark, diag * (1 - amount) + streaks * amount)


def sunray(c: Canvas, seed=2, lobes=2, phase=35.0, grain=0.12) -> np.ndarray:
    """0..1 brightness of a radially brushed dial."""
    theta = np.arctan2(c.x, -c.y)
    rng = np.random.default_rng(seed)
    bins = rng.random(2880)
    fine = np.interp((theta / (2 * np.pi) % 1) * 2880, np.arange(2881), np.append(bins, bins[0]))
    lobe = 0.5 + 0.5 * np.cos(lobes * (theta - math.radians(phase)))
    return (lobe ** 1.6 * (1 - grain) + fine * grain).astype(np.float32)


def radius(c: Canvas, ky: float = 1.0) -> np.ndarray:
    return np.hypot(c.x, c.y * ky)


SILVER, STEEL = (246, 247, 249), (142, 147, 156)


def applied(c: Canvas, m: Mask, color, bevel=1.6, strength=0.75, shadow=0.5) -> None:
    """A raised part: cast shadow, body, lit edges."""
    c.shadow(m, 1.0, 1.8, 1.6, shadow)
    c.paint(m, color)
    c.bevel(m, bevel, strength)


# --------------------------------------------------------------------------- hands


@dataclass
class Sprite:
    """A 4x RGBA image and its pivot in display pixels."""

    hi: Image.Image
    px: int
    py: int

    @property
    def size(self) -> tuple[int, int]:
        return self.hi.width // S, self.hi.height // S


def crop_sprite(c: Canvas) -> Sprite:
    """Crop to the artwork plus 1px, keeping the pivot at exactly half the width."""
    ys, xs = np.nonzero(c.a > 1 / 255)
    half = math.ceil(max(c.ox - xs.min() / S, (xs.max() + 1) / S - c.ox)) + 1
    top = max(math.floor(ys.min() / S) - 1, 0)
    bottom = min(math.ceil((ys.max() + 1) / S) + 1, c.h)
    box = ((c.ox - half) * S, top * S, (c.ox + half) * S, bottom * S)
    return Sprite(c.image().crop(box), half, c.oy - top)


def hand_canvas() -> Canvas:
    return Canvas(80, 290, 40, 225)


def faceted(c: Canvas, right_side, left, right, halo=0.4) -> Mask:
    """A hand symmetric about its axis with a ridge: `right_side` lists (x, y), top to bottom."""
    mirrored = [(-x, y) for x, y in reversed(right_side)]
    body = c.mask().poly(list(right_side) + mirrored)
    if halo:
        c.shadow(body, 0, 0, 1.1, halo)
    c.paint(body, left)
    ridge = c.mask().poly(list(right_side) + [(0, right_side[-1][1]), (0, right_side[0][1])])
    c.paint(ridge, right)
    c.bevel(body, 0.8, 0.45)
    return body


def baton(length, tail, base, tip, left, right, lume=None, lume_from=0.35, point=3.0, halo=0.4) -> Sprite:
    """Straight or tapered hand. `base` and `tip` are half-widths."""
    c = hand_canvas()
    faceted(c, [(tip * 0.3, -length), (tip, -length + point), (base, 0), (base * 0.8, tail)], left, right, halo)
    if lume:
        inset = min(1.5, tip * 0.4)
        y0, y1 = -length + point + 3, -length * lume_from

        def half(y):
            return tip + (base - tip) * (y + length - point) / (length - point) - inset

        slot = c.mask().poly([(-half(y0), y0), (half(y0), y0), (half(y1), y1), (-half(y1), y1)])
        c.paint(slot, lume)
        c.bevel(slot, 0.8, 0.35, sunken=True)
    c.paint(c.mask().circle(0, 0, base + 3.5), left)
    return crop_sprite(c)


def cap_sprite(r, light, dark, jewel) -> Sprite:
    c = Canvas(48, 48, 24, 24)
    disc = c.mask().circle(0, 0, r)
    c.shadow(disc, 0, 0.6, 1.2, 0.5)
    c.paint(disc, mix(light, dark, (c.x * 0.5 + c.y * 0.86) / (2 * r) + 0.5))
    c.bevel(disc, 1.6, 0.6)
    well = c.mask().circle(0, 0, r * 0.45)
    c.paint(well, jewel)
    c.bevel(well, 1.0, 0.6, sunken=True)
    ys, xs = np.nonzero(c.a > 1 / 255)
    half = math.ceil(max(24 - xs.min() / S, xs.max() / S - 24, 24 - ys.min() / S, ys.max() / S - 24)) + 1
    box = [(24 - half) * S, (24 - half) * S, (24 + half) * S, (24 + half) * S]
    return Sprite(c.image().crop(box), half, half)


# --------------------------------------------------------------------------- date


@dataclass
class DateStyle:
    x: int  # window centre, relative to the dial centre
    y: int
    ink: tuple[int, int, int]
    kind: str = "sansbold"
    dw: int = 14  # digit cell
    dh: int = 24
    cap: float = 18.0  # digit height


def digit_images(st: DateStyle) -> list[Image.Image]:
    """The digits 0-9 on equal cells at 4x, sharing one baseline."""
    f = font(st.kind, st.cap * 1.4)
    box = f.getbbox("0")
    f = f.font_variant(size=round(f.size * st.cap * S / (box[3] - box[1])))
    x0, y0, x1, y1 = f.getbbox("0")
    out = []
    for ch in "0123456789":
        cell = Image.new("L", (st.dw * S, st.dh * S), 0)
        gx0, _, gx1, _ = f.getbbox(ch)
        if gx1 - gx0 > st.dw * S:
            raise ValueError(f"Digit {ch} is wider than its {st.dw}px cell")
        ImageDraw.Draw(cell).text(((st.dw * S - gx0 - gx1) / 2, (st.dh * S - y0 - y1) / 2), ch, font=f, fill=255)
        im = Image.new("RGBA", cell.size, st.ink + (0,))
        im.putalpha(cell)
        out.append(im)
    return out


def date_window(c: Canvas, st: DateStyle, paper, frame_light, frame_dark, frame=3.0, r=3.0) -> None:
    a, b = st.dw + 4, st.dh / 2 + 1
    outer = c.mask().rrect(st.x, st.y, a + frame, b + frame, r + frame * 0.6)
    applied(c, outer, brushed(c, frame_light, frame_dark, 0.2), 1.6, 0.8, 0.55)
    hole = c.mask().rrect(st.x, st.y, a, b, r)
    c.paint(hole, paper)
    # The disc sits below the dial, so the frame shades its upper-left edge.
    inv = Mask(c)
    inv.im = ImageChops.invert(hole.im)
    c.over(inv.blurred(1.6, 0.8, 1.4) * hole.arr() * 0.5, (0, 0, 0))


# --------------------------------------------------------------------------- faces


@dataclass
class Face:
    name: str
    dial: Canvas
    hour: Sprite
    minute: Sprite
    second: Sprite
    cap: Sprite
    date: DateStyle


def dial_canvas(color=(0, 0, 0)) -> Canvas:
    return Canvas(W, H, CX, CY, color)


def bezel(c: Canvas, width: float, light, dark, seed: int) -> None:
    """Brushed frame around the display edge with a polished inner chamfer."""
    ring = c.mask().ring(0, 0, CX, CY, CORNER, width)
    c.paint(ring, brushed(c, light, dark, 0.4, seed=seed))
    c.bevel(ring, 2.4, 0.6)
    a, b, r = CX - width, CY - width, CORNER - width
    c.paint(c.mask().ring(0, 0, a + 1.2, b + 1.2, r + 1.2, 1.6), mix((255, 255, 255), dark, (c.y + 200) / 400), 0.9)
    inner = c.mask().rrect(0, 0, a, b, r)
    inv = Mask(c)
    inv.im = ImageChops.invert(inner.im)
    c.over(inv.blurred(3.0, 0.6, 2.0) * inner.arr() * 0.45, (0, 0, 0))


def tank_classique() -> Face:
    c = dial_canvas()
    ray = sunray(c, seed=11, lobes=2, phase=-35, grain=0.22)
    c.rgb[:] = mix((228, 222, 207), (255, 252, 243), ray)

    # Flinque guilloche inside the railway track: waves riding on radial rays.
    ta, tb, tw = 112, 160, 9
    theta, rad = np.arctan2(c.x, -c.y), radius(c)
    wave = np.sin(theta * 72 + 1.6 * np.sin(rad / 5.5)) * np.clip(rad / 40, 0, 1)
    centre = c.mask().rrect(0, 0, ta - tw - 5, tb - tw - 5, 2)
    c.paint(centre, mix((205, 199, 184), (255, 253, 246), 0.5 + 0.36 * wave + 0.25 * (ray - 0.5)))
    c.bevel(centre, 1.6, 0.35, sunken=True)

    bezel(c, 13, (244, 245, 247), (158, 162, 170), seed=5)

    ink = (22, 22, 26)
    track = c.mask().ring(0, 0, ta, tb, 3, 1.3).im
    inner = c.mask().ring(0, 0, ta - tw, tb - tw, 2, 1.3).im
    rail = c.mask()
    for i in range(60):
        p, q = rr_ray(i * 6, ta - 0.6, tb - 0.6, 3), rr_ray(i * 6, ta - tw + 0.6, tb - tw + 0.6, 2)
        rail.line(p, q, 4.2 if i % 5 == 0 else 1.3)
    rail.im = ImageChops.lighter(ImageChops.lighter(rail.im, track), inner)
    c.paint(rail, ink)

    romans = ["XII", "I", "II", "III", "IIII", "V", "VI", "VII", "VIII", "IX", "X", "XI"]
    widths = {"I": 13, "II": 28, "III": 43, "IIII": 57, "V": 34, "VI": 45, "VII": 58, "VIII": 70,
              "IX": 45, "X": 35, "XI": 45, "XII": 58}
    numerals = c.mask()
    for i, s in enumerate(romans):
        x, y = rr_ray(i * 30, 151, 198, 62)
        numerals.text(s, x, y, "roman", 60, angle=i * 30, width=widths[s], height=47)
    c.over(numerals.blurred(0.5, -0.4, -0.5) * 0.35, (255, 255, 255))
    c.paint(numerals, ink)

    c.paint(c.mask().text("SWEEP SECONDS", 0, -84, "serif", 7.5, spacing=1.4), ink, 0.75)

    date = DateStyle(0, 104, (24, 24, 30), "serif", 13, 22, 16.5)
    date_window(c, date, (253, 251, 245), SILVER, STEEL, 3)

    light, dark = (74, 112, 214), (20, 36, 104)
    hands = []
    for length, wide, tail in ((90, 6.6, 18), (138, 5.0, 24)):
        h = hand_canvas()
        faceted(h, [(0.4, -length), (wide, -length * 0.60), (2.2, -8), (2.2, tail - 2), (0.8, tail)], light, dark, 0.35)
        h.paint(h.mask().circle(0, 0, 7), dark)
        hands.append(crop_sprite(h))
    s = hand_canvas()
    faceted(s, [(0.45, -150), (0.95, -10), (1.3, 20), (1.8, 38)], light, (34, 58, 146), 0.25)
    s.paint(s.mask().circle(0, 0, 4.5), dark)
    return Face("JW_TankClassique", c, *hands, crop_sprite(s),
                cap_sprite(8, (120, 158, 244), (18, 32, 98), (52, 86, 190)), date)


def monaco_chrono() -> Face:
    c = dial_canvas()
    ray = sunray(c, seed=21, lobes=2, phase=30, grain=0.16)
    fall = np.clip(radius(c, 0.82) / 235, 0, 1)
    c.rgb[:] = mix(mix((22, 74, 168), (50, 128, 232), ray), (4, 18, 62), fall ** 2.2 * 0.85)

    white, red = (246, 248, 252), (226, 34, 38)
    # Minute track following the display edge, with a dark flange outside it.
    flange = c.mask().ring(0, 0, CX, CY, CORNER, 9)
    c.paint(flange, (5, 14, 44))
    c.bevel(flange, 2, 0.35)
    ta, tb, tr = 192, 238, 95
    c.paint(c.mask().ring(0, 0, ta, tb, tr, 1.3), white)
    ticks = c.mask()
    for i in range(240):
        length = 13 if i % 20 == 0 else 9 if i % 4 == 0 else 4.5
        x, y = rr_ray(i * 1.5, ta - 0.5, tb - 0.5, tr)
        dx, dy = direction(i * 1.5)
        ticks.line((x, y), (x - dx * length, y - dy * length), 2.6 if i % 20 == 0 else 1.5 if i % 4 == 0 else 0.8)
    c.paint(ticks, white)

    # Every hour marker lies horizontally, whatever its position.
    bars, tips = c.mask(), c.mask()
    for hour in range(12):
        x, y = rr_ray(hour * 30, 157, 203, 66)
        half, thick = 15, 3.6
        if hour in (3, 9):
            x, half = math.copysign(161, x), 10
        if hour in (0, 6):
            for side in (-1, 1):
                bars.rrect(side * 14, y, 11, thick, 0.8)
                tips.rrect(side * 23, y, 2.2, thick, 0.6)
            continue
        bars.rrect(x, y, half, thick, 0.8)
        inward = -math.copysign(1, x)
        tips.rrect(x + inward * (half - 2.4), y, 2.4, thick, 0.6)
    applied(c, bars, brushed(c, SILVER, (160, 166, 176), 0.4), 2.0, 0.8, 0.6)
    c.paint(tips, red)
    c.bevel(tips, 1.2, 0.4)

    # Chronograph counters, shown reset to zero. The needle covers the top, so it has no numeral.
    for sx, labels in ((-92, ("10", "20")), (92, ("4", "8"))):
        frame = c.mask().rrect(sx, 0, 49, 49, 11)
        c.shadow(frame, 0, 0, 1.6, 0.5)
        c.paint(frame, brushed(c, (252, 253, 255), (118, 124, 134), 0.2))
        c.bevel(frame, 1.6, 0.6)
        well = c.mask().rrect(sx, 0, 46, 46, 8.5)
        c.paint(well, brushed(c, (232, 235, 240), (182, 187, 196), 0.5, seed=31))
        inv = Mask(c)
        inv.im = ImageChops.invert(well.im)
        c.over(inv.blurred(2.4, 1.2, 2.2) * well.arr() * 0.55, (0, 0, 0))
        marks, dark = c.mask(), (22, 26, 36)
        steps = 30 if sx < 0 else 24
        for i in range(steps):
            major = i % (steps // 6) == 0
            x, y = rr_ray(i * 360 / steps, 42, 42, 7)
            dx, dy = direction(i * 360 / steps)
            n = 7 if major else 4
            marks.line((sx + x, y), (sx + x - dx * n, y - dy * n), 1.7 if major else 0.9)
        for k, s in enumerate(labels, start=1):
            dx, dy = direction(k * 120)
            marks.text(s, sx + dx * 25, dy * 25, "sansbold", 12)
        c.paint(marks, dark)
        needle = c.mask().poly([(sx - 0.5, -35), (sx + 0.5, -35), (sx + 1.7, 0), (sx + 1.3, 10), (sx - 1.3, 10), (sx - 1.7, 0)])
        needle.circle(sx, 0, 4)
        applied(c, needle, red, 1.0, 0.4, 0.45)
        c.paint(c.mask().circle(sx, 0, 1.5), (240, 242, 246))

    c.paint(c.mask().text("CHRONOGRAPH", 0, -118, "sans", 9.5, spacing=2.2), white, 0.85)

    date = DateStyle(0, 142, (20, 22, 28))
    date_window(c, date, (248, 249, 251), SILVER, STEEL, 3.5)

    left, right, lume = (250, 251, 253), (150, 156, 167), (236, 246, 232)
    s = hand_canvas()
    faceted(s, [(0.6, -186), (1.2, -20), (1.6, 16), (3.4, 20), (3.4, 44), (2.4, 46)], (244, 48, 48), (196, 20, 26), 0.35)
    s.paint(s.mask().circle(0, 0, 6), (214, 28, 32))
    return Face("JW_MonacoChrono", c,
                baton(102, 16, 5.6, 5.6, left, right, lume, 0.38),
                baton(160, 20, 4.4, 4.4, left, right, lume, 0.30),
                crop_sprite(s), cap_sprite(7.5, (255, 255, 255), (122, 128, 140), (200, 26, 30)), date)


def nautilus_steel() -> Face:
    c = dial_canvas()
    # Horizontal ribs: a flat top, then a rounded groove with a lit lower lip.
    pitch = 15.0
    phase = (c.y / pitch) % 1
    groove = np.exp(-((phase - 0.5) / 0.085) ** 2)
    lip = np.exp(-((phase - 0.68) / 0.06) ** 2)
    crown = 0.5 + 0.5 * np.cos(2 * np.pi * phase)
    ray = sunray(c, seed=41, lobes=2, phase=40, grain=0.10)
    base = mix((22, 74, 102), (58, 134, 164), 0.6 * ray + 0.4 * crown)
    fall = np.clip(radius(c, 0.80) / 218, 0, 1) ** 2.0
    base = mix(base[..., :], (5, 14, 28), fall * 0.90)
    shape = (1 - 0.62 * groove)[..., None]
    c.rgb[:] = base * shape + (lip * (1 - fall * 0.7))[..., None] * np.array((26, 40, 46), np.float32)

    bezel(c, 12, (232, 235, 239), (118, 124, 134), seed=7)

    white = (240, 245, 250)
    pips = c.mask()
    for i in range(60):
        x, y = rr_ray(i * 6, 184, 230, 87)
        dx, dy = direction(i * 6)
        if i % 5:
            pips.line((x, y), (x - dx * 5, y - dy * 5), 1.2)
        else:
            pips.circle(x - dx * 2.5, y - dy * 2.5, 2.2)
    c.paint(pips, white, 0.95)

    date = DateStyle(134, 0, (18, 22, 30), dw=14)
    metal, lume = c.mask(), c.mask()
    for hour in range(12):
        if hour == 3:
            continue
        x, y = rr_ray(hour * 30, 173, 219, 77)
        offsets, half, length = ((-7.5, 7.5), 5.0, 42) if hour == 0 else ((0,), 5.6, 38)
        for off in offsets:
            def bar(a, y0, y1):
                k = a * 0.35
                pts = [(off - a, y0 + k), (off - a + k, y0), (off + a - k, y0), (off + a, y0 + k),
                       (off + a, y1 - k), (off + a - k, y1), (off - a + k, y1), (off - a, y1 - k)]
                return rotate(pts, hour * 30, x, y)
            metal.poly(bar(half, 0, length))
            lume.poly(bar(half - 2.3, 3, length - 3))
    # Short marker between the date window and the track.
    metal.rrect(165, 0, 6, 5.2, 1.4)
    lume.rrect(165, 0, 3.6, 2.8, 0.8)
    applied(c, metal, brushed(c, (255, 253, 247), (172, 172, 172), 0.15), 2.2, 0.85, 0.65)
    c.paint(lume, (238, 248, 240))
    c.bevel(lume, 0.9, 0.35, sunken=True)

    date_window(c, date, (247, 248, 249), (255, 253, 247), (150, 152, 156), 3.5, 3)

    left, right, glow = (252, 252, 250), (156, 160, 167), (238, 248, 240)

    def rounded(length, tail, a) -> Sprite:
        h = hand_canvas()
        body = h.mask().rrect(0, (tail - length) / 2, a, (length + tail) / 2, a)
        h.shadow(body, 0, 0, 1.1, 0.45)
        h.paint(body, left)
        half = body.arr() * (h.x > 0)
        h.over(half, right)
        h.bevel(body, 1.0, 0.5)
        y0, y1 = -length + 2.4, -length * 0.30
        slot = h.mask().rrect(0, (y0 + y1) / 2, a - 2.0, (y1 - y0) / 2, a - 2.0)
        h.paint(slot, glow)
        h.bevel(slot, 0.8, 0.35, sunken=True)
        h.paint(h.mask().circle(0, 0, a + 3.5), (206, 209, 214))
        return crop_sprite(h)

    s = hand_canvas()
    faceted(s, [(0.45, -176), (1.2, -10), (1.5, 24), (2.4, 28), (2.4, 42), (1.4, 44)], (255, 255, 255), (170, 175, 183), 0.4)
    s.paint(s.mask().circle(0, 0, 5), (214, 217, 222))
    return Face("JW_NautilusSteel", c, rounded(100, 14, 6.4), rounded(154, 18, 5.0), crop_sprite(s),
                cap_sprite(7.5, (255, 255, 255), (112, 118, 128), (188, 193, 201)), date)


def speedy_moon() -> Face:
    c = dial_canvas()
    white, lume = (244, 246, 248), (238, 244, 226)

    # Tachymeter scale: speed for an event lasting t seconds is 3600 / t.
    ga, gb, gr = 193, 239, 96
    grey = (150, 155, 163)
    scale = c.mask()
    for v in (400, 300, 240, 200, 180, 160, 140, 120, 110, 100, 90, 85, 80, 75, 70, 65, 60):
        x, y = rr_ray(3600 / v * 6, ga, gb, gr)
        scale.text(str(v), x, y, "sansbold", 12.5, angle=rr_normal(x, y, ga, gb, gr))
    c.paint(scale, grey)
    dots = c.mask()
    for v in (350, 270, 220, 190, 170, 150, 130):
        dots.circle(*rr_ray(3600 / v * 6, ga, gb, gr), 1.3)
    c.paint(dots, grey, 0.8)
    # The word is set along the edge, between 60 (12 o'clock) and 400.
    word, f = "TACHYMETER", font("sansbold", 9.5)
    pts = [rr_ray(d / 4, ga, gb, gr) for d in range(0, 400)]
    dist = np.concatenate([[0], np.cumsum([math.dist(p, q) for p, q in zip(pts, pts[1:])])])
    pos, title = 27.0, c.mask()
    for ch in word:
        adv = f.getlength(ch) / S + 2.0
        i = int(np.searchsorted(dist, pos + adv / 2))
        x, y = pts[i]
        title.text(ch, x, y, "sansbold", 9.5, angle=rr_normal(x, y, ga, gb, gr))
        pos += adv
    c.paint(title, grey)

    ta, tb, tr = 183, 229, 86
    c.paint(c.mask().ring(0, 0, ta, tb, tr, 1.0), white, 0.9)
    ticks = c.mask()
    for i in range(300):
        length, width = (11, 2.0) if i % 25 == 0 else (9, 1.5) if i % 5 == 0 else (4.5, 0.8)
        x, y = rr_ray(i * 1.2, ta - 0.4, tb - 0.4, tr)
        dx, dy = direction(i * 1.2)
        ticks.line((x, y), (x - dx * length, y - dy * length), width)
    c.paint(ticks, white)

    marks = c.mask()
    for hour in (1, 2, 4, 5, 7, 8, 10, 11):
        x, y = rr_ray(hour * 30, 169, 215, 72)
        marks.poly(rotate([(-4, 0), (4, 0), (4, 34), (-4, 34)], hour * 30, x, y))
    for side in (-1, 1):
        marks.rrect(side * 157, 0, 11, 4, 0.5)
        marks.circle(side * 17, -209, 4.2)
    marks.poly([(-10.5, -214), (10.5, -214), (0, -182)])
    c.paint(marks, lume)
    c.bevel(marks, 1.2, 0.35)

    # Three counters, shown reset to zero. The needle covers the top, so it has no numeral.
    counters = ((92, 0, 30, ("10", "20")), (-92, 0, 60, ("20", "40")), (0, 92, 24, ("4", "8")))
    for x, y, steps, labels in counters:
        r = 46
        disc = c.mask().circle(x, y, r)
        d = np.hypot(c.x - x, c.y - y)
        c.paint(disc, mix((17, 18, 20), (28, 30, 33), 0.5 + 0.5 * np.sin(d * 2.6)))
        c.bevel(disc, 3.0, 0.45, sunken=True)
        c.paint(c.mask().circle(x, y, r).circle(x, y, r - 1.3, fill=0), (92, 97, 104))
        m = c.mask()
        for i in range(steps):
            major = i % (steps // 6) == 0
            m.ray(i * 360 / steps, r - 3 - (7 if major else 4), r - 3, 1.6 if major else 0.8, x, y)
        for k, s in enumerate(labels, start=1):
            dx, dy = direction(k * 120)
            m.text(s, x + dx * 26, y + dy * 26, "sansbold", 11.5)
        c.paint(m, (226, 229, 233))
        needle = c.mask().poly([(x - 0.5, y - 37), (x + 0.5, y - 37), (x + 1.8, y), (x + 1.3, y + 11), (x - 1.3, y + 11), (x - 1.8, y)])
        needle.circle(x, y, 4)
        applied(c, needle, white, 1.0, 0.3, 0.6)
        c.paint(c.mask().circle(x, y, 1.4), (60, 63, 68))

    c.paint(c.mask().text("PROFESSIONAL", 0, -112, "sans", 9.5, spacing=2.0), white, 0.8)

    date = DateStyle(0, 170, (246, 247, 249))
    date_window(c, date, (6, 6, 7), (226, 229, 233), (96, 101, 109), 2.2, 2.5)

    lacquer, shade = (255, 255, 255), (222, 225, 229)
    s = hand_canvas()
    faceted(s, [(0.5, -192), (1.1, -10), (1.3, 26)], lacquer, shade, 0.5)
    # Teardrop counterweight: a circle joined to the stem by its tangents.
    drop = s.mask().circle(0, 40, 6.2).poly([(-1.2, 20), (1.2, 20), (5.8, 37.8), (-5.8, 37.8)])
    s.shadow(drop, 0, 0, 1.1, 0.4)
    s.paint(drop, lacquer)
    s.bevel(drop, 1.0, 0.3)
    s.paint(s.mask().circle(0, 0, 5.5), lacquer)
    return Face("JW_SpeedyMoon", c,
                baton(100, 14, 5.4, 4.2, lacquer, shade, lume, 0.34, point=9, halo=0.6),
                baton(164, 18, 4.6, 3.2, lacquer, shade, lume, 0.28, point=9, halo=0.6),
                crop_sprite(s), cap_sprite(7, (255, 255, 255), (150, 155, 163), (70, 74, 80)), date)


FACES = {
    "JW_TankClassique": tank_classique,
    "JW_MonacoChrono": monaco_chrono,
    "JW_NautilusSteel": nautilus_steel,
    "JW_SpeedyMoon": speedy_moon,
}


# --------------------------------------------------------------------------- LVGL encoding


def _bayer8() -> np.ndarray:
    m = np.array([[0]])
    for _ in range(3):
        m = np.block([[4 * m, 4 * m + 2], [4 * m + 3, 4 * m + 1]])
    return m / 64.0


def rgb565(rgb: np.ndarray, dither: bool) -> np.ndarray:
    """Convert (h, w, 3) 8-bit RGB to RGB565. Dithering hides bands and keeps black at 0."""
    v = rgb.astype(np.float32)
    if dither:
        h, w = v.shape[:2]
        t = np.tile(_bayer8(), (h // 8 + 1, w // 8 + 1))[:h, :w, None]
        # The panel expands 31 (or 63) back to 255, so scale first to keep the average brightness.
        v = v * np.array([248 / 255, 252 / 255, 248 / 255]) + t * np.array([8, 4, 8])
    v = np.clip(v, 0, 255).astype(np.uint16)
    return ((v[..., 0] >> 3) << 11 | (v[..., 1] >> 2) << 5 | v[..., 2] >> 3).astype("<u2")


def lv_header(cf: int, w: int, h: int) -> bytes:
    return struct.pack("<I", cf | w << 10 | h << 21)


def encode_opaque(im: Image.Image) -> bytes:
    return lv_header(CF_TRUE_COLOR, *im.size) + rgb565(np.asarray(im.convert("RGB")), True).tobytes()


def encode_alpha(im: Image.Image) -> bytes:
    """RGB565 LE + alpha. Transparent pixels take nearby colour so rotation has no dark fringe."""
    px = np.asarray(im, np.float32)
    rgb, a = px[..., :3].copy(), px[..., 3]
    acc = np.dstack([rgb * a[..., None], a])
    for _ in range(3):
        p = np.pad(acc, ((1, 1), (1, 1), (0, 0)))
        near = sum(p[1 + dy:p.shape[0] - 1 + dy, 1 + dx:p.shape[1] - 1 + dx] for dy in (-1, 0, 1) for dx in (-1, 0, 1))
        empty = acc[..., 3] == 0
        acc[empty] = near[empty]
    fill = (a == 0) & (acc[..., 3] > 0)
    rgb[fill] = acc[fill][:, :3] / acc[fill][:, 3:]
    out = np.empty(a.shape + (3,), np.uint8)
    out[..., :2] = rgb565(rgb, False)[..., None].view(np.uint8)
    out[..., 2] = a.astype(np.uint8)
    return lv_header(CF_TRUE_COLOR_ALPHA, *im.size) + out.tobytes()


def decode(blob: bytes) -> Image.Image:
    """Decode a signed cf=4 or cf=5 file, as the watch would."""
    head = struct.unpack("<I", blob[:4])[0]
    cf, w, h = head & 31, head >> 10 & 0x7FF, head >> 21
    bpp = {CF_TRUE_COLOR: 2, CF_TRUE_COLOR_ALPHA: 3}[cf]
    size = w * h * bpp
    if not size <= len(blob) - 8 < size + 4:
        raise ValueError(f"{w}x{h} cf={cf} does not match a {len(blob)}-byte file")
    px = np.frombuffer(blob, np.uint8, size, 4).reshape(h, w, bpp)
    v = px[..., 0].astype(np.uint16) | px[..., 1].astype(np.uint16) << 8
    r, g, b = v >> 11, v >> 5 & 63, v & 31
    alpha = px[..., 2] if bpp == 3 else np.full((h, w), 255)
    return Image.fromarray(np.dstack([r << 3 | r >> 2, g << 2 | g >> 4, b << 3 | b >> 2, alpha]).astype(np.uint8), "RGBA")


def reduce(im: Image.Image) -> Image.Image:
    return im.resize((im.width // S, im.height // S), Image.LANCZOS)


# --------------------------------------------------------------------------- script

HANDS = (("hour", 150), ("min", 153), ("sec", 542))


def main_js(face: Face) -> str:
    """Runtime script with the same structure as the stock JW_KHMI033301_main.js."""
    d = face.date
    start = f"""
		this.bg = new img(this.root());
		this.bg.set_src(this.path() + "bg.bin");
		this.bg.set_pos(0,0);

		this.date = new label(this.root());
		this.date.set_long_mode(1);
		this.date.set_pos({CX + d.x - d.dw},{CY + d.y - d.dh // 2});
		this.date.set_size({2 * d.dw},{d.dh});
		this.date.set_align(1);
		this.date.set_font_image(0, 0, this.path() + "d_", 0);
		this.date_text = lv.app_db_get_val_text(17);
		this.date.set_text(this.date_text);
		this.date.bind(17, function(idx, val) {{
			this.date_text = lv.app_db_get_val_text(17);
			this.set_text(this.date_text);
		}});
"""
    resume = """
		this.date_text = lv.app_db_get_val_text(17);
		this.date.set_text(this.date_text);
		this.date.set_click(0);"""
    for (key, data_id), sp in zip(HANDS, (face.hour, face.minute, face.second)):
        start += f"""
		this.{key} = new pointer(this.root());
		this.{key}.set_src(this.path() + "{key}.bin");
		this.{key}.set_click(0);
		this.{key}.set_range(0,3600);
		this.{key}.set_pos({CX - sp.px},{CY - sp.py});
		this.{key}.set_pivot({sp.px},{sp.py});
		this.pp_{key} = lv.app_db_get_val_percent({data_id});
		this.{key}.set_value(this.pp_{key}*(3600-0)/10000);
		this.{key}.bind({data_id}, function(idx, val) {{
			this.pp_{key} = lv.app_db_get_val_percent({data_id});
			this.set_value(this.pp_{key}*(3600-0)/10000);
		}});
"""
        if key == "sec":
            resume += "\n\t\tlv.app_set_data_demand(3, 32);"
        resume += f"""
		this.pp_{key} = lv.app_db_get_val_percent({data_id});
		this.{key}.set_value(this.pp_{key}*(3600-0)/10000);"""
    start += f"""
		this.cap = new img(this.root());
		this.cap.set_src(this.path() + "cap.bin");
		this.cap.set_pos({CX - face.cap.px},{CY - face.cap.py});"""
    return f"""import * as lv from "lv"
import {{ app }} from "lvapp"
import {{ img }} from "/support_script/qjs/img.js"
import {{ label }} from "/support_script/qjs/label.js"
import {{ pointer }} from "/support_script/qjs/pointer.js"
class {face.name} extends app {{
	constructor() {{
		super(1);
	}}
	start() {{{start}
	}}
	resume() {{{resume}
	}}
	pause() {{
		this.task();
		lv.app_set_data_demand(3, 0);
	}}
}}
globalThis.{face.name} = {face.name};
"""


# --------------------------------------------------------------------------- previews


def hand_angles() -> tuple[float, float, float]:
    h, m, s = PREVIEW_TIME
    return (h % 12 + m / 60 + s / 3600) * 30, (m + s / 60) * 6, s * 6


def place(base: Image.Image, im: Image.Image, x: int, y: int, pivot=None, deg: float = 0) -> None:
    """Composite `im` at (x, y), rotated clockwise about `pivot` (in its own pixels)."""
    layer = Image.new("RGBA", base.size, (0, 0, 0, 0))
    layer.paste(im, (x, y))
    if deg:
        # Rotate premultiplied so that hidden colours cannot leak into the edges.
        layer = layer.convert("RGBa")
        bands = [b.rotate(-deg, Image.BICUBIC, center=(x + pivot[0], y + pivot[1])) for b in layer.split()]
        layer = Image.merge("RGBa", bands).convert("RGBA")
    base.alpha_composite(layer)


def render_preview(face: Face, dial: Image.Image, digits: list[Image.Image]) -> Image.Image:
    """Thumbnail-size view at 10:10:32, composited at 4x."""
    im, d = dial.convert("RGBA"), face.date
    for i, ch in enumerate(PREVIEW_DATE):
        place(im, digits[int(ch)], (CX + d.x - d.dw + i * d.dw) * S, (CY + d.y - d.dh // 2) * S)
    for sp, deg in zip((face.hour, face.minute, face.second), hand_angles()):
        place(im, sp.hi, (CX - sp.px) * S, (CY - sp.py) * S, (sp.px * S, sp.py * S), deg)
    place(im, face.cap.hi, (CX - face.cap.px) * S, (CY - face.cap.py) * S)
    small = im.convert("RGB").resize((THUMB_W, THUMB_H), Image.LANCZOS)
    return round_corners(small, THUMB_CORNER)


def round_corners(im: Image.Image, r: int) -> Image.Image:
    mask = Image.new("L", (im.width * S, im.height * S), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, mask.width - 1, mask.height - 1], radius=r * S, fill=255)
    return Image.composite(im, Image.new("RGB", im.size), mask.resize(im.size, Image.LANCZOS))


def simulate(zip_path: Path, name: str) -> Image.Image:
    """Rebuild the 410x502 screen from the finished ZIP, using positions read from its script."""
    prefix = f"dyn/dynamic_app/qjs_wf/{name}/{name}_"
    with zipfile.ZipFile(zip_path) as zf:
        js = zf.read(prefix + "main.js")[:-4].decode()

        def asset(key):
            return decode(zf.read(f"{prefix}{key}.bin"))

        def nums(key, method):
            return tuple(map(int, re.search(rf"this\.{key}\.{method}\((\d+),(\d+)\)", js).groups()))

        im = asset("bg")
        x, y = nums("date", "set_pos")
        for ch in PREVIEW_DATE:
            digit = asset(f"d_3{ch}")
            place(im, digit, x, y)
            x += digit.width
        for (key, _), deg in zip(HANDS, hand_angles()):
            place(im, asset(key), *nums(key, "set_pos"), nums(key, "set_pivot"), deg)
        place(im, asset("cap"), *nums("cap", "set_pos"))
    return im.convert("RGB")


# --------------------------------------------------------------------------- build


def build(name: str) -> None:
    face = FACES[name]()
    assert face.name == name
    dial = face.dial.image().convert("RGB")
    digits = digit_images(face.date)
    preview = render_preview(face, dial, digits)

    files = {
        "main.js": main_js(face).encode(),
        "bg.bin": encode_opaque(round_corners(reduce(dial), CORNER)),
        "thumb.bin": encode_opaque(preview),
        "hour.bin": encode_alpha(reduce(face.hour.hi)),
        "min.bin": encode_alpha(reduce(face.minute.hi)),
        "sec.bin": encode_alpha(reduce(face.second.hi)),
        "cap.bin": encode_alpha(reduce(face.cap.hi)),
    }
    for i, im in enumerate(digits):
        files[f"d_{0x30 + i:x}.bin"] = encode_alpha(reduce(im))

    out = DIST / f"{name}.zip"
    with tempfile.TemporaryDirectory() as tmp:
        for key, data in files.items():
            (Path(tmp) / f"{name}_{key}").write_bytes(pack_qjs.align_and_sign(data, key.endswith(".js")))
        pack_qjs.pack_directory(Path(tmp), name, out, kind="qjs_wf")

    ok, errors = pack_qjs.verify_zip(out)
    if not ok:
        raise RuntimeError(f"{name}: {errors}")
    size = out.stat().st_size
    if size >= MAX_ZIP_BYTES:
        raise RuntimeError(f"{name}: {size} bytes exceeds the {MAX_ZIP_BYTES} byte limit")

    # The packed files must reproduce the high-resolution artwork, including hand alignment.
    device = simulate(out, name).resize((THUMB_W, THUMB_H), Image.LANCZOS)
    diff = np.abs(np.asarray(round_corners(device, THUMB_CORNER), np.int16) - np.asarray(preview, np.int16)).mean()
    if diff > 4:
        raise RuntimeError(f"{name}: packed files differ from the preview (mean error {diff:.2f})")

    png = PREVIEWS / f"{name}_preview.png"
    preview.save(png, optimize=True)
    shutil.copyfile(out, ASSETS / out.name)
    shutil.copyfile(png, ASSETS / png.name)
    hands = ", ".join(f"{k} {sp.size[0]}x{sp.size[1]} pivot ({sp.px},{sp.py})"
                      for k, sp in (("hour", face.hour), ("min", face.minute), ("sec", face.second)))
    print(f"{name}: {size} bytes, {len(files)} files, verified, preview error {diff:.2f}\n  {hands}")


def main(argv: list[str]) -> int:
    unknown = [n for n in argv if n not in FACES]
    if unknown:
        print(f"Unknown face(s): {', '.join(unknown)}. Available: {', '.join(FACES)}", file=sys.stderr)
        return 2
    for folder in (DIST, PREVIEWS, ASSETS):
        folder.mkdir(parents=True, exist_ok=True)
    for name in argv or FACES:
        build(name)
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
