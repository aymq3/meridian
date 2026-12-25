# Mechanical Watchface Design & Build Guide (`KW333_MI` / SiFli `SF32LB551`)

> **Audience**: Any developer or AI agent designing, rendering, EZIP-encoding, and verifying standalone custom QuickJS + LVGL watchface `.zip` packages (with matching Always-On Display companions) for the `410 × 502` AMOLED Cellairis ULTIMA PRO (`KW333_MI`, SiFli `SF32LB551`).
>
> **Final deliverable**: A standalone, verified `JW_<Short>.zip` archive (plus an optional `244×300` preview PNG) that can be copied to any Android phone (USB, Quick Share, cloud, chat, etc.) and pushed straight to the watch via **Meridian → Watchface Studio → Pick Custom `.zip`** — **no APK rebuild and no ADB connection required to install**.
>
> Everything in this guide has been **hardware-verified** on the real watch. Following these rules avoids every known pitfall (black screens, name truncation, dithered AOD glow, and misaligned hands).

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

## 2. Non-Negotiable Hardware Rules (Learned on Real Silicon)

1. **Keep Watchface IDs `<= 12` Characters (`15` max)**:
   - The watch firmware stores watchface names in a 16-byte C buffer (`15` chars + NUL).
   - A 16-char ID (e.g., `JW_TankClassique`) truncates to 15 chars, causing a **black screen** on load and an orphaned entry that `DeleteWatchfaceByName` rejects with `status 1`.
   - **Rule**: Always name watchfaces `JW_<Short>` (7–12 chars total, e.g., `JW_Tank`, `JW_Monaco`, `JW_Nautilus`, `JW_Speedy`, `JW_RMSkel`) and matching AODs `AOD_<Short>` (exact same suffix).
2. **Use Native SiFli EZIP (`cf=1` / `cf=2`) for Static Images — NEVER `cf=4`**:
   - Uncompressed `cf=4` (`LV_IMG_CF_TRUE_COLOR`) backgrounds render as a **black screen** on this watch's LVGL build.
   - **Exact required formats per asset**:
     | Asset | LVGL `cf` | Encoding | Notes |
     | :--- | :---: | :--- | :--- |
     | `<ID>_bg.bin` (`410×502`) | `1` | SiFli EZIP (`libezip.so`, `rgb565`, `color=0, bin=1, board=1`) | Opaque dial background |
     | `<ID>_thumb.bin` (`244×300`) | `1` | SiFli EZIP (`libezip.so`, `rgb565`, `color=0, bin=1, board=1`) | Rendered at `10:10:32`, date `25` |
     | `<ID>_cap.bin` | `2` | SiFli EZIP (`libezip.so`, `rgb565a`, `color=0, bin=1, board=1`) | Center pinion cap with alpha |
     | `<ID>_d_30.bin` .. `_d_39.bin` | `2` | SiFli EZIP (`libezip.so`, `rgb565a`, `color=0, bin=1, board=1`) | Bitmap digits `'0'`..`'9'` (ASCII hex `30`..`39`) |
     | `<ID>_hour.bin`, `_min.bin`, `_sec.bin` | `5` | Uncompressed `LV_IMG_CF_TRUE_COLOR_ALPHA` (RGB565 LE + Alpha8, 3 B/px) | LVGL rotates pointers live and needs direct pixel access |
3. **AOD True-Black Dither Prevention**:
   - `libezip.so` dithers 24-bit RGB PNGs to RGB565, which turns pure `#000000` black into faint glowing pixels (~34% of the screen lit!).
   - **Rule**: Save AOD background PNGs as **palette PNGs** (indexed mode `P`) before passing them to `libezip.so`. Palette PNGs bypass dithering so **96–97%+** of AMOLED pixels stay true `#000000` off.
4. **Mandatory 4-Byte Alignment + Little-Endian CRC-32/MPEG-2 Trailer**:
   - Every file in the `.zip` (both `.js` and `.bin`) must be padded to a multiple of 4 bytes (`0x20` space for `.js`, `0x00` NUL for `.bin`), followed by a 4-byte LE **CRC-32/MPEG-2** (`poly=0x04C11DB7, init=0xFFFFFFFF, refin=False, refout=False, xorout=0x00000000`).
   - `libezip.so` does **not** append the CRC — always pack with `watch-ui/pack_qjs.py`.
5. **Never Use Built-In FreeType Fonts for Dial Text or Dates**:
   - Built-in FreeType fonts are small, inconsistent, and large sizes (`>64px`) risk SRAM OOM on `SF32LB551`.
   - Always bake dial typography into the 4× supersampled `bg.bin`, and render dynamic date numbers using custom bitmap font images (`d_30.bin`..`d_39.bin`) with `label.set_font_image(0, 0, this.path() + "d_", 0)`.
6. **Target ZIP Size**:
   - Keep complete `.zip` archives (active face + AOD companion) under **~380 KB** for fast (~12–18s) BLE uploads. Trim transparent margins on `cf=5` hand images tightly (`w × h × 3` bytes each).
7. **Safety Boundary**:
   - Only ever package files under `dyn/dynamic_app/qjs_wf/` and `dyn/dynamic_app/qjs_aod/` (or `qjs_app/`). Never target `/images/ezip/` or system partitions.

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

> **Important**: Inside QuickJS, `this.path()` already includes the directory **and** the `<ID>_` prefix (e.g., `this.path() + "bg.bin"` resolves to `JW_<Short>_bg.bin`).

---

## 4. Exact QuickJS Runtime Templates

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
- Identical structure, except:
  - `super(0);`
  - **No second hand** and **no `lv.app_set_data_demand(3, ...)`** (lets the watch sleep between minute ticks)
  - `pause() { this.task(); }`
  - `globalThis.AOD_<Short> = AOD_<Short>;`

---

## 5. Visual Design & Horological Craftsmanship Checklist

To make faces look like real luxury mechanical watches on the `410 × 502` AMOLED screen:

1. **Ray-Aligned Minute & Hour Markers**:
   - On a rectangular/squircle dial, **never** space minute ticks evenly by arc length — compute the exact ray intersection from `(205, 251)` at angle $\theta = 6^\circ \times m$ with the inner track contour so the rotating hands point **dead-on** at every single tick, even in the corners.
2. **4× Supersampled Procedural Rendering**:
   - Render all geometry, gradients, bevels, shadows, and textures at `1640 × 2008` using NumPy + Pillow (`watch-ui/build_mechanical_faces.py` provides reusable `Canvas`, `applied()`, `bevel()`, `date_window()`, and `HandSprite` helpers), then downsample with `Image.Resampling.LANCZOS`.
3. **Depth & Materiality**:
   - Combine a subtle radial vignette + surface texture (sunray, guilloché waves, horizontal embossed ribs, forged carbon layers, or recessed skeleton bridges) with directional top-left specular bevels and soft drop shadows under applied indices and hands.
   - Give hands a subtle 3D facet (lighter left facet, darker right facet, crisp lume infill, and a machined center pinion cap that covers the shaft stack).
4. **Clean, Unbranded Dials**:
   - Avoid brand logos or app branding on the dial unless explicitly requested. Minimal horological subtitles (`SWEEP SECONDS`, `CHRONOGRAPH`, `PROFESSIONAL`) are optional.
5. **Lume-in-the-Dark AOD Design**:
   - Start from pure `#000000` (palette PNG), echo the active face's signature hour markers and hand silhouette at dimmed lume brightness (~60–80%), and verify `>= 92%` of pixels are pure `#000000` at 10:10.

---

## 6. End-to-End Build & Verification Procedure

### Existing Reference Scripts (`watch-ui/`)
- `pack_qjs.py` — 4-byte alignment, LE CRC-32/MPEG-2 signer, ZIP packer & verifier.
- `build_mechanical_faces.py` — Reusable 4× supersampled rendering toolkit + `JW_Tank`, `JW_Monaco`, `JW_Nautilus`, `JW_Speedy`.
- `build_rm_skeleton.py` — Procedural skeleton movement (`JW_RMSkel`) + `ezip_on_phone()` helper using `libezip.so` over ADB.
- `add_aod_companions.py` — Generates, palette-EZIP-encodes, and merges `qjs_aod/AOD_*` companions into existing `.zip` packages.

### Step-by-Step Workflow for a New Watchface
1. **Design & Render** the active dial (`bg.png`), thumbnail (`thumb.png` at 10:10:32, date `25`), cap (`cap.png`), date digits (`d_30..39.png`), and hands (`hour`, `min`, `sec` as `cf=5` `.bin`).
2. **EZIP Encode on an ARM64 Android Device** via `libezip.so` (`com.sifli.ezip.sifliEzipUtil.png2EzipWithTypeNDK`):
   - `bg`, `thumb`: `rgb565`, `color=0, bin=1, board=1` → produces `cf=1`
   - `cap`, `d_30..39`: `rgb565a`, `color=0, bin=1, board=1` → produces `cf=2`
   - Clear low RGB565 bits before EZIP on complex dials to avoid noisy dither inflation, and use **palette PNGs** for AOD backgrounds so `#000000` stays pure black.
3. **Generate Matching `AOD_<Short>` Companion** (`super(0)`, no second hand) and merge `qjs_wf/JW_<Short>/` + `qjs_aod/AOD_<Short>/` into one `.zip`.
4. **Verify Everything Before Pushing**:
   - Run `python3 watch-ui/pack_qjs.py verify <ZIP>` — every `.js` and `.bin` must pass 4-byte alignment and CRC-32/MPEG-2.
   - Verify ID length `<= 15` chars (target `<= 12`).
   - Reconstruct a visual preview from the finished `.zip` (decoding every EZIP & `cf=5` file and compositing hands using the exact coordinates/pivots from `_main.js`) and inspect the rendered PNG visually!
   - Confirm total ZIP size is `<= 400 KB`.
5. **Deliver & Install (Standalone `.zip` — No APK Rebuild or ADB Needed)**:
   - Save the final verified archive as `watch-ui/dist/JW_<Short>.zip` (and its preview as `watch-ui/previews/JW_<Short>_preview.png`).
   - Transfer `JW_<Short>.zip` to the phone by any convenient method (Quick Share, USB MTP, Drive, Telegram, local HTTP server, etc.).
   - On the phone, open **Meridian → Watchface Studio → Pick Custom `.zip`**, select `JW_<Short>.zip`, confirm the CRC-32/MPEG-2 pre-flight check passes, and tap **Push to Watch**.
   - *(Optional — only if you want a face permanently built into the APK)*: Copy `JW_<Short>.zip` and `JW_<Short>_preview.png` into `meridian-android/app/src/main/assets/watchfaces/` and add a `BundledWatchface` entry to `WatchfaceStudioScreen.kt`.
