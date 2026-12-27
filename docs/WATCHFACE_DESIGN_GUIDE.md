# Mechanical Watchface Design & Build Guide (`KW333_MI` / SiFli `SF32LB551`)

> **Audience**: Any developer or AI agent designing, rendering, EZIP-encoding, packaging, and verifying standalone custom QuickJS + LVGL watchface `.zip` packages (with matching Always-On Display companions) for the `410 × 502` AMOLED Cellairis ULTIMA PRO (`KW333_MI`, SiFli `SF32LB551`).
>
> **Self-contained**: Every format specification, data ID, QuickJS template, binary header, CRC-32/MPEG-2 packer, and verification step needed to build a working watchface from scratch is included in this document — no external files or repo scripts are required.
>
> **Final deliverable**: A standalone, verified `JW_<Short>.zip` archive (plus an optional `244 × 300` preview PNG) that can be copied to any Android phone (USB, Quick Share, cloud, chat, etc.) and pushed straight to the watch via **Meridian → Watchface Studio → Pick Custom `.zip`** — **no APK rebuild and no ADB connection required to install**.
>
> Everything in this guide has been **hardware-verified** on real silicon. Following these rules avoids every known pitfall (black screens, name truncation, dithered AOD glow, and misaligned hands).

---

## 1. Display Geometry & Coordinate System

| Property | Exact Value |
| :--- | :--- |
| **Display Resolution** | `410 × 502` px (AMOLED, CO5300) |
| **Display Corner Radius** | `108` px (squircle / rounded rectangle) |
| **Dial Center `(cx, cy)`** | `(205, 251)` |
| **Watch-Picker Thumbnail** | `244 × 300` px, corner radius `64` px on `#000000` |
| **Supersampling Canvas** | `1640 × 2008` px (4× supersampling → `LANCZOS` downsample to `410 × 502`) |

---

## 2. Non-Negotiable Hardware Rules (Verified on Real Silicon)

1. **Keep Watchface IDs `<= 12` Characters (`15` max)**:
   - The watch firmware stores watchface names in a 16-byte C buffer (`15` chars + NUL).
   - A 16-char ID (e.g., `JW_TankClassique`) truncates to 15 chars, causing a **black screen** on load and an orphaned entry in the picker.
   - **Rule**: Always name watchfaces `JW_<Short>` (7–12 chars total, ASCII alphanumeric + `_` only, e.g., `JW_Tank`, `JW_Monaco`, `JW_Nautilus`, `JW_Speedy`) and matching AODs `AOD_<Short>` (exact same suffix).
2. **Use Native SiFli EZIP (`cf=1` / `cf=2`) for Static Images — NEVER `cf=4`**:
   - Uncompressed `cf=4` (`LV_IMG_CF_TRUE_COLOR`) backgrounds render as a **black screen** on this watch's LVGL build.
   - **Exact required formats per asset**:

     | Asset | LVGL `cf` | Encoding | Notes |
     | :--- | :---: | :--- | :--- |
     | `<ID>_bg.bin` (`410×502`) | `1` | SiFli EZIP (`rgb565`, `color=0, bin=1, board=1`) | Opaque dial background |
     | `<ID>_thumb.bin` (`244×300`) | `1` | SiFli EZIP (`rgb565`, `color=0, bin=1, board=1`) | Rendered at `10:10:32`, date `25` |
     | `<ID>_cap.bin` | `2` | SiFli EZIP (`rgb565a`, `color=0, bin=1, board=1`) | Center pinion cap with alpha |
     | `<ID>_d_30.bin` .. `_d_39.bin` | `2` | SiFli EZIP (`rgb565a`, `color=0, bin=1, board=1`) | Bitmap digits `'0'`..`'9'` (ASCII hex `30`..`39`) |
     | `<ID>_hour.bin`, `_min.bin`, `_sec.bin` | `5` | Uncompressed `LV_IMG_CF_TRUE_COLOR_ALPHA` (RGB565 LE + Alpha8, 3 B/px) | LVGL rotates pointers live and needs direct pixel access |

3. **AOD True-Black Dither Prevention**:
   - SiFli's `libezip.so` dithers 24-bit RGB PNGs to RGB565, which turns pure `#000000` black into faint glowing pixels (~34% of the AMOLED panel lit).
   - **Rule**: Convert AOD background PNGs to **palette (indexed mode `P`) PNGs** with palette index `0 = (0, 0, 0)` before passing them to `libezip.so`. Palette PNGs bypass dithering so **96–97%+** of AMOLED pixels stay true `#000000` off.
4. **Mandatory 4-Byte Alignment + Little-Endian CRC-32/MPEG-2 Trailer**:
   - Every file in the `.zip` (both `.js` and `.bin`) must be padded to a multiple of 4 bytes (`0x20` ASCII space for `.js`, `0x00` NUL for `.bin`), followed by a 4-byte little-endian **CRC-32/MPEG-2** (`poly=0x04C11DB7, init=0xFFFFFFFF, refin=False, refout=False, xorout=0x00000000`).
   - EZIP encoders do **not** append this CRC — always sign every file with the packer in Section 6.
5. **Never Use Built-In FreeType Fonts for Dial Text or Dates**:
   - Built-in FreeType fonts are small, inconsistent, and large sizes (`>64 px`) risk SRAM OOM on `SF32LB551`.
   - Always bake dial typography into the 4× supersampled `bg.bin`, and render dynamic numbers using custom bitmap font images (`d_30.bin`..`d_39.bin`) via `label.set_font_image(0, 0, this.path() + "d_", 0)`.
6. **Target ZIP Size**:
   - Keep complete `.zip` archives (active face + AOD companion) under **~380 KB** for fast (~12–18 s) BLE uploads. Trim transparent margins on `cf=5` hand images tightly (`w × h × 3` bytes each).
7. **Safety Boundary**:
   - Only ever package files under `dyn/dynamic_app/qjs_wf/` and `dyn/dynamic_app/qjs_aod/` (or `qjs_app/`). Never target `/images/ezip/` or system partitions — firmware error cleanup (`app_fat_manager_remove_js_file`) deletes the parent directory on failure.

---

## 3. Package Directory Layout

A single `.zip` installs both the active watchface and its matching AOD companion:

```text
dyn/dynamic_app/
├── qjs_wf/
│   └── JW_<Short>/
│       ├── JW_<Short>_main.js      # Active watchface entry (super(1))
│       ├── JW_<Short>_thumb.bin    # 244x300 EZIP cf=1
│       ├── JW_<Short>_bg.bin       # 410x502 EZIP cf=1
│       ├── JW_<Short>_hour.bin     # Pointer cf=5 (pointing UP at 12)
│       ├── JW_<Short>_min.bin      # Pointer cf=5 (pointing UP at 12)
│       ├── JW_<Short>_sec.bin      # Pointer cf=5 (pointing UP at 12)
│       ├── JW_<Short>_cap.bin      # Center pinion cap EZIP cf=2
│       └── JW_<Short>_d_30..39.bin # Date digits '0'..'9' EZIP cf=2
└── qjs_aod/
    └── AOD_<Short>/
        ├── AOD_<Short>_main.js     # AOD entry (super(0), NO second hand)
        ├── AOD_<Short>_bg.bin      # 410x502 true-black palette EZIP cf=1
        ├── AOD_<Short>_hour.bin    # Dim lume pointer cf=5
        ├── AOD_<Short>_min.bin     # Dim lume pointer cf=5
        └── AOD_<Short>_cap.bin     # Dim center cap EZIP cf=2
```

- Always keep three identifiers identical:
  1. Folder name: `JW_<Short>` (and `AOD_<Short>`)
  2. Entry script: `JW_<Short>_main.js` (and `AOD_<Short>_main.js`)
  3. Global export: `globalThis.JW_<Short> = JW_<Short>;` (and `globalThis.AOD_<Short> = AOD_<Short>;`)
- Inside QuickJS, `this.path()` already includes the directory **and** the `<ID>_` prefix (e.g., `this.path() + "bg.bin"` resolves to `JW_<Short>_bg.bin`).

---

## 4. Exact QuickJS Runtime Templates & Data IDs

### Pointer Alignment Formula
For any hand sprite of dimensions `(w, h)` drawn pointing **straight UP (12 o'clock)** with its rotation shaft at pixel `(px, py)` inside the sprite:
- `set_pos(205 - px, 251 - py)`
- `set_pivot(px, py)`
- `set_range(0, 3600)` (tenths of a degree, clockwise)
- `set_value(percent * 3600 / 10000)`

### Active Watchface (`JW_<Short>_main.js`)
```javascript
import * as lv from "lv"
import { app } from "lvapp"
import { img } from "/support_script/qjs/img.js"
import { label } from "/support_script/qjs/label.js"
import { pointer } from "/support_script/qjs/pointer.js"

class JW_Example extends app {
	constructor() {
		super(1);
	}
	start() {
		this.bg = new img(this.root());
		this.bg.set_src(this.path() + "bg.bin");
		this.bg.set_pos(0, 0);

		// Date window (ID 17 = day of month)
		this.date = new label(this.root());
		this.date.set_long_mode(1);
		this.date.set_pos(DATE_X, DATE_Y);
		this.date.set_size(DATE_W, DATE_H);
		this.date.set_align(1);
		this.date.set_font_image(0, 0, this.path() + "d_", 0);
		this.date_text = lv.app_db_get_val_text(17);
		this.date.set_text(this.date_text);
		this.date.bind(17, function(idx, val) {
			this.date_text = lv.app_db_get_val_text(17);
			this.set_text(this.date_text);
		});

		// Hour hand (ID 150)
		this.hour = new pointer(this.root());
		this.hour.set_src(this.path() + "hour.bin");
		this.hour.set_click(0);
		this.hour.set_range(0, 3600);
		this.hour.set_pos(205 - HR_PX, 251 - HR_PY);
		this.hour.set_pivot(HR_PX, HR_PY);
		this.pp_hour = lv.app_db_get_val_percent(150);
		this.hour.set_value(this.pp_hour * 3600 / 10000);
		this.hour.bind(150, function(idx, val) {
			this.pp_hour = lv.app_db_get_val_percent(150);
			this.set_value(this.pp_hour * 3600 / 10000);
		});

		// Minute hand (ID 153)
		this.min = new pointer(this.root());
		this.min.set_src(this.path() + "min.bin");
		this.min.set_click(0);
		this.min.set_range(0, 3600);
		this.min.set_pos(205 - MIN_PX, 251 - MIN_PY);
		this.min.set_pivot(MIN_PX, MIN_PY);
		this.pp_min = lv.app_db_get_val_percent(153);
		this.min.set_value(this.pp_min * 3600 / 10000);
		this.min.bind(153, function(idx, val) {
			this.pp_min = lv.app_db_get_val_percent(153);
			this.set_value(this.pp_min * 3600 / 10000);
		});

		// Sweep second hand (ID 542 — smooth sweep!)
		this.sec = new pointer(this.root());
		this.sec.set_src(this.path() + "sec.bin");
		this.sec.set_click(0);
		this.sec.set_range(0, 3600);
		this.sec.set_pos(205 - SEC_PX, 251 - SEC_PY);
		this.sec.set_pivot(SEC_PX, SEC_PY);
		this.pp_sec = lv.app_db_get_val_percent(542);
		this.sec.set_value(this.pp_sec * 3600 / 10000);
		this.sec.bind(542, function(idx, val) {
			this.pp_sec = lv.app_db_get_val_percent(542);
			this.set_value(this.pp_sec * 3600 / 10000);
		});

		this.cap = new img(this.root());
		this.cap.set_src(this.path() + "cap.bin");
		this.cap.set_pos(205 - CAP_W / 2, 251 - CAP_H / 2);
	}
	resume() {
		this.date_text = lv.app_db_get_val_text(17);
		this.date.set_text(this.date_text);
		this.date.set_click(0);
		this.pp_hour = lv.app_db_get_val_percent(150);
		this.hour.set_value(this.pp_hour * 3600 / 10000);
		this.pp_min = lv.app_db_get_val_percent(153);
		this.min.set_value(this.pp_min * 3600 / 10000);
		lv.app_set_data_demand(3, 32);
		this.pp_sec = lv.app_db_get_val_percent(542);
		this.sec.set_value(this.pp_sec * 3600 / 10000);
	}
	pause() {
		this.task();
		lv.app_set_data_demand(3, 0);
	}
}
globalThis.JW_Example = JW_Example;
```

### AOD Companion (`AOD_<Short>_main.js`)
```javascript
import * as lv from "lv"
import { app } from "lvapp"
import { img } from "/support_script/qjs/img.js"
import { pointer } from "/support_script/qjs/pointer.js"

class AOD_Example extends app {
	constructor() {
		super(0);
	}
	start() {
		this.bg = new img(this.root());
		this.bg.set_src(this.path() + "bg.bin");
		this.bg.set_pos(0, 0);

		this.hour = new pointer(this.root());
		this.hour.set_src(this.path() + "hour.bin");
		this.hour.set_click(0);
		this.hour.set_range(0, 3600);
		this.hour.set_pos(205 - HR_PX, 251 - HR_PY);
		this.hour.set_pivot(HR_PX, HR_PY);
		this.pp_hour = lv.app_db_get_val_percent(150);
		this.hour.set_value(this.pp_hour * 3600 / 10000);
		this.hour.bind(150, function(idx, val) {
			this.pp_hour = lv.app_db_get_val_percent(150);
			this.set_value(this.pp_hour * 3600 / 10000);
		});

		this.min = new pointer(this.root());
		this.min.set_src(this.path() + "min.bin");
		this.min.set_click(0);
		this.min.set_range(0, 3600);
		this.min.set_pos(205 - MIN_PX, 251 - MIN_PY);
		this.min.set_pivot(MIN_PX, MIN_PY);
		this.pp_min = lv.app_db_get_val_percent(153);
		this.min.set_value(this.pp_min * 3600 / 10000);
		this.min.bind(153, function(idx, val) {
			this.pp_min = lv.app_db_get_val_percent(153);
			this.set_value(this.pp_min * 3600 / 10000);
		});

		this.cap = new img(this.root());
		this.cap.set_src(this.path() + "cap.bin");
		this.cap.set_pos(205 - CAP_W / 2, 251 - CAP_H / 2);
	}
	resume() {
		this.pp_hour = lv.app_db_get_val_percent(150);
		this.hour.set_value(this.pp_hour * 3600 / 10000);
		this.pp_min = lv.app_db_get_val_percent(153);
		this.min.set_value(this.pp_min * 3600 / 10000);
	}
	pause() {
		this.task();
	}
}
globalThis.AOD_Example = AOD_Example;
```
> Notice AOD uses `super(0)`, has **no second hand**, and **never calls `lv.app_set_data_demand(3, 32)`** so the MCU sleeps between minute ticks. Inside a `bind(id, fn)` callback, `this` refers to the widget, not the app instance.

### Verified `lv.app_db_get_val_*` Data IDs
Use these IDs for complications (steps, battery, heart rate, weather, weekday, etc.):

| ID | Meaning | Accessor | Notes |
| :---: | :--- | :--- | :--- |
| `0` | Steps | `lv.app_db_get_val_text(0)` | Step count string |
| `1` | Calories | `lv.app_db_get_val_text(1)` | Active kcal string |
| `2` | Heart rate | `lv.app_db_get_val_text(2)` | BPM string |
| `4` | Weather temperature | `lv.app_db_get_val_text(4)` | Temperature string |
| `9` | Battery level | `lv.app_db_get_val_text(9)` | Battery percentage string |
| `12` | Hour digits | `lv.app_db_get_val_text(12)` | Digital hour |
| `13` | Minute digits | `lv.app_db_get_val_text(13)` | Digital minute |
| `17` | Day of month | `lv.app_db_get_val_text(17)` | Date window (`"1"`–`"31"`) |
| `52` | Weekday | `lv.app_db_get_val_enum(52)` | Index `0`–`6` (for `idximg`) |
| `146` | Distance | `lv.app_db_get_val_text(146)` | Distance string |
| `150` | Hour hand | `lv.app_db_get_val_percent(150)` | `0`–`10000` → `× 3600 / 10000` |
| `153` | Minute hand | `lv.app_db_get_val_percent(153)` | `0`–`10000` → `× 3600 / 10000` |
| `154` | Ticking second hand | `lv.app_db_get_val_percent(154)` | 1 Hz quartz step (`0`–`10000`) |
| `542` | Sweep second hand | `lv.app_db_get_val_percent(542)` | Smooth sweep (requires `lv.app_set_data_demand(3, 32)` in `resume()`, `0` in `pause()`) |
| `214` | Activity duration | `lv.app_db_get_val_text(214)` | Active minutes string |
| `333` | Weather icon | `lv.app_db_get_val_enum(333)` | Index `0`–`14` (15 weather icons) |
| `411` | Crown rotation | `lv.app_db_get_val_enum(411)` | `17` / `18` for the two rotation directions |

---

## 5. Visual Design & Horological Craftsmanship Checklist

To make faces look like real luxury mechanical watches on the `410 × 502` AMOLED screen:

1. **Ray-Aligned Minute & Hour Markers**:
   - On a rectangular/squircle dial, **never** space minute ticks evenly by arc length — compute the exact ray intersection from `(205, 251)` at angle $\theta = 6^\circ \times m$ (clockwise from 12 o'clock: direction $(\sin\theta, -\cos\theta)$) with the inner track contour (e.g., rectangle `|x - cx| <= rx, |y - cy| <= ry` with rounded corner radius `r`) so the rotating hands point **dead-on** at every single tick, even in the corners:
     ```python
     import math

     def ray_rect_hit(cx: float, cy: float, rx: float, ry: float, angle_deg: float) -> tuple[float, float]:
         """Intersection of ray from (cx, cy) at clockwise angle_deg (0 = 12 o'clock) with box ±(rx, ry)."""
         rad = math.radians(angle_deg)
         dx, dy = math.sin(rad), -math.cos(rad)
         tx = rx / abs(dx) if abs(dx) > 1e-9 else 1e9
         ty = ry / abs(dy) if abs(dy) > 1e-9 else 1e9
         t = min(tx, ty)
         return (cx + dx * t, cy + dy * t)
     ```
2. **4× Supersampled Procedural Rendering**:
   - Render all geometry, gradients, bevels, shadows, and textures at `1640 × 2008` using Python (`numpy` + `Pillow`), then downsample with `Image.Resampling.LANCZOS` to `410 × 502`.
3. **Depth & Materiality**:
   - Combine a subtle radial vignette + surface texture (sunray brushing, guilloché waves, horizontal embossed ribs, or recessed chronograph sub-dials) with directional top-left specular bevels and soft drop shadows under applied indices and hands.
   - Give hands a subtle 3D facet (lighter left facet, darker right facet, crisp lume infill, and a machined center pinion cap that covers the shaft stack).
4. **Clean, Unbranded Dials**:
   - Avoid brand logos or app branding on the dial unless explicitly requested. Minimal horological subtitles (`SWEEP SECONDS`, `CHRONOGRAPH`, `PROFESSIONAL`) are optional.
5. **Lume-in-the-Dark AOD Design**:
   - Start from pure `#000000` (palette PNG), echo the active face's signature hour markers and hand silhouette at dimmed lume brightness (~60–80%), and verify `>= 92%` of pixels are pure `#000000` at 10:10.

### Reference Design Archetypes (`JW_Tank` & `JW_Monaco`)
- **Rectangular Dress (`JW_Tank`)**: Warm silver-ivory guilloché center with a double-lined rectangular *chemin-de-fer* minute track whose 60 ticks are **ray-aligned** from `(205, 251)`, bold radial Roman numerals hugging the outer border, a framed 6 o'clock date aperture (`d_30..39`), thermally blued-steel faceted sword hands, and a minimal AOD showing dimmed Roman cardinal markers + blued-lume hands on pure `#000000`.
- **Square Chronograph (`JW_Monaco`)**: Deep metallic cobalt-blue sunray dial with a stepped inner square chapter ring, twin recessed silver-white square sub-dials at 9 and 3 o'clock (fine radial ticks + metallic frames), horizontal brushed-steel baton indices with lume dots, a framed 6 o'clock date window, faceted steel baton hands with a crimson-accented sweep second hand, and a lume-in-the-dark AOD echoing the square chapter markers and baton hands on pure `#000000`.

---

## 6. Complete Self-Contained Binary Encoders, Packer & Verifier

### A. LVGL `cf=5` Pointer Encoder & Decoder (RGB565 LE + Alpha8)
Every LVGL binary image begins with a 4-byte little-endian `lv_img_header_t`:
- bits `0..4`: color format `cf` (`1` = EZIP RGB565, `2` = EZIP RGB565A, `5` = `LV_IMG_CF_TRUE_COLOR_ALPHA`)
- bits `10..20`: width `w` (11-bit unsigned)
- bits `21..31`: height `h` (11-bit unsigned)

For `cf=5` rotating hands, bleed adjacent opaque RGB colors into transparent border pixels so LVGL's bilinear rotation never produces dark fringes:

```python
import struct
import numpy as np
from PIL import Image

CF_TRUE_COLOR_ALPHA = 5

def lv_header(cf: int, w: int, h: int) -> bytes:
    return struct.pack("<I", (cf & 0x1F) | ((w & 0x7FF) << 10) | ((h & 0x7FF) << 21))

def encode_cf5_pointer(im: Image.Image) -> bytes:
    """Encode an RGBA Pillow Image (pointing UP at 12 o'clock) to raw LVGL cf=5 bytes (unsigned)."""
    rgba = np.asarray(im.convert("RGBA"), dtype=np.float32)
    rgb, a = rgba[..., :3].copy(), rgba[..., 3]
    # Bleed opaque RGB outward 3 px into transparent pixels to prevent dark rotation halos
    acc = np.dstack([rgb * a[..., None], a])
    for _ in range(3):
        p = np.pad(acc, ((1, 1), (1, 1), (0, 0)))
        near = sum(
            p[1 + dy : p.shape[0] - 1 + dy, 1 + dx : p.shape[1] - 1 + dx]
            for dy in (-1, 0, 1)
            for dx in (-1, 0, 1)
        )
        empty = acc[..., 3] == 0
        acc[empty] = near[empty]
    fill = (a == 0) & (acc[..., 3] > 0)
    rgb[fill] = acc[fill][:, :3] / acc[fill][:, 3:]

    r = np.clip(rgb[..., 0], 0, 255).astype(np.uint16) >> 3
    g = np.clip(rgb[..., 1], 0, 255).astype(np.uint16) >> 2
    b = np.clip(rgb[..., 2], 0, 255).astype(np.uint16) >> 3
    rgb565 = (r << 11) | (g << 5) | b

    out = np.empty(a.shape + (3,), dtype=np.uint8)
    out[..., 0] = (rgb565 & 0xFF).astype(np.uint8)
    out[..., 1] = (rgb565 >> 8).astype(np.uint8)
    out[..., 2] = np.clip(a, 0, 255).astype(np.uint8)
    return lv_header(CF_TRUE_COLOR_ALPHA, *im.size) + out.tobytes()

def decode_cf5_pointer(signed_blob: bytes) -> Image.Image:
    """Decode a signed cf=5 .bin file back to RGBA for visual preview verification."""
    head = struct.unpack("<I", signed_blob[:4])[0]
    cf, w, h = head & 0x1F, (head >> 10) & 0x7FF, head >> 21
    assert cf == CF_TRUE_COLOR_ALPHA, f"Expected cf=5, got cf={cf}"
    px = np.frombuffer(signed_blob, np.uint8, w * h * 3, 4).reshape(h, w, 3)
    v = px[..., 0].astype(np.uint16) | (px[..., 1].astype(np.uint16) << 8)
    r, g, b = (v >> 11) & 31, (v >> 5) & 63, v & 31
    rgba = np.dstack([(r << 3) | (r >> 2), (g << 2) | (g >> 4), (b << 3) | (b >> 2), px[..., 2]])
    return Image.fromarray(rgba.astype(np.uint8), "RGBA")
```

### B. EZIP Encoding (`cf=1` Opaque & `cf=2` Alpha) + AOD Palette-PNG Helper
Static assets (`bg`, `thumb`, `cap`, `d_30..39`) must be encoded to SiFli EZIP:
- **Option 1 — SiFli Open-Source CLI (`OpenSiFli/SiFli-SDK` `ezip` tool)**:
  - Opaque (`bg`, `thumb` → `cf=1`): `ezip -convert input.png -rgb565 -binfile 1 -binmode 1 -output out.bin`
  - Alpha (`cap`, `d_30..39` → `cf=2`): `ezip -convert input.png -rgb565A -binfile 1 -binmode 1 -output out.bin`
- **Option 2 — Android `libezip.so` JNI (`com.sifli.ezip.sifliEzipUtil`)**:
  - `png2EzipWithTypeNDK(pngBytes, pngBytes.size, "rgb565", 0, 1, 1)` → `cf=1`
  - `png2EzipWithTypeNDK(pngBytes, pngBytes.size, "rgb565a", 0, 1, 1)` → `cf=2`
- **AOD True-Black Palette-PNG Conversion** (run before EZIP on `AOD_*_bg.png`):
  ```python
  def save_true_black_palette_png(rgb_im: Image.Image, out_path: str) -> None:
      """Quantize an AOD background to mode 'P' with index 0 pinned to pure #000000."""
      rgb = rgb_im.convert("RGB")
      quant = rgb.quantize(colors=255, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE)
      pal = quant.getpalette() or []
      # Shift all entries by 1 and reserve index 0 for pure black (0, 0, 0)
      arr = np.asarray(quant, dtype=np.uint8) + 1
      raw_rgb = np.asarray(rgb, dtype=np.uint8)
      is_black = (raw_rgb[..., 0] == 0) & (raw_rgb[..., 1] == 0) & (raw_rgb[..., 2] == 0)
      arr[is_black] = 0
      new_pal = [0, 0, 0] + pal[: 255 * 3]
      out = Image.fromarray(arr, mode="P")
      out.putpalette(new_pal)
      out.save(out_path, optimize=True)
  ```

### C. CRC-32/MPEG-2 Signer, ZIP Packer & Verifier
```python
import struct, zipfile
from pathlib import Path

def crc32_mpeg2(data: bytes) -> int:
    crc = 0xFFFFFFFF
    for b in data:
        crc ^= b << 24
        for _ in range(8):
            crc = ((crc << 1) ^ 0x04C11DB7) & 0xFFFFFFFF if (crc & 0x80000000) else (crc << 1) & 0xFFFFFFFF
    return crc

def align_and_sign(data: bytes, is_js: bool) -> bytes:
    """Pad to 4-byte boundary (0x20 for .js, 0x00 for .bin) and append LE CRC-32/MPEG-2."""
    pad_byte = b" " if is_js else b"\x00"
    rem = len(data) % 4
    if rem:
        data += pad_byte * (4 - rem)
    return data + struct.pack("<I", crc32_mpeg2(data))

def verify_signed_bytes(blob: bytes) -> bool:
    if len(blob) < 8 or (len(blob) % 4) != 0:
        return False
    return crc32_mpeg2(blob[:-4]) == struct.unpack("<I", blob[-4:])[0]

def pack_watchface_zip(
    wf_id: str,
    wf_files: dict[str, bytes],
    aod_files: dict[str, bytes] | None,
    out_zip: Path,
) -> None:
    """Pack unsigned/raw asset dicts into a verified SiFli QuickJS .zip archive."""
    assert wf_id.startswith("JW_") and 4 <= len(wf_id) <= 15, f"Invalid ID length: {wf_id}"
    aod_id = "AOD_" + wf_id[3:]
    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_STORED) as zf:
        for rel, raw in sorted(wf_files.items()):
            signed = raw if verify_signed_bytes(raw) else align_and_sign(raw, is_js=rel.endswith(".js"))
            zf.writestr(f"dyn/dynamic_app/qjs_wf/{wf_id}/{rel}", signed)
        if aod_files:
            for rel, raw in sorted(aod_files.items()):
                signed = raw if verify_signed_bytes(raw) else align_and_sign(raw, is_js=rel.endswith(".js"))
                zf.writestr(f"dyn/dynamic_app/qjs_aod/{aod_id}/{rel}", signed)

def verify_watchface_zip(zip_path: Path) -> list[str]:
    """Return a list of errors; empty list means the .zip is ready to push."""
    errors = []
    with zipfile.ZipFile(zip_path, "r") as zf:
        entries = [i for i in zf.infolist() if not i.is_dir()]
        if not entries:
            return ["ZIP archive is empty"]
        has_main = False
        for info in entries:
            parts = info.filename.split("/")
            if not info.filename.startswith("dyn/dynamic_app/") or len(parts) < 5:
                errors.append(f"Unexpected path: {info.filename}")
            elif len(parts[3]) > 15:
                errors.append(f"Folder ID exceeds 15-char firmware limit: {parts[3]}")
            if info.filename.endswith("_main.js"):
                has_main = True
            blob = zf.read(info.filename)
            if not verify_signed_bytes(blob):
                errors.append(f"Alignment or CRC-32/MPEG-2 mismatch: {info.filename} ({len(blob)} bytes)")
        if not has_main:
            errors.append("Missing *_main.js entry point")
    return errors
```

---

## 7. End-to-End Build, Verification & Deployment Procedure

1. **Design & Render** the active dial (`bg.png` at `410 × 502`, downsampled from `1640 × 2008`), thumbnail (`thumb.png` at `244 × 300`, rendered at `10:10:32` with date `25`), center cap (`cap.png`), date digits (`d_30.png`..`d_39.png`), and hands (`hour`, `min`, `sec` encoded via `encode_cf5_pointer()`).
2. **EZIP Encode Static Assets**:
   - `bg`, `thumb` → `rgb565` (`cf=1`)
   - `cap`, `d_30..39` → `rgb565a` (`cf=2`)
   - Clear low RGB565 bits before EZIP on complex dials if you want smaller compressed sizes, and always save `AOD_<Short>_bg.png` via `save_true_black_palette_png()` before EZIP.
3. **Generate Matching `AOD_<Short>` Companion** (`super(0)`, no second hand) and pack both `qjs_wf/JW_<Short>/` and `qjs_aod/AOD_<Short>/` into a single `JW_<Short>.zip` using `pack_watchface_zip()`.
4. **Verify Everything Before Delivering**:
   - Run `verify_watchface_zip()` — must return `[]` (every `.js` and `.bin` passes 4-byte alignment and CRC-32/MPEG-2).
   - Confirm ID length `<= 15` chars (target `<= 12`) and total `.zip` size `<= 400 KB`.
   - Syntax-check both `_main.js` files (`node --check` or `qjs`) before signing.
   - Reconstruct a composite visual preview from the exact coordinates/pivots in `_main.js` and decoded `cf=5` hands, and inspect the rendered image visually (hands centered on `(205, 251)`, pointing dead-on at 10:10:32, date aligned inside its aperture, AOD `>= 92%` pure `#000000`).
5. **Deliver & Install (Standalone `.zip` — No APK Rebuild or ADB Needed)**:
   - Save the final verified archive as `JW_<Short>.zip` (and optional preview PNG).
   - Transfer `JW_<Short>.zip` to the phone by any convenient method (Quick Share, USB MTP, cloud drive, chat, etc.).
   - On the phone, open **Meridian → Watchface Studio → Pick Custom `.zip`**, select `JW_<Short>.zip`, confirm the CRC-32/MPEG-2 pre-flight check passes, and tap **Push to Watch**.
6. **Removing a Custom Watchface Later**:
   - On `KW333_MI` firmware, BLE command `0x11` action `0x01` (`DeleteWatchfaceByName`) is unconditionally rejected with `status 01`.
   - Delete `JW_*` watchfaces either from the watch's own watchface picker or remotely via **Meridian → Watchface Studio → Delete** (which uses the SiFli push service `FILE_START` + `TERMINATE` sequence to remove both `JW_<Short>` and its paired `AOD_<Short>`).
