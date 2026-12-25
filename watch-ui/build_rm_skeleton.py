#!/usr/bin/env python3
"""
JW_RMSkel: an openworked carbon tonneau face with red accents, packed as SiFli EZIP.

Uses the canvas, hand, date and script code of build_mechanical_faces.py. The background,
thumbnail, cap and digits are converted to EZIP by libezip.so on a phone connected over adb;
the hands stay uncompressed (cf=5) because the watch rotates them.

Usage: build_rm_skeleton.py [--art-only]
"""

from __future__ import annotations

import argparse
import math
import shutil
import struct
import subprocess
import tempfile
import zipfile
import zlib
from pathlib import Path

import numpy as np
from PIL import Image, ImageChops, ImageFilter

import build_mechanical_faces as B
import pack_qjs
from build_mechanical_faces import CORNER, CX, CY, S, Canvas, Mask, direction, mix, rr_ray

NAME = "JW_RMSkel"
MAX_ZIP_BYTES = 350_000
EZIP_LIB, EZIP_DEX = Path("/tmp/libezip.so"), Path("/tmp/ezip_tool.dex")
DEVICE_DIR = "/data/local/tmp/ezip"

RED, RED_LIGHT, RED_DARK = (222, 16, 34), (255, 62, 70), (112, 4, 16)
TITANIUM, TITANIUM_DARK = (214, 217, 223), (98, 103, 112)
PVD, PVD_DARK = (104, 109, 119), (36, 38, 45)
RHODIUM, RHODIUM_DARK = (208, 211, 218), (70, 74, 84)
BRASS, BRASS_DARK = (236, 190, 112), (104, 70, 28)
GOLD, GOLD_DARK = (255, 214, 130), (146, 96, 34)
LUME = (246, 251, 246)


# --------------------------------------------------------------------------- finishes


class LocalCanvas(Canvas):
    """A canvas that only touches the box around each part, which keeps many small parts fast.

    A colour may be a function of (x, y), evaluated inside that box.
    """

    def box(self, m: Mask, pad: float = 0):
        found = m.im.getbbox()
        if not found:
            return None
        p = math.ceil(pad * S)
        return (max(found[0] - p, 0), max(found[1] - p, 0), min(found[2] + p, m.im.width), min(found[3] + p, m.im.height))

    def over_box(self, box, alpha, color) -> None:
        at = slice(box[1], box[3]), slice(box[0], box[2])
        if callable(color):
            color = color(self.x[:, at[1]], self.y[at[0]])
        elif np.ndim(color) == 3:
            color = np.broadcast_to(color, self.rgb.shape)[at]
        color = np.asarray(color, np.float32)
        a = alpha[..., None]
        self.rgb[at] = self.rgb[at] * (1 - a) + color * a
        self.a[at] = self.a[at] * (1 - alpha) + alpha

    def paint(self, m, color, opacity=1.0) -> None:
        if box := self.box(m):
            self.over_box(box, np.asarray(m.im.crop(box), np.float32) / 255 * opacity, color)

    def shadow(self, m, dx=1.2, dy=2.0, blur=2.0, opacity=0.5) -> None:
        if box := self.box(m, 3 * blur + max(abs(dx), abs(dy))):
            im = m.im.crop(box).filter(ImageFilter.GaussianBlur(blur * S))
            im = ImageChops.offset(im, round(dx * S), round(dy * S))
            self.over_box(box, np.asarray(im, np.float32) / 255 * opacity, (0, 0, 0))

    def bevel(self, m, width=1.2, strength=0.7, sunken=False) -> None:
        if box := self.box(m, 2 * width):
            im = m.im.crop(box)
            gy, gx = np.gradient(np.asarray(im.filter(ImageFilter.GaussianBlur(width / 2 * S)), np.float32) / 255)
            shade = np.clip((gx * 0.5 + gy * 0.86) * width * S * 1.3, -1, 1) * strength
            shade = shade * (np.asarray(im, np.float32) / 255) * (-1 if sunken else 1)
            self.over_box(box, np.maximum(shade, 0), (255, 255, 255))
            self.over_box(box, np.maximum(-shade, 0), (0, 0, 0))


def conical(c: Canvas, x, y, light, dark, phase=35.0, lobes=2):
    """The turning sheen of a circular-grained part centred on (x, y)."""
    def field(px, py):
        return mix(light, dark, 0.5 - 0.5 * np.cos(lobes * (np.arctan2(px - x, y - py) - math.radians(phase))))

    return field if isinstance(c, LocalCanvas) else field(c.x, c.y)


def eroded(m: Mask, px: float) -> Mask:
    out = Mask(m.c)
    out.im = m.im.filter(ImageFilter.MinFilter(2 * round(px * S) + 1))
    return out


def minus(a: Mask, b: Mask) -> Mask:
    out = Mask(a.c)
    out.im = ImageChops.subtract(a.im, b.im)
    return out


def machined(c: Canvas, m: Mask, color, edge_light, edge_dark, chamfer=1.0, shadow=0.8, drop=3.0) -> None:
    """A thick plate: deep shadow, satin top and a polished chamfer lit from the upper left."""
    c.shadow(m, drop * 0.5, drop, drop * 0.9, shadow)
    c.paint(m, color)
    edge = minus(m, eroded(m, chamfer))
    gy, gx = np.gradient(m.blurred(chamfer * 0.8))
    lit = np.clip(0.5 + (gx * 0.5 + gy * 0.86) * chamfer * S * 2.2, 0, 1)
    c.paint(edge, mix(edge_dark, edge_light, lit))


def carbon(c: Canvas, seed=9) -> np.ndarray:
    """NTPT carbon: thin wavy plies, with a few of them red."""
    rng = np.random.default_rng(seed)
    warp = np.zeros_like(c.a)
    for wavelength, amount in ((230, 7.0), (95, 3.2), (41, 1.3)):
        p, q = rng.random(2) * 6.3
        warp = warp + amount * np.sin(c.x * 6.283 / wavelength + p + np.sin(c.y * 6.283 / (wavelength * 1.7) + q) * 1.6)
    ply = (c.y + warp) / 4.2 + 400
    i, f = np.floor(ply).astype(int) % 1024, ply % 1
    tone = rng.random(1025) ** 1.7
    t = tone[i] + (tone[i + 1] - tone[i]) * np.clip((f - 0.7) / 0.3, 0, 1)
    out = mix((13, 13, 16), (84, 87, 95), t)
    red = (rng.random(1025) < 0.13)[i] * np.clip(np.minimum(f, 1 - f) * 6, 0, 1)
    return out + (np.array((112, 8, 20), np.float32) - out) * (red * 0.85)[..., None]


# --------------------------------------------------------------------------- parts


def gear(c, x, y, r, teeth, light, dark, spokes=5, tooth=2.6, rim=4.5, hub=6.0, spoke=2.8, turn=0.0, shadow=0.75) -> None:
    pts = []
    for i in range(teeth):
        for k, rad in ((-0.30, r - tooth), (-0.15, r), (0.15, r), (0.30, r - tooth)):
            dx, dy = direction(turn + (i + k) * 360 / teeth)
            pts.append((x + dx * rad, y + dy * rad))
    m = c.mask().poly(pts).circle(x, y, r - tooth - rim, 0)
    for i in range(spokes):
        m.ray(turn + i * 360 / spokes, 0, r - tooth - rim + 1, spoke, x, y)
    m.circle(x, y, hub)
    c.shadow(m, 1.6, 3.0, 2.4, shadow)
    c.paint(m, conical(c, x, y, light, dark, 35 + turn))
    c.bevel(m, 1.0, 0.75)
    # A turned groove separates the rim from the teeth.
    groove = c.mask().circle(x, y, r - tooth - 1.0).circle(x, y, r - tooth - 1.9, 0)
    c.paint(groove, dark, 0.75)


def pinion(c, x, y, r, teeth, light, dark) -> None:
    gear(c, x, y, r, teeth, light, dark, spokes=0, tooth=r * 0.28, rim=0, hub=r * 0.72)


def jewel(c, x, y, r, chaton=GOLD, chaton_dark=GOLD_DARK) -> None:
    ring = c.mask().circle(x, y, r + 2.4)
    c.shadow(ring, 0.6, 1.2, 1.2, 0.6)
    c.paint(ring, conical(c, x, y, chaton, chaton_dark, -30))
    c.bevel(ring, 1.0, 0.6)
    stone = c.mask().circle(x, y, r)
    c.paint(stone, lambda px, py: mix((255, 52, 130), (118, 0, 44), np.hypot(px - x - r * 0.25, py - y - r * 0.35) / r * 0.85))
    c.paint(c.mask().circle(x, y, r * 0.30), (28, 0, 12))
    c.paint(c.mask().circle(x - r * 0.42, y - r * 0.45, r * 0.24), (255, 214, 232), 0.95)


def slotted_screw(c, x, y, r, turn, light=TITANIUM, dark=TITANIUM_DARK) -> None:
    head = c.mask().circle(x, y, r)
    c.shadow(head, 0.5, 0.9, 0.9, 0.7)
    c.paint(head, conical(c, x, y, light, dark, turn))
    c.bevel(head, 1.0, 0.6)
    c.paint(c.mask().ray(turn, -r * 0.8, r * 0.8, r * 0.36, x, y), (14, 14, 17))


def spline_screw(c, x, y, turn) -> None:
    """Bezel screw with a five-spline socket in a bevelled well."""
    well = c.mask().circle(x, y, 11.2)
    c.paint(well, (9, 9, 11))
    c.bevel(well, 2.4, 0.95, sunken=True)
    head = c.mask().circle(x, y, 8.8)
    c.paint(head, conical(c, x, y, (246, 247, 250), (112, 117, 127), 35 + turn))
    c.bevel(head, 1.6, 0.8)
    socket = c.mask().circle(x, y, 2.9)
    for i in range(5):
        socket.ray(turn + i * 72, 0, 6.1, 2.3, x, y)
    c.paint(socket, (10, 10, 13))
    c.bevel(socket, 0.8, 0.8, sunken=True)


def spiral(c, x, y, r0, r1, turns, width, start=0.0) -> Mask:
    n = int(turns * 90)
    line = []
    for i in range(n + 1):
        dx, dy = direction(start + i * 4)
        rad = r0 + (r1 - r0) * i / n
        line.append((dx, dy, rad))
    outer = [(x + dx * (r + width / 2), y + dy * (r + width / 2)) for dx, dy, r in line]
    inner = [(x + dx * (r - width / 2), y + dy * (r - width / 2)) for dx, dy, r in line]
    m = c.mask()
    for i in range(n):
        m.poly([outer[i], outer[i + 1], inner[i + 1], inner[i]])
    return m


def strut(m: Mask, p, q, w0, w1, slot=0.0, trim=(0.25, 0.75)) -> Mask:
    """A tapered bridge arm, optionally with a lightening slot (cut after all arms are drawn)."""
    length = math.dist(p, q)
    ux, uy = (q[0] - p[0]) / length, (q[1] - p[1]) / length

    def quad(t0, t1, k):
        a = (w0 + (w1 - w0) * t0) * k / 2
        b = (w0 + (w1 - w0) * t1) * k / 2
        x0, y0, x1, y1 = p[0] + ux * length * t0, p[1] + uy * length * t0, p[0] + ux * length * t1, p[1] + uy * length * t1
        return [(x0 - uy * a, y0 + ux * a), (x1 - uy * b, y1 + ux * b), (x1 + uy * b, y1 - ux * b), (x0 + uy * a, y0 - ux * a)]

    if slot:
        return m.poly(quad(trim[0], trim[1], slot), 0)
    return m.poly(quad(0, 1, 1))


def arms(m: Mask, spec) -> Mask:
    for p, q, w0, w1, *_ in spec:
        strut(m, p, q, w0, w1)
    return m


def slots(m: Mask, spec) -> Mask:
    for p, q, w0, w1, k, *trim in spec:
        if k:
            strut(m, p, q, w0, w1, k, trim[0] if trim else (0.25, 0.75))
    return m


# --------------------------------------------------------------------------- movement

BARREL, UPPER, CENTRE, BALANCE = (-60, -104), (64, -106), (0, 0), (0, 126)


def base_plate(c: Canvas) -> None:
    """The far wall of the cavity: a barely lit lattice on black."""
    m = c.mask()
    for k in range(-9, 10):
        m.line((k * 44 - 260, -260), (k * 44 + 260, 260), 5)
        m.line((k * 44 + 260, -260), (k * 44 - 260, 260), 5)
    c.paint(m, mix((24, 25, 30), (9, 9, 11), np.hypot(c.x, c.y) / 230))
    c.bevel(m, 1.2, 0.30)


def barrel(c: Canvas) -> None:
    x, y = BARREL
    gear(c, x, y, 52, 72, RHODIUM, RHODIUM_DARK, spokes=0, tooth=2.8, rim=8, hub=0)
    c.paint(c.mask().circle(x, y, 41.5), (5, 5, 7))
    spring = spiral(c, x, y, 13, 39, 6.5, 2.1, 40)
    c.paint(spring, conical(c, x, y, (222, 228, 240), (74, 84, 108), 20))
    c.bevel(spring, 0.8, 0.5)
    lip = c.mask().circle(x, y, 43.4).circle(x, y, 40.6, 0)
    c.paint(lip, conical(c, x, y, RED_LIGHT, RED_DARK, -35))
    c.bevel(lip, 1.0, 0.6)
    # Ratchet wheel on the arbor: saw teeth.
    pts = []
    for i in range(18):
        for k, rad in ((0, 13.2), (0.92, 16.6)):
            dx, dy = direction((i + k) * 20)
            pts.append((x + dx * rad, y + dy * rad))
    ratchet = c.mask().poly(pts)
    c.shadow(ratchet, 0.8, 1.6, 1.6, 0.8)
    c.paint(ratchet, conical(c, x, y, BRASS, BRASS_DARK, 10))
    c.bevel(ratchet, 1.0, 0.7)


def gear_train(c: Canvas) -> None:
    dim = (150, 154, 163), (48, 51, 60)
    gear(c, -100, 6, 33, 44, *dim, spokes=6, turn=8)
    gear(c, 104, -52, 28, 40, BRASS, BRASS_DARK, spokes=5, turn=20)
    gear(c, 100, 60, 33, 48, *dim, spokes=5, turn=11)
    gear(c, *UPPER, 45, 64, RHODIUM, RHODIUM_DARK, spokes=6, turn=14, rim=5.5, spoke=3.4, hub=9)
    inner = c.mask().circle(*UPPER, 25).circle(*UPPER, 21.5, 0)
    c.paint(inner, conical(c, *UPPER, RED_LIGHT, RED_DARK, -35))
    c.bevel(inner, 1.0, 0.6)
    gear(c, *CENTRE, 46, 70, BRASS, BRASS_DARK, spokes=5, turn=0, rim=5, spoke=3.6, hub=11)
    gear(c, 58, 56, 31, 46, RHODIUM, RHODIUM_DARK, spokes=5, turn=30)
    gear(c, -60, 50, 30, 42, BRASS, BRASS_DARK, spokes=5, turn=12)
    pinion(c, -100, 6, 11, 12, BRASS, BRASS_DARK)
    pinion(c, 104, -52, 10, 11, RHODIUM, RHODIUM_DARK)
    pinion(c, 100, 60, 11, 12, BRASS, BRASS_DARK)
    pinion(c, 58, 56, 10, 11, BRASS, BRASS_DARK)
    pinion(c, -60, 50, 10, 11, RHODIUM, RHODIUM_DARK)
    # Escape wheel: hooked teeth beside the balance.
    x, y = -84, 108
    pts = []
    for i in range(15):
        for k, rad in ((0, 15), (0.55, 16), (0.75, 23), (0.95, 23)):
            dx, dy = direction((i + k) * 24)
            pts.append((x + dx * rad, y + dy * rad))
    wheel = c.mask().poly(pts).circle(x, y, 12, 0)
    for i in range(4):
        wheel.ray(i * 90 + 20, 0, 13, 2.4, x, y)
    wheel.circle(x, y, 4)
    c.shadow(wheel, 1.2, 2.2, 1.8, 0.8)
    c.paint(wheel, conical(c, x, y, (244, 246, 250), RHODIUM_DARK, 60))
    c.bevel(wheel, 0.9, 0.7)


def bridges(c: Canvas) -> None:
    pvd = B.brushed(c, PVD, PVD_DARK, 0.12, seed=3)
    red = B.brushed(c, (232, 24, 42), (132, 6, 20), 0.1, seed=4)

    # Red anodised truss, one level below the titanium bridges.
    low = [(BARREL, (0, -146), 11, 9, 0), (UPPER, (0, -146), 11, 9, 0),
           ((-176, -44), BARREL, 17, 10, 0.44, (0.14, 0.66)), ((176, -44), UPPER, 17, 10, 0.44, (0.14, 0.66)),
           ((-176, 84), (-60, 50), 17, 9, 0.44, (0.14, 0.74)), ((176, 84), (58, 56), 17, 9, 0.44, (0.14, 0.74))]
    m = slots(arms(c.mask(), low), low)
    machined(c, m, red, (255, 150, 150), (74, 0, 10), 1.0, 0.85, 2.6)

    spec = [((-150, -194), BARREL, 32, 16, 0.50, (0.36, 0.80)), (BARREL, CENTRE, 17, 22, 0.44, (0.22, 0.72)),
            (CENTRE, UPPER, 22, 17, 0.44, (0.28, 0.78)), (UPPER, (150, -194), 16, 32, 0.50, (0.20, 0.64)),
            ((-176, 8), (-100, 6), 26, 14, 0.46, (0.12, 0.78)),
            (CENTRE, (-60, 50), 21, 15, 0.42, (0.38, 0.80)), ((-60, 50), (-150, 190), 15, 32, 0.50, (0.16, 0.68)),
            (CENTRE, (58, 56), 21, 15, 0.42, (0.38, 0.80)), ((58, 56), (150, 190), 15, 32, 0.50, (0.16, 0.68)),
            ((0, -146), (0, -214), 13, 34, 0.46, (0.16, 0.8))]
    # The arms grow out of a frame that runs under the chapter ring.
    m = arms(inset_ring(c, 38, 13), spec)
    for x, y, r in ((*BARREL, 13), (*UPPER, 13), (*CENTRE, 25), (-60, 50, 11.5), (58, 56, 11.5), (-100, 6, 10.5), (0, -146, 10.5)):
        m.circle(x, y, r)
    slots(m, spec)
    machined(c, m, pvd, (240, 243, 248), (22, 23, 28), 1.3, 0.9, 3.8)
    ring = c.mask().circle(0, 0, 20.5).circle(0, 0, 17.8, 0)
    c.paint(ring, conical(c, 0, 0, RED_LIGHT, RED_DARK, -35))
    c.bevel(ring, 0.9, 0.6)

    for x, y, r in ((*BARREL, 5.6), (*UPPER, 5.6), (-60, 50, 4.6), (58, 56, 4.6), (-100, 6, 4.2), (0, -146, 4.0)):
        jewel(c, x, y, r)
    for x, y, r in ((104, -52, 3.6), (100, 60, 3.8), (-84, 108, 3.4)):
        jewel(c, x, y, r, TITANIUM, TITANIUM_DARK)
    for x, y, t in ((-131, -172, 65), (131, -172, 15), (-133, 163, 20), (133, 163, 80)):
        slotted_screw(c, x, y, 3.6, t)


def balance(c: Canvas) -> None:
    x, y = BALANCE
    pit = c.mask().circle(x, y, 57)
    c.shadow(pit, 0, 0, 2.5, 0.9)
    c.paint(pit, (3, 3, 4))
    collar = c.mask().circle(x, y, 57).circle(x, y, 53.5, 0)
    c.paint(collar, conical(c, x, y, PVD, PVD_DARK, -35))
    c.bevel(collar, 1.4, 0.7)
    hair = spiral(c, x, y, 9, 28, 5, 1.15, 80)
    c.paint(hair, conical(c, x, y, (176, 198, 240), (72, 92, 150), 20))
    wheel = c.mask().circle(x, y, 47).circle(x, y, 40.5, 0)
    for i in range(4):
        wheel.ray(45 + i * 90, 0, 42, 4, x, y)
    wheel.circle(x, y, 8)
    c.shadow(wheel, 1.4, 2.6, 2.2, 0.8)
    c.paint(wheel, conical(c, x, y, (250, 226, 172), (132, 94, 44), 35))
    c.bevel(wheel, 1.4, 0.85)
    weights = c.mask()
    for i in range(8):
        dx, dy = direction(i * 45 + 22.5)
        weights.poly(B.rotate([(-4.6, -3.4), (4.6, -3.4), (4.6, 3.4), (-4.6, 3.4)], i * 45 + 22.5, x + dx * 45, y + dy * 45))
    B.applied(c, weights, conical(c, x, y, (255, 226, 146), (176, 116, 40), 0), 1.2, 0.85, 0.7)
    slits = c.mask()
    for i in range(8):
        slits.ray(i * 45 + 22.5, 42.6, 47.4, 1.1, x, y)
    c.paint(slits, (60, 34, 8))

    # Shock-absorber bridge: a red wishbone holding the balance staff from below.
    ends = ((-74, 194), (74, 194))
    spec = [(BALANCE, e, 15, 20, 0.44, (0.26, 0.76)) for e in ends]
    m = arms(c.mask(), spec).circle(x, y, 14)
    for e in ends:
        m.circle(*e, 10.5)
    slots(m, spec)
    machined(c, m, B.brushed(c, (236, 26, 44), (140, 6, 22), 0.1, seed=6), (255, 172, 170), (70, 0, 10), 1.1, 0.9, 3.4)
    for e, t in zip(ends, (30, -50)):
        slotted_screw(c, *e, 4.6, t)
    setting = c.mask().circle(x, y, 10)
    B.applied(c, setting, conical(c, x, y, GOLD, GOLD_DARK, -30), 1.2, 0.8, 0.6)
    c.paint(c.mask().circle(x, y, 7.6), (24, 16, 8))
    lyre = c.mask()
    for i in range(3):
        lyre.ray(i * 120, 3, 8.4, 2.0, x, y)
    c.paint(lyre, GOLD)
    jewel(c, x, y, 3.6)


# --------------------------------------------------------------------------- case and dial


def inset_ring(c: Canvas, inset: float, width: float) -> Mask:
    return c.mask().ring(0, 0, CX - inset, CY - inset, CORNER - inset, width)


def case(c: Canvas) -> None:
    ring = inset_ring(c, 0, 26)
    c.paint(ring, carbon(c))
    c.bevel(ring, 3.4, 0.55)
    c.paint(inset_ring(c, 0.4, 1.0), mix((190, 194, 202), (40, 42, 48), (c.y + 251) / 420))
    for x, y in ((74, 238), (192, 118)):
        for sx in (-1, 1):
            for sy in (-1, 1):
                spline_screw(c, sx * x, sy * y, 17 * sx + 31 * sy)
    flange = inset_ring(c, 25, 4.2)
    c.shadow(flange, 0, 0, 1.4, 0.7)
    c.paint(flange, mix(RED_LIGHT, (168, 6, 22), (c.y + 251) / 502))
    c.bevel(flange, 1.8, 0.7)


def chapter_ring(c: Canvas, date: B.DateStyle) -> None:
    ring = inset_ring(c, 29.2, 14)
    c.shadow(ring, 1.4, 4.0, 3.4, 0.9)
    c.paint(ring, mix((34, 35, 41), (15, 15, 19), (c.y + 251) / 502))
    c.bevel(ring, 1.6, 0.6)
    a, b, r = CX - 31, CY - 31, CORNER - 31
    white, red = c.mask(), c.mask()
    for i in range(60):
        x, y = rr_ray(i * 6, a, b, r)
        dx, dy = direction(i * 6)
        if i % 5:
            white.line((x, y), (x - dx * 7, y - dy * 7), 1.5)
        else:
            red.line((x, y), (x - dx * 11, y - dy * 11), 4.2)
    c.paint(white, (244, 246, 250))
    c.paint(red, (255, 30, 46))
    c.bevel(red, 0.9, 0.35)

    a, b, r = CX - 41, CY - 41, CORNER - 41
    metal, lume = c.mask(), c.mask()
    for hour in range(12):
        x, y = rr_ray(hour * 30, a, b, r)
        offsets, half, length = ((-7.2, 7.2), 5.2, 28) if hour == 0 else ((0,), 5.6, 26)
        if hour == 3:
            length = max(a - date.x - date.dw - 6, 8)
        if hour == 6:
            length = 18
        for off in offsets:
            def plot(k):
                w, w1 = half - k, (half - k) * 0.72
                return B.rotate([(off - w, k), (off + w, k), (off + w1, length - k), (off - w1, length - k)], hour * 30, x, y)
            metal.poly(plot(0))
            lume.poly(plot(1.7))
    c.shadow(metal, 1.4, 3.2, 2.4, 0.9)
    c.paint(metal, B.brushed(c, TITANIUM, TITANIUM_DARK, 0.2))
    c.bevel(metal, 1.4, 0.8)
    c.paint(lume, LUME)
    c.bevel(lume, 0.8, 0.3, sunken=True)


# --------------------------------------------------------------------------- hands


def skeleton_hand(length, tail, base, wide, shoulder) -> B.Sprite:
    """Open sword hand: two titanium rails, a red cross-piece and a luminous tip."""
    c = B.hand_canvas()
    ys = -length * shoulder
    side = [(0.5, -length), (wide, ys), (base, -14), (base * 0.8, tail)]
    outline = side + [(-x, y) for x, y in reversed(side)]
    body = c.mask().poly(outline).circle(0, 0, 10.5)

    def half(y):
        return base + (wide - base) * (y + 14) / (ys + 14)

    y0, y1, rail = ys + 6, -21, 3.4
    window = c.mask().poly([(-half(y0) + rail, y0), (half(y0) - rail, y0), (half(y1) - rail, y1), (-half(y1) + rail, y1)])
    body = minus(body, window)
    c.shadow(body, 0, 0, 1.3, 0.95)
    c.paint(body, (252, 252, 254))
    c.over(body.arr() * (c.x > 0), (168, 173, 183))
    c.bevel(body, 1.0, 0.55)
    band = minus(c.mask().poly([(-wide, y0), (wide, y0), (wide, y0 - 5.4), (-wide, y0 - 5.4)]), minus(c.mask().rrect(0, 0, 40, 290), body))
    c.paint(band, RED)
    k = 1.3
    top = -length + 5
    tip = c.mask().poly([(0, top), (wide - k, ys - 0.6), (-(wide - k), ys - 0.6)])
    c.paint(tip, LUME)
    c.paint(c.mask().circle(0, 0, 8.6), conical(c, 0, 0, TITANIUM, TITANIUM_DARK))
    return B.crop_sprite(c)


def sweep_hand() -> B.Sprite:
    c = B.hand_canvas()
    needle = c.mask().poly([(-0.55, -174), (0.55, -174), (1.5, -12), (2.0, 18), (-2.0, 18), (-1.5, -12)])
    weight = c.mask().poly([(-2, 15), (2, 15), (6.4, 42), (4.4, 48), (-4.4, 48), (-6.4, 42)])
    weight.poly([(-0.9, 23), (0.9, 23), (3.7, 41), (2.8, 44.6), (-2.8, 44.6), (-3.7, 41)], 0)
    body = c.mask().circle(0, 0, 6.6)
    body.im = ImageChops.lighter(ImageChops.lighter(needle.im, weight.im), body.im)
    c.shadow(body, 0, 0, 1.2, 0.65)
    c.paint(body, (255, 34, 48))
    c.over(body.arr() * (c.x > 0) * 0.45, (170, 4, 20))
    c.bevel(body, 0.9, 0.35)
    c.paint(c.mask().poly([(-0.55, -174), (0.55, -174), (0.75, -152), (-0.75, -152)]), LUME)
    return B.crop_sprite(c)


def centre_cap() -> B.Sprite:
    c = Canvas(48, 48, 24, 24)
    disc = c.mask().circle(0, 0, 7.8)
    c.shadow(disc, 0, 0.6, 1.2, 0.6)
    c.paint(disc, conical(c, 0, 0, (250, 251, 253), (110, 115, 125), -35))
    c.bevel(disc, 1.4, 0.7)
    ring = c.mask().circle(0, 0, 5.0)
    c.paint(ring, RED)
    c.bevel(ring, 0.8, 0.4, sunken=True)
    pin = c.mask().circle(0, 0, 2.6)
    c.paint(pin, (226, 229, 234))
    c.bevel(pin, 0.9, 0.6)
    return B.Sprite(c.image().crop([14 * S, 14 * S, 34 * S, 34 * S]), 10, 10)


def rm_skeleton() -> B.Face:
    c = LocalCanvas(B.W, B.H, CX, CY, (0, 0, 0))
    base_plate(c)
    gear_train(c)
    barrel(c)
    bridges(c)
    balance(c)
    # The walls of the case shade the edge of the movement.
    inner = c.mask().rrect(0, 0, CX - 43, CY - 43, CORNER - 43)
    inv = Mask(c)
    inv.im = ImageChops.invert(inner.im)
    c.over(inv.blurred(9, 0, 3) * 0.75, (0, 0, 0))
    date = B.DateStyle(121, 0, (250, 251, 253), dw=14)
    chapter_ring(c, date)
    case(c)
    B.date_window(c, date, (8, 8, 10), (150, 154, 163), (54, 57, 65), 3.2, 3)
    c.paint(c.mask().ring(date.x, date.y, date.dw + 4.6, date.dh / 2 + 1.6, 3.4, 1.1), RED)
    return B.Face(NAME, c, skeleton_hand(106, 17, 6.6, 11.5, 0.56), skeleton_hand(160, 22, 5.6, 9.2, 0.58),
                  sweep_hand(), centre_cap(), date)


# --------------------------------------------------------------------------- EZIP


def ezip_on_phone(images: dict[str, Image.Image], work: Path) -> dict[str, bytes]:
    """Convert images with libezip.so; the phone directory is always removed."""
    def adb(*args):
        r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=180)
        if r.returncode:
            raise RuntimeError(f"adb {args[0]} failed: {r.stdout}{r.stderr}")
        return r.stdout

    (work / "in").mkdir()
    lines = []
    for key, im in images.items():
        im.save(work / "in" / f"{key}.png")
        fmt = "rgb565a" if im.mode == "RGBA" or "transparency" in im.info else "rgb565"
        # libezip dithers true colour but not palettes, which need type 1 to come out as RGB565.
        kind = 1 if im.mode == "P" else 0
        lines.append(f"{DEVICE_DIR}/in/{key}.png {DEVICE_DIR}/out/{key}.bin {fmt} {kind} 1 1")
    (work / "manifest.txt").write_text("\n".join(lines) + "\n")
    try:
        adb("shell", f"rm -rf {DEVICE_DIR} && mkdir -p {DEVICE_DIR}")
        adb("push", str(EZIP_LIB), str(EZIP_DEX), str(work / "in"), str(work / "manifest.txt"), DEVICE_DIR)
        # Android refuses to load a dex file that is writable.
        print(adb("shell", f"cd {DEVICE_DIR} && chmod 444 {EZIP_DEX.name} && CLASSPATH={DEVICE_DIR}/{EZIP_DEX.name} "
                           f"app_process / com.sifli.ezip.sifliEzipUtil {DEVICE_DIR}/manifest.txt").strip())
        adb("pull", f"{DEVICE_DIR}/out", str(work))
    finally:
        subprocess.run(["adb", "shell", f"rm -rf {DEVICE_DIR}"], timeout=60)
    return {key: (work / "out" / f"{key}.bin").read_bytes() for key in images}


def ezip_decode(blob: bytes) -> Image.Image:
    """Decode an EZIP file: PNG-filtered rows, deflated in blocks."""
    head = struct.unpack("<I", blob[:4])[0]
    cf, w, h = head & 31, head >> 10 & 0x7FF, head >> 21
    bpp, body = {1: 2, 2: 3}[cf], blob[4:]
    end = struct.unpack(">I", body[:4])[0]
    rows, count = struct.unpack(">HH", body[16:20])
    offsets = [*struct.unpack(f">{count}I", body[20:20 + 4 * count]), end]
    stride, out = w * bpp, []
    for i in range(count):
        # The blocks carry no final-block marker, so they need a streaming inflater.
        data = zlib.decompressobj(-15).decompress(body[offsets[i]:offsets[i + 1]])
        if len(data) != min(rows, h - i * rows) * (stride + 1):
            raise ValueError(f"EZIP block {i} is incomplete")
        prev = [0] * stride
        for p in range(0, len(data), stride + 1):
            kind, row = data[p], list(data[p + 1:p + 1 + stride])
            for j in range(stride):
                left, up = row[j - bpp] if j >= bpp else 0, prev[j]
                corner = prev[j - bpp] if j >= bpp else 0
                if kind == 4:
                    e = left + up - corner
                    pa, pb, pc = abs(e - left), abs(e - up), abs(e - corner)
                    guess = left if pa <= pb and pa <= pc else up if pb <= pc else corner
                else:
                    guess = (0, left, up, (left + up) >> 1)[kind]
                row[j] = (row[j] + guess) & 255
            out.append(row)
            prev = row
    px = np.array(out, np.uint8).reshape(h, w, bpp)
    v = px[..., 0].astype(np.uint16) | px[..., 1].astype(np.uint16) << 8
    r, g, b = v >> 11, v >> 5 & 63, v & 31
    alpha = px[..., 2] if bpp == 3 else np.full((h, w), 255)
    return Image.fromarray(np.dstack([r << 3 | r >> 2, g << 2 | g >> 4, b << 3 | b >> 2, alpha]).astype(np.uint8), "RGBA")


def to_565(im: Image.Image) -> Image.Image:
    """Round to RGB565 with the low bits clear: libezip then adds less dither noise, so files shrink."""
    top = np.array([31, 63, 31])
    levels = np.round(np.asarray(im.convert("RGB")) / 255 * top).astype(np.uint8)
    return Image.fromarray(levels << np.array([3, 2, 3], np.uint8))


def with_hidden_colour(im: Image.Image) -> Image.Image:
    """Give transparent pixels the edge colour that encode_alpha chooses."""
    px = np.array(im)
    bled = np.asarray(B.decode(pack_qjs.align_and_sign(B.encode_alpha(im), False)))
    clear = px[..., 3] == 0
    px[clear, :3] = bled[clear, :3]
    return Image.fromarray(px, "RGBA")


decode_raw = B.decode


def decode_any(blob: bytes) -> Image.Image:
    return ezip_decode(blob) if blob[0] & 31 in (1, 2) else decode_raw(blob)


# --------------------------------------------------------------------------- build


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--art-only", type=Path, metavar="PNG", help="save the 410x502 screen to PNG and stop")
    args = parser.parse_args()

    face = rm_skeleton()
    dial = face.dial.image().convert("RGB")
    digits = B.digit_images(face.date)
    preview = B.render_preview(face, dial, digits)
    if args.art_only:
        B.THUMB_W, B.THUMB_H, B.THUMB_CORNER = B.W, B.H, CORNER
        B.render_preview(face, dial, digits).save(args.art_only)
        return 0

    images = {"bg": to_565(B.round_corners(B.reduce(dial), CORNER)), "thumb": to_565(preview),
              "cap": with_hidden_colour(B.reduce(face.cap.hi))}
    for i, im in enumerate(digits):
        images[f"d_{0x30 + i:x}"] = with_hidden_colour(B.reduce(im))

    out = B.DIST / f"{NAME}.zip"
    with tempfile.TemporaryDirectory() as tmp:
        files = ezip_on_phone(images, Path(tmp))
        for key, im in images.items():
            if files[key][0] & 31 != (2 if im.mode == "RGBA" else 1):
                raise RuntimeError(f"{key}: unexpected colour format {files[key][0] & 31}")
            got, want = np.asarray(ezip_decode(files[key]), np.int16), np.asarray(im.convert("RGBA"), np.int16)
            seen = want[..., 3] > 0
            error = np.abs(got - want)[seen].max() if got.shape == want.shape else 999
            if error > 17 or (got[..., 3] != want[..., 3]).any():
                raise RuntimeError(f"{key}: EZIP does not reproduce the image (error {error})")
        for key, sprite in (("hour", face.hour), ("min", face.minute), ("sec", face.second)):
            files[key] = B.encode_alpha(B.reduce(sprite.hi))
        pack = Path(tmp) / "pack"
        pack.mkdir()
        (pack / f"{NAME}_main.js").write_text(B.main_js(face))
        for key, data in files.items():
            (pack / f"{NAME}_{key}.bin").write_bytes(data)
        pack_qjs.pack_directory(pack, NAME, out, kind="qjs_wf")

    ok, errors = pack_qjs.verify_zip(out)
    if not ok:
        raise RuntimeError(str(errors))
    size = out.stat().st_size
    if size > MAX_ZIP_BYTES:
        raise RuntimeError(f"{size} bytes exceeds the {MAX_ZIP_BYTES} byte limit")

    # Rebuild the screen from the finished ZIP, with the positions in its script.
    B.decode = decode_any
    try:
        device = B.simulate(out, NAME)
    finally:
        B.decode = decode_raw
    small = B.round_corners(device.resize((B.THUMB_W, B.THUMB_H), Image.LANCZOS), B.THUMB_CORNER)
    diff = np.abs(np.asarray(small, np.int16) - np.asarray(preview, np.int16)).mean()
    if diff > 4:
        raise RuntimeError(f"packed files differ from the preview (mean error {diff:.2f})")

    png = B.PREVIEWS / f"{NAME}_preview.png"
    preview.save(png, optimize=True)
    for path in (out, png):
        shutil.copyfile(path, B.ASSETS / path.name)
    print(f"{NAME}: {size} bytes, {len(files) + 1} files, preview error {diff:.2f}")
    for key, data in files.items():
        print(f"  {key:6} cf={data[0] & 31} {len(data)} bytes")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
