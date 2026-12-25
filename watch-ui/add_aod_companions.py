#!/usr/bin/env python3
"""
Adds an Always-On Display companion to each mechanical watchface ZIP.

Every JW_<X>.zip gains dyn/dynamic_app/qjs_aod/AOD_<X>/ next to its unchanged qjs_wf files:
dim lume on pure black, hour and minute hands only. The background and cap are converted to
EZIP by libezip.so on a phone connected over adb; the hands stay uncompressed (cf=5) because
the watch rotates them. Running it again replaces the companions.

Usage: add_aod_companions.py [--art-only]     (--art-only draws the preview and changes no ZIP)
"""

from __future__ import annotations

import argparse
import io
import math
import os
import re
import tempfile
import zipfile
from concurrent.futures import ProcessPoolExecutor
from dataclasses import dataclass
from pathlib import Path

import numpy as np
from PIL import Image, ImageChops, ImageDraw

import build_mechanical_faces as B
import build_rm_skeleton as R
import pack_qjs
from build_mechanical_faces import CORNER, CX, CY, H, S, W, Mask, Sprite, direction, rotate, rr_ray
from build_rm_skeleton import LocalCanvas, eroded, minus

PREVIEW = B.PREVIEWS / "aod_all_preview.png"
MIN_BLACK = 0.92  # share of the screen that must be off, hands included
BLACK = (0, 0, 0)
HANDS = (("hour", 150), ("min", 153))


@dataclass
class Aod:
    dial: LocalCanvas
    hour: Sprite
    minute: Sprite
    cap: Sprite


# --------------------------------------------------------------------------- drawing


def dial_canvas() -> LocalCanvas:
    return LocalCanvas(W, H, CX, CY, BLACK)


def lume(c, m: Mask, color, rim: float = 1.0, edge: float = 0.5) -> None:
    """A lume plot: full brightness inside a darker rim, as if set into the dial."""
    c.paint(m, tuple(v * edge for v in color))
    c.paint(eroded(m, rim), color)


def outline(c, m: Mask, color, width: float) -> None:
    """A hollow part. The inside is black, so it hides whatever it passes over."""
    c.paint(m, BLACK)
    c.paint(minus(m, eroded(m, width)), color)


def hand(draw, hub: float, color, *shapes) -> Sprite:
    """Draw a hand and its hub over a thin black gap that separates crossing hands."""
    c = LocalCanvas(80, 290, 40, 225)
    body = c.mask().circle(0, 0, hub)
    for shape in shapes:
        body.poly(shape)
    gap = Mask(c)
    gap.im = body.im.filter(B.ImageFilter.MaxFilter(2 * S + 1))
    c.paint(gap, BLACK)
    draw(c)
    c.paint(c.mask().circle(0, 0, hub), color)
    return B.crop_sprite(c)


def mirrored(right_side):
    return list(right_side) + [(-x, y) for x, y in reversed(right_side)]


def capsule(length, tail, a):
    """Outline of a rounded baton with half-width `a`."""
    arc = [(a * math.cos(t), a * math.sin(t)) for t in np.linspace(0, math.pi, 40)]
    return [(x, tail - a + y) for x, y in arc] + [(-x, -length + a - y) for x, y in arc]


def cap(r: float, ring, middle, pin) -> Sprite:
    c = LocalCanvas(48, 48, 24, 24)
    c.paint(c.mask().circle(0, 0, r + 1), BLACK)
    c.paint(c.mask().circle(0, 0, r), ring)
    c.paint(c.mask().circle(0, 0, r - 1.8), middle)
    c.paint(c.mask().circle(0, 0, r * 0.32), pin)
    half = math.ceil(r) + 2
    box = [(24 - half) * S, (24 - half) * S, (24 + half) * S, (24 + half) * S]
    return Sprite(c.image().crop(box), half, half)


# --------------------------------------------------------------------------- faces


def tank() -> Aod:
    c = dial_canvas()
    rail_ink, index, blued = (56, 72, 104), (120, 136, 166), (112, 142, 200)

    # The corners of the day dial's railway track. Sleepers are square to the rails, because
    # radial ones only make sense on a complete track.
    a, b, gauge, step = 112, 160, 9, 10.5
    rail = c.mask()
    for sx in (-1, 1):
        for sy in (-1, 1):
            for inset in (0, gauge):
                x, y = a - inset, b - inset
                rail.line((sx * (x + 0.6), sy * y), (sx * (a - gauge - 4 * step), sy * y), 1.2)
                rail.line((sx * x, sy * (y + 0.6)), (sx * x, sy * (b - gauge - 5 * step)), 1.2)
            for k in range(6):
                width = 3.4 if k == 2 else 1.2
                if k < 5:
                    x = sx * (a - gauge - k * step)
                    rail.line((x, sy * b), (x, sy * (b - gauge)), width)
                y = sy * (b - gauge - k * step)
                rail.line((sx * a, y), (sx * (a - gauge), y), width)
    c.paint(rail, rail_ink)

    numerals = c.mask()
    for i, s, width in ((0, "XII", 54), (3, "III", 40), (6, "VI", 42), (9, "IX", 42)):
        x, y = rr_ray(i * 30, 151, 198, 62)
        numerals.text(s, x, y, "roman", 60, angle=i * 30, width=width, height=43)
    c.paint(numerals, index)

    def sword(length, wide, tail) -> Sprite:
        shape = mirrored([(0.6, -length), (wide, -length * 0.60), (2.6, -8), (2.2, tail)])
        return hand(lambda h: outline(h, h.mask().poly(shape), blued, 1.7), 6, blued, shape)

    return Aod(c, sword(90, 8.0, 18), sword(138, 6.6, 24), cap(7, blued, (14, 22, 44), blued))


def monaco() -> Aod:
    c = dial_canvas()
    ice, blue, red = (132, 152, 182), (28, 66, 150), (158, 22, 28)
    frames, bars, tips = c.mask(), c.mask(), c.mask()

    def bar(x, y, half, tip_side):
        frames.rrect(x, y, half + 1.8, 5.6, 2.0)
        bars.rrect(x, y, half, 3.6, 0.8)
        tips.rrect(x + tip_side * (half - 2.6), y, 2.6, 3.6, 0.6)

    for y in (-203, 203):
        for side in (-1, 1):
            bar(side * 15, y, 11.5, side)
    for side in (-1, 1):
        bar(side * 160, 0, 17, -side)
    c.paint(frames, blue)
    c.paint(bars, ice)
    c.paint(tips, red)

    def baton(length, tail, a) -> Sprite:
        shape = mirrored([(a - 1, -length), (a, -length + 1), (a, tail)])

        def draw(h):
            h.paint(h.mask().poly(shape), blue)
            h.paint(h.mask().rrect(0, -(length + 14) / 2, a - 1.6, (length - 14) / 2 - 1.6, 0.6), ice)

        return hand(draw, a + 3, blue, shape)

    return Aod(c, baton(102, 16, 5.6), baton(160, 20, 4.4), cap(7.5, ice, (8, 20, 52), red))


def nautilus() -> Aod:
    c = dial_canvas()
    mint = (88, 164, 134)
    plots = c.mask()
    for hour in range(12):
        x, y = rr_ray(hour * 30, 173, 219, 77)
        offsets, a, length = ((-7.5, 7.5), 4.4, 40) if hour == 0 else ((0,), 4.6, 34)
        for off in offsets:
            shape = [(px + off, py + length) for px, py in capsule(length, 0, a)]
            plots.poly(rotate(shape, hour * 30, x, y))
    lume(c, plots, mint)

    def baton(length, tail, a) -> Sprite:
        shape = capsule(length, tail, a)
        return hand(lambda h: lume(h, h.mask().poly(shape), mint), a + 3, tuple(v // 2 for v in mint), shape)

    return Aod(c, baton(100, 14, 6.0), baton(154, 18, 4.6), cap(7.5, mint, (8, 26, 20), mint))


def speedy() -> Aod:
    c = dial_canvas()
    green, white = (112, 156, 112), (148, 158, 142)
    marks = c.mask()
    for hour in range(1, 12):
        x, y = rr_ray(hour * 30, 169, 215, 72)
        marks.poly(rotate([(-2.8, 0), (2.8, 0), (2.8, 27), (-2.8, 27)], hour * 30, x, y))
    marks.poly([(-11.5, -215), (11.5, -215), (0, -181)])
    for side in (-1, 1):
        marks.circle(side * 19, -209, 4.4)
    lume(c, marks, green, 0.8)

    def baton(length, tail, base, tip) -> Sprite:
        shape = mirrored([(tip * 0.3, -length), (tip, -length + 9), (base, 0), (base * 0.8, tail)])
        return hand(lambda h: lume(h, h.mask().poly(shape), white, 0.9), base + 3, (92, 98, 90), shape)

    return Aod(c, baton(100, 14, 5.6, 4.2), baton(164, 18, 4.6, 3.0), cap(7, white, (16, 18, 16), white))


def rm_skeleton() -> Aod:
    c = dial_canvas()
    crimson, white, metal = (150, 12, 28), (164, 170, 166), (104, 108, 118)
    pips, plots = c.mask(), c.mask()
    for hour in range(12):
        deg = hour * 30
        x, y = rr_ray(deg, CX - 24, CY - 24, CORNER - 24)
        dx, dy = direction(deg)
        pips.line((x, y), (x - dx * 9, y - dy * 9), 4.2)
        x, y = rr_ray(deg, CX - 41, CY - 41, CORNER - 41)
        for off in (-7.6, 7.6) if hour == 0 else (0,):
            shape = [(off - 5.6, 0), (off + 5.6, 0), (off + 4.2, 22), (off - 4.2, 22)]
            plots.poly(rotate(shape, deg, x, y))
    c.paint(pips, crimson)
    outline(c, plots, white, 1.7)

    def skeleton(length, tail, base, wide, shoulder) -> Sprite:
        ys = -length * shoulder
        shape = mirrored([(0.6, -length), (wide, ys), (base, -14), (base * 0.8, tail)])

        def draw(h):
            body = h.mask().poly(shape)
            outline(h, body, metal, 1.9)

            def slab(y0, y1):
                part = h.mask().rrect(0, (y0 + y1) / 2, 40, (y1 - y0) / 2)
                part.im = ImageChops.multiply(part.im, body.im)
                return part

            h.paint(slab(-length, ys - 1), (196, 202, 198))
            h.paint(slab(ys - 1, ys + 5), crimson)

        return hand(draw, 8, metal, shape)

    return Aod(c, skeleton(106, 17, 6.4, 10.5, 0.62), skeleton(160, 22, 5.4, 8.4, 0.66),
               cap(7.8, crimson, (12, 12, 14), metal))


FACES = {"Tank": tank, "Monaco": monaco, "Nautilus": nautilus, "Speedy": speedy, "RMSkel": rm_skeleton}


# --------------------------------------------------------------------------- files


def reduce(im: Image.Image) -> Image.Image:
    """4x to 1x. A box filter does not ring, so the black around the lume stays exactly 0."""
    return im.resize((im.width // S, im.height // S), Image.BOX)


def indexed(im: Image.Image) -> Image.Image:
    """The same image with a palette. libezip dithers anything else, even pure black: a third of
    the screen would glow faintly."""
    px = np.asarray(im)
    colours, index = np.unique(px.reshape(-1, px.shape[2]), axis=0, return_inverse=True)
    if len(colours) > 256:
        raise RuntimeError(f"{len(colours)} colours do not fit a palette")
    out = Image.fromarray(index.reshape(px.shape[:2]).astype(np.uint8), "P")
    out.putpalette(colours[:, :3].tobytes())
    if im.mode == "RGBA":
        out.info["transparency"] = colours[:, 3].tobytes()
    return out


def cap_image(aod: Aod) -> Image.Image:
    """The cap in RGB565 colours, with 16 levels of edge transparency so that it fits a palette."""
    im = reduce(aod.cap.hi)
    im.putalpha(im.getchannel("A").point(lambda a: round(a / 17) * 17))
    im = R.with_hidden_colour(im)
    out = R.to_565(im).convert("RGBA")
    out.putalpha(im.getchannel("A"))
    return out


def main_js(name: str, aod: Aod) -> str:
    """Runtime script with the structure of the stock AOD_KHMI033301_main.js."""
    start = """
		this.bg = new img(this.root());
		this.bg.set_src(this.path() + "bg.bin");
		this.bg.set_pos(0,0);
"""
    resume = ""
    for (key, data_id), sp in zip(HANDS, (aod.hour, aod.minute)):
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
        resume += f"""
		this.pp_{key} = lv.app_db_get_val_percent({data_id});
		this.{key}.set_value(this.pp_{key}*(3600-0)/10000);"""
    start += f"""
		this.cap = new img(this.root());
		this.cap.set_src(this.path() + "cap.bin");
		this.cap.set_pos({CX - aod.cap.px},{CY - aod.cap.py});"""
    return f"""import * as lv from "lv"
import {{ app }} from "lvapp"
import {{ img }} from "/support_script/qjs/img.js"
import {{ pointer }} from "/support_script/qjs/pointer.js"
class {name} extends app {{
	constructor() {{
		super(0);
	}}
	start() {{{start}
	}}
	resume() {{{resume}
	}}
	pause() {{
		this.task();
	}}
}}
globalThis.{name} = {name};
"""


def draw_face(x: str) -> tuple[dict[str, bytes], dict[str, Image.Image]]:
    """Files that need no conversion, and the images that the phone converts."""
    aod = FACES[x]()
    files = {
        "main.js": main_js(f"AOD_{x}", aod).encode(),
        "hour.bin": B.encode_alpha(reduce(aod.hour.hi)),
        "min.bin": B.encode_alpha(reduce(aod.minute.hi)),
    }
    images = {"bg": R.to_565(reduce(aod.dial.image()).convert("RGB")), "cap": cap_image(aod)}
    return files, images


def check_ezip(key: str, blob: bytes, im: Image.Image) -> None:
    cf = 2 if im.mode == "RGBA" else 1
    if blob[0] & 31 != cf:
        raise RuntimeError(f"{key}: expected cf={cf}, got cf={blob[0] & 31}")
    got, want = np.asarray(R.ezip_decode(blob), np.int16), np.asarray(im.convert("RGBA"), np.int16)
    if got.shape != want.shape or (got[..., 3] != want[..., 3]).any():
        raise RuntimeError(f"{key}: EZIP size or alpha differs from the image")
    if np.abs(got - want)[want[..., 3] > 0].max() > 7:  # only the low bits, which RGB565 drops
        raise RuntimeError(f"{key}: EZIP colours differ from the image")
    if got[..., :3][(want[..., :3] == 0).all(axis=2) & (want[..., 3] > 0)].any():
        raise RuntimeError(f"{key}: black pixels are lit after conversion")


def screen(name: str, read) -> Image.Image:
    """Rebuild the 410x502 screen at 10:10 from signed files, placed as their script says."""
    js = read("main.js")[:-4].decode()

    def nums(key, method):
        return tuple(map(int, re.search(rf"this\.{key}\.{method}\((\d+),(\d+)\)", js).groups()))

    im = R.decode_any(read("bg.bin"))
    if im.size != (W, H):
        raise RuntimeError(f"{name}: background is {im.size}")
    for (key, _), deg in zip(HANDS, (305.0, 60.0)):
        pos, pivot = nums(key, "set_pos"), nums(key, "set_pivot")
        if (pos[0] + pivot[0], pos[1] + pivot[1]) != (CX, CY):
            raise RuntimeError(f"{name}: {key} hand does not turn about ({CX}, {CY})")
        B.place(im, R.decode_any(read(f"{key}.bin")), *pos, pivot, deg)
    B.place(im, R.decode_any(read("cap.bin")), *nums("cap", "set_pos"))
    return im.convert("RGB")


def black_share(im: Image.Image) -> float:
    return float((np.asarray(im) == 0).all(axis=2).mean())


def merge(target: Path, name: str, signed: dict[str, bytes]) -> bytes:
    """The ZIP with the companion added. AOD files come first, as in the stock archives."""
    prefix = f"dyn/dynamic_app/qjs_aod/{name}/"
    out = io.BytesIO()
    with zipfile.ZipFile(target) as old, zipfile.ZipFile(out, "w", zipfile.ZIP_STORED) as new:
        for key in sorted(signed):
            new.writestr(f"{prefix}{name}_{key}", signed[key])
        for info in old.infolist():
            if not info.filename.startswith(prefix):
                new.writestr(info, old.read(info))
    return out.getvalue()


def check_zip(path: Path, x: str, before: dict[str, bytes]) -> None:
    ok, errors = pack_qjs.verify_zip(path)
    if not ok:
        raise RuntimeError(f"{path}: {errors}")
    with zipfile.ZipFile(path) as zf:
        after = {n: zf.read(n) for n in zf.namelist()}
        if len(after) != len(zf.namelist()):
            raise RuntimeError(f"{path}: duplicate entries")
    for main in (f"qjs_wf/JW_{x}/JW_{x}_main.js", f"qjs_aod/AOD_{x}/AOD_{x}_main.js"):
        if f"dyn/dynamic_app/{main}" not in after:
            raise RuntimeError(f"{path}: {main} is missing")
    faces = {n: data for n, data in after.items() if "/qjs_wf/" in n}
    if faces != before or len(after) != len(before) + 5:
        raise RuntimeError(f"{path}: the watchface files changed")


def contact_sheet(screens: dict[str, Image.Image]) -> Image.Image:
    """All faces side by side, on grey so that the edge of each black screen is visible."""
    gap, label = 30, 50
    sheet = Image.new("RGB", (gap + (W + gap) * len(screens), H + 2 * gap + label), (44, 46, 52))
    mask = Image.new("L", (W * S, H * S), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, W * S - 1, H * S - 1], radius=CORNER * S, fill=255)
    mask = mask.resize((W, H), Image.LANCZOS)
    d = ImageDraw.Draw(sheet)
    f = B.font("sans", 24 / S)
    for i, (x, im) in enumerate(screens.items()):
        left = gap + (W + gap) * i
        sheet.paste(im, (left, gap), mask)
        d.text((left + W / 2, H + gap + label / 2 + 6), f"AOD_{x}", font=f, fill=(214, 217, 223), anchor="mm")
    return sheet


# --------------------------------------------------------------------------- build


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--art-only", action="store_true", help="draw the preview without the phone; change no ZIP")
    args = parser.parse_args()

    with ProcessPoolExecutor(min(len(FACES), os.cpu_count() or 1)) as pool:
        drawn = dict(zip(FACES, pool.map(draw_face, FACES)))

    if args.art_only:
        for files, images in drawn.values():
            files["bg.bin"], files["cap.bin"] = B.encode_opaque(images["bg"]), B.encode_alpha(images["cap"])
    else:
        images = {f"AOD_{x}_{key}": im for x, (_, ims) in drawn.items() for key, im in ims.items()}
        with tempfile.TemporaryDirectory() as tmp:
            blobs = R.ezip_on_phone({key: indexed(im) for key, im in images.items()}, Path(tmp))
        for key, im in images.items():
            check_ezip(key, blobs[key], im)
        for x, (files, ims) in drawn.items():
            files.update({f"{key}.bin": blobs[f"AOD_{x}_{key}"] for key in ims})

    signed = {x: {k: pack_qjs.align_and_sign(v, k.endswith(".js")) for k, v in files.items()}
              for x, (files, _) in drawn.items()}
    screens = {x: screen(f"AOD_{x}", files.__getitem__) for x, files in signed.items()}
    for x, im in screens.items():
        share = black_share(im)
        # Measured on the files: rotating the hands for the preview overshoots at thin edges.
        parts = [np.asarray(R.decode_any(signed[x][f"{key}.bin"])) for key in ("bg", "hour", "min", "cap")]
        peak = max(part[..., :3][part[..., 3] > 0].max() for part in parts)
        print(f"AOD_{x}: {share:.1%} black at 10:10, brightest channel {peak}")
        if share < MIN_BLACK:
            raise RuntimeError(f"AOD_{x}: only {share:.1%} of the screen is black")

    if not args.art_only:
        # Build and check every archive before replacing any of them.
        ready = []
        try:
            for x, files in signed.items():
                for folder in (B.DIST, B.ASSETS):
                    target = folder / f"JW_{x}.zip"
                    with zipfile.ZipFile(target) as zf:
                        before = {n: zf.read(n) for n in zf.namelist() if "/qjs_wf/" in n}
                    temp = target.with_suffix(".zip.tmp")
                    ready.append((temp, target))
                    temp.write_bytes(merge(target, f"AOD_{x}", files))
                    check_zip(temp, x, before)
            for temp, target in ready:
                temp.replace(target)
                print(f"{target}: {target.stat().st_size} bytes")
        finally:
            for temp, _ in ready:
                temp.unlink(missing_ok=True)
        for x, files in signed.items():
            print(f"AOD_{x}: " + ", ".join(f"{k} {len(v)}" for k, v in sorted(files.items())))

    contact_sheet(screens).save(PREVIEW, optimize=True)
    print(PREVIEW)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
