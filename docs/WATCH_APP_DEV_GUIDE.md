# Watch App & Watchface Development Guide — Cellairis ULTIMA PRO (`KW333_MI` / SiFli `SF32LB551`)

> **Purpose**: Fully self-contained procedure and technical reference so any developer or AI agent can reliably design, write, package, verify, deploy, and remove custom **QuickJS + LVGL** watchfaces and standalone dynamic apps for this smartwatch — with no external files or repository scripts required.

---

## 1. Hardware & Runtime Target

| Property | Value |
| :--- | :--- |
| **Model / Product Code** | Cellairis ULTIMA PRO (`M-SWULTIMAPGM`) / OEM `KW333_MI` |
| **SoC / OS** | SiFli `SF32LB551` (Dual Cortex-M33 HCPU + LCPU), **RT-Thread** + **LVGL** + **QuickJS (`qjs`)** |
| **Display** | CO5300 AMOLED, **`410 × 502` px**, corner radius **`108` px**, center `(205, 251)` |
| **Thumbnail Size** | **`244 × 300` px**, corner radius **`64` px** on `#000000` |
| **Inputs** | Capacitive touch (`CHSC6x`), **3 physical buttons** + **rotating crown (`encoder`)** |
| **Dynamic Storage** | SPI NAND FAT filesystem mounted at `/dyn/` |
| **Bluetooth** | Dual-mode BLE + BT Classic (SPP / HFP / AVRCP) |

---

## 2. What Can Be Deleted vs. Built

| App Category | Location on Watch | Can Delete Over BLE? | Can Build & Install? |
| :--- | :--- | :--- | :--- |
| **Built-in C Apps** (HR, Workouts, AI, etc.) | Compiled into `HCPU` flash (`/built_in_app/`) | **No** (`HCPU` OTA enforces RSA-2048 + SHA-256 signature verification on `ctrl_packet.bin`) | **No** (blocked by signed `ctrl_packet.bin` over BLE) |
| **Dynamic Watchfaces** | `/dyn/dynamic_app/qjs_wf/<NAME>/` | **Yes** (via SiFli push `FILE_START` + `TERMINATE`; see Section 7) | **Yes** — plaintext QuickJS + EZIP assets, **no signature** |
| **Dynamic AOD Faces** | `/dyn/dynamic_app/qjs_aod/AOD_<NAME>/` | **Yes** (auto-deleted when paired `JW_<NAME>` is deleted) | **Yes** — plaintext QuickJS + EZIP assets, **no signature** |
| **Dynamic Standalone Apps** | `/dyn/dynamic_app/qjs_app/<NAME>/` | **Yes** (via watch dynamic app manager / `app_fat_qjs_del_app`) | **Yes** — plaintext QuickJS (`QJS.APP`), **no signature** |

> [!IMPORTANT]
> **Safety Rules**:
> 1. Never flash full firmware (`HCPU`/`LCPU`/bootloader) over BLE — this watch has **no external USB/UART recovery port**.
> 2. Never push files to `/images/ezip/` over the unsigned SiFli push channel — the firmware's error cleanup (`app_fat_manager_remove_js_file`) deletes the target directory on failure. Keep all custom pushes strictly inside `/dyn/dynamic_app/` (`qjs_wf`, `qjs_aod`, `qjs_app`) or `/music/photo/`.

---

## 3. Package Directory Structure & Naming Rules

A deployable package is a standard `.zip` archive whose internal paths map directly onto the watch's `/dyn/` FAT filesystem.

### Critical 15-Character ID Limit
- The firmware stores dynamic watchface/app IDs in a **16-byte C buffer (`15` chars + NUL)**.
- IDs of 16+ characters are silently truncated and render as a **black screen**.
- **Rule**: Keep `<APP_ID>` between **7 and 12 characters** (max `15`), ASCII alphanumeric + `_` only, no spaces.

### A. Watchface (+ Optional AOD) Package
```text
dyn/
└── dynamic_app/
    ├── qjs_wf/
    │   └── JW_<Short>/
    │       ├── JW_<Short>_main.js      # Required: QuickJS entry point (super(1))
    │       ├── JW_<Short>_thumb.bin    # Required: 244x300 EZIP cf=1 thumbnail
    │       ├── JW_<Short>_language.js  # Optional: localized strings
    │       └── JW_<Short>_*.bin        # Optional: EZIP (cf=1/2) or pointer (cf=5) assets
    └── qjs_aod/                        # Optional: Always-On Display companion
        └── AOD_<Short>/
            ├── AOD_<Short>_main.js     # Required: AOD entry point (super(0))
            └── AOD_<Short>_*.bin       # True-black palette EZIP + dim cf=5 hands
```
- Always match:
  1. Directory name = `<APP_ID>` (e.g., `JW_Tank`)
  2. Entry script filename = `<APP_ID>_main.js` (e.g., `JW_Tank_main.js`)
  3. Exported class name = `globalThis.<APP_ID> = <APP_ID>;`
- Inside QuickJS, `this.path()` already includes the directory **and** `<APP_ID>_` prefix (so `this.path() + "bg.bin"` resolves to `<APP_ID>_bg.bin`).

### B. Standalone QuickJS App (`QJS.APP`) Package
```text
dyn/
└── dynamic_app/
    └── qjs_app/
        └── <APP_ID>/
            ├── <APP_ID>_main.js        # Required: QuickJS entry point
            ├── <APP_ID>_thumb.bin      # Recommended: app icon/thumbnail (EZIP cf=1)
            ├── <APP_ID>_language.js    # Optional: i18n strings
            └── <APP_ID>_*.bin          # Optional: EZIP assets
```
- The `HCPU` loader resolves scripts via `%s%s/%s_main.js`, `%s%s/%s_thumb.bin`, and `%s%s/%s_language.js`.

---

## 4. Mandatory File Checksum Format (CRITICAL)

Every file inside the `.zip` (both `.js` and `.bin`) **MUST** be:
1. **4-byte aligned**:
   - `.js` / text files: pad with ASCII space (`0x20`) until `len(body) % 4 == 0`
   - `.bin` / binary files: pad with null bytes (`0x00`) until `len(body) % 4 == 0`
2. **Suffixed with a 4-byte little-endian CRC-32/MPEG-2** computed over the padded `body`:
   - Polynomial: `0x04C11DB7`
   - Init: `0xFFFFFFFF`
   - Reflect In: `False`, Reflect Out: `False`
   - XOR Out: `0x00000000`

### Complete Python Packer & Verifier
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

def pad_and_sign(data: bytes, is_text: bool) -> bytes:
    pad_byte = b" " if is_text else b"\x00"
    rem = len(data) % 4
    if rem:
        data += pad_byte * (4 - rem)
    return data + struct.pack("<I", crc32_mpeg2(data))

def verify_file(raw: bytes) -> bool:
    if len(raw) < 8 or (len(raw) % 4) != 0:
        return False
    body, trailer = raw[:-4], struct.unpack("<I", raw[-4:])[0]
    return crc32_mpeg2(body) == trailer

def pack_directory(source_dir: Path, app_id: str, output_zip: Path, kind: str = "qjs_wf") -> None:
    """Pack a directory into dyn/dynamic_app/<kind>/<app_id>/ with 4-byte alignment + CRC-32/MPEG-2."""
    assert kind in ("qjs_wf", "qjs_app", "qjs_aod")
    assert 1 <= len(app_id) <= 15, f"ID exceeds 15-char firmware limit: {app_id}"
    with zipfile.ZipFile(output_zip, "w", compression=zipfile.ZIP_STORED) as zf:
        for p in sorted(f for f in source_dir.rglob("*") if f.is_file()):
            rel = p.relative_to(source_dir).as_posix()
            raw = p.read_bytes()
            is_js = p.suffix.lower() == ".js"
            signed = raw if verify_file(raw) else pad_and_sign(raw, is_text=is_js)
            zf.writestr(f"dyn/dynamic_app/{kind}/{app_id}/{rel}", signed)

def verify_zip(zip_path: Path) -> list[str]:
    """Return list of validation errors (empty = valid)."""
    errors = []
    with zipfile.ZipFile(zip_path, "r") as zf:
        entries = [i for i in zf.infolist() if not i.is_dir()]
        if not entries:
            return ["ZIP archive contains no files"]
        has_main = False
        for info in entries:
            parts = info.filename.split("/")
            if not info.filename.startswith("dyn/dynamic_app/") or len(parts) < 5:
                errors.append(f"Unexpected path: {info.filename}")
            elif len(parts[3]) > 15:
                errors.append(f"App ID exceeds 15 chars: {parts[3]}")
            if info.filename.endswith("_main.js"):
                has_main = True
            if not verify_file(zf.read(info.filename)):
                errors.append(f"Invalid alignment or CRC-32/MPEG-2: {info.filename}")
        if not has_main:
            errors.append("Missing *_main.js entry point")
    return errors
```

---

## 5. QuickJS + LVGL Programming Model

### Built-in Runtime Modules
- `import * as lv from "lv"` — Core LVGL & watch DB bindings:
  - `lv.color_make(r, g, b)` — RGB color helper
  - `lv.app_db_get_val_text(id)` — Read formatted string for labels
  - `lv.app_db_get_val_percent(id)` — Read `0`–`10000` scaled value for pointers/bars/arcs
  - `lv.app_db_get_val_enum(id)` — Read integer index for `idximg` / animations
  - `lv.app_db_get_val_raw(id)` — Read raw integer (calendar widgets)
  - `lv.app_set_data_demand(channel, rate)` — Enable/disable high-rate data streams (e.g., `(3, 32)` for smooth sweep seconds, `(3, 0)` on pause; `(5, 1)` / `(5, 0)` for crown encoder)
  - `lv.get_agif_support()` — Query animated GIF support
- `import { app } from "lvapp"` — Base application lifecycle class (`start()`, `resume()`, `pause()`, `this.root()`, `this.path()`, `this.task(...)`).
- `lvext` — Extended LVGL bindings compiled into `HCPU`.

### Built-in Widget Modules (`/support_script/qjs/*.js`)

| Module Path | Class | Purpose |
| :--- | :--- | :--- |
| `/support_script/qjs/cont.js` | `cont` | Container / layout panel |
| `/support_script/qjs/label.js` | `label` | Text & bitmap-font label (`set_text`, `set_pos`, `set_size`, `set_align`, `set_long_mode`, `set_font_image`, `bind`) |
| `/support_script/qjs/img.js` | `img` | Static EZIP image (`set_src`, `set_pos`) |
| `/support_script/qjs/idximg.js` | `idximg` | Indexed sprite/icon switcher (`prefix`, `select`, `bind`) |
| `/support_script/qjs/pointer.js` | `pointer` | Rotating analog hand (`set_src`, `set_click`, `set_range`, `set_pos`, `set_pivot`, `set_value`, `bind`) |
| `/support_script/qjs/encoder.js` | `encoder` | Rotating crown input (`release()` in `resume()`, `request()` in `pause()`) |
| `/support_script/qjs/linebar.js` | `linebar` | Linear progress bar |
| `/support_script/qjs/roundbar.js` | `roundbar` | Circular/arc progress bar |
| `/support_script/qjs/linegraph.js` | `linegraph` | Line chart / sparkline |
| `/support_script/qjs/linklabel.js` | `linklabel` | Clickable / linked label |
| `/support_script/qjs/launcher.js` | `launcher` | Shortcut launcher widget |
| `/support_script/qjs/gif.js` | `gif` | Animated GIF / AGIF |
| `/support_script/qjs/idxanimimg.js` | `idxanimimg` | Indexed frame animation |
| `/support_script/qjs/seqframe.js` | `seqframe` | Sequential frame animation |
| `/support_script/qjs/bubbles.js` | `bubbles` | Interactive bubble physics widget |
| `/support_script/qjs/rainbow.js` | `rainbow` | Rainbow arc / offset animation widget |
| `/support_script/qjs/straight.js` | `straight` | Straight indicator |
| `/support_script/qjs/splitpart.js` | `splitpart` | Split-part rotation widget |
| `/support_script/qjs/checkin_calendar.js` | `checkin_calendar` | Calendar grid widget |

### App Lifecycle Skeleton
```javascript
import * as lv from "lv";
import { app } from "lvapp";
import { cont } from "/support_script/qjs/cont.js";
import { label } from "/support_script/qjs/label.js";
import { encoder } from "/support_script/qjs/encoder.js";

class JW_MyApp extends app {
    constructor() {
        super(1); // 1 = active watchface / app, 0 = AOD
    }

    start() {
        this.bg = new cont(this.root());
        this.bg.set_pos(0, 0);
        this.bg.set_size(410, 502);

        this.steps = new label(this.root());
        this.steps.set_pos(60, 220);
        this.steps.set_size(290, 48);
        this.steps.set_text(lv.app_db_get_val_text(0));
        // Inside bind(), `this` is the widget, not the app instance:
        this.steps.bind(0, function(idx, val) {
            this.set_text(lv.app_db_get_val_text(0));
        });

        this.encoder = new encoder(this.root());
    }

    resume() {
        this.steps.set_text(lv.app_db_get_val_text(0));
        // Note: vendor QuickJS runtime uses release() on resume and request() on pause for crown events
        lv.app_set_data_demand(5, 1);
        this.encoder.release();
    }

    pause() {
        // ALWAYS stop timers & release data demands to prevent battery drain
        this.task();
        lv.app_set_data_demand(5, 0);
        this.encoder.request();
    }
}

globalThis.JW_MyApp = JW_MyApp;
```

### Complete Verified `lv.app_db_get_val_*` Data IDs

| ID | Name | Meaning | Accessor | Notes |
| :---: | :--- | :--- | :--- | :--- |
| `0` | `STEPS_NUM` | Steps | `text` | Step count |
| `1` | `CALORIE_NUM` | Calories | `text` | Active kcal |
| `2` | `HEARTRATE_NUM` | Heart rate | `text` | BPM |
| `4` | `TEMPERATURE_NUM` | Weather temperature | `text` | Current temp |
| `9` | `BATTERY_NUM` | Battery level | `text` | Percent |
| `12` | `HOUR_NUM` | Hour digits | `text` | Digital hour |
| `13` | `MINUTE_NUM` | Minute digits | `text` | Digital minute |
| `14` | `SECOND_NUM` | Second digits | `text` | Digital second |
| `17` | `DATE_NUM` | Day of month | `text` / `raw` | `"1"`–`"31"` |
| `21` | `WEATHER_NUM` | Weather code | — | Raw weather type |
| `52` | `WEEK_DATA` | Weekday | `enum` | `0`–`6` (for `idximg`) |
| `73` | `TEMPERATURE_TYPE_NUM` | Temp unit | — | C / F |
| `146` | `DISTANCE_NUM` | Distance | `text` | Distance |
| `150` | `HOUR_POINTER` | Hour hand | `percent` | `0`–`10000` → `× 3600 / 10000` |
| `153` | `MINUTE_POINTER` | Minute hand | `percent` | `0`–`10000` → `× 3600 / 10000` |
| `154` | `SECOND_POINTER` | Ticking second hand | `percent` | 1 Hz step |
| `542` | `SWEEP_SECOND` | Sweep second hand | `percent` | Requires `lv.app_set_data_demand(3, 32)` in `resume()`, `0` in `pause()` |
| `214` | `ACTIVITY_TIME` | Activity duration | `text` | Active minutes |
| `333` | `WEATHER_ICON` | Weather icon | `enum` | `0`–`14` (15 icons) |
| `411` | `ENCODER_ACTION` | Crown rotation | `enum` | `17` / `18` for the two directions |
| `412` | `CHECKIN_VAL2` | Check-in calendar arg 2 | `raw` | `checkin_calendar` |
| `416` | `CHECKIN_WEEK` | Check-in week mode | — | `checkin_calendar` |
| `420` | `CHECKIN_VAL1` | Check-in calendar arg 1 | `raw` | `checkin_calendar` |

> SpO2, stress, sleep, month, year, and AM/PM do **not** have confirmed QuickJS DB IDs on this firmware.

---

## 6. Image Asset Formats (`EZIP` & `cf=5` Pointers)

Every LVGL `.bin` image begins with a 4-byte little-endian `lv_img_header_t`:
`header = (cf & 0x1F) | ((width & 0x7FF) << 10) | ((height & 0x7FF) << 21)`.

| Format (`cf`) | Use Case | Notes |
| :---: | :--- | :--- |
| **`cf=1`** (EZIP RGB565) | Opaque backgrounds (`410×502`) & thumbnails (`244×300`) | **Required** for static backgrounds. Encode via SiFli `ezip` (`-rgb565 -binfile 1 -binmode 1`) or Android `libezip.so` (`png2EzipWithTypeNDK(..., "rgb565", 0, 1, 1)`). |
| **`cf=2`** (EZIP RGB565A) | Transparent icons, center caps, bitmap digits (`d_30..39`) | Encode via `ezip` (`-rgb565A -binfile 1 -binmode 1`) or `libezip.so` (`"rgb565a", 0, 1, 1`). |
| **`cf=5`** (`LV_IMG_CF_TRUE_COLOR_ALPHA`) | Rotating analog hands (`hour`, `min`, `sec`) | Uncompressed 3 B/px (RGB565 LE + Alpha8) right after the 4-byte `lv_img_header_t`. |
| **`cf=4`** (`LV_IMG_CF_TRUE_COLOR`) | **DO NOT USE** | Renders as a **black screen** on `KW333_MI`'s LVGL build. |

- **AOD dither rule**: `libezip.so` dithers 24-bit RGB PNGs to RGB565, making `#000000` glow faintly. Convert AOD backgrounds to **palette (mode `P`) PNGs** with index `0 = (0, 0, 0)` before EZIP encoding.
- **Pure-LVGL / vector UI**: Standalone apps can skip large `.bin` backgrounds entirely by using `cont`, `label`, `linebar`, `roundbar`, and `lv.color_make(r, g, b)` on a pure-black AMOLED background.

---

## 7. Deployment, Switching & Deletion Over BLE

### Channel 1: Watch Control (`00006006`)
- **Service UUID**: `00006006-0000-1000-8000-00805f9b34fb`
- **TX (Write)**: `00008001-0000-1000-8000-00805f9b34fb`
- **RX (Notify)**: `00008002-0000-1000-8000-00805f9b34fb`
- **Frame Format**: `6F <cmd> <type> <lenLo> <lenHi> <payload...> 8F` (`type`: `70` = GET, `71` = SET; ACK = `6F 00 00 02 00 <cmd> <status> 8F` where `status 00` = OK)
- **Watchface Commands**:
  - **List watchfaces**: `6F 11 70 01 00 00 8F` → reply contains TLV `00 <len> <utf8_name>\0` entries
  - **Switch watchface**: `6F 11 71 <len+3 LE16> 00 00 <len> <utf8_name> 8F`
  - **Do NOT use `0x11` action `0x01`** (`DeleteWatchfaceByName`) — `KW333_MI` firmware rejects it unconditionally with `status 01`.
  - **Do NOT use `0x42`** (`SwitchWatchface`/`DeleteWatchface` by ID in the vendor SDK) — on `KW333_MI`, `0x42` is `EcardCmdCB`, where `0x42/02` **erases all e-cards**!

### Channel 2: SiFli File Push (`sifli_sd`)
- **Service UUID**: `00000000-0000-0000-6473-5f696c666973`
- **Data Characteristic**: `00000000-0000-0200-6473-5f696c666973` (Write Without Response + Notify)
- **Transport Framing**: Category `0x04`, flag `0=SINGLE / 1=FIRST / 2=MIDDLE / 3=LAST`, `msgLen` (u16 LE on SINGLE/FIRST), payload (MTU-7 first, MTU-5 subsequent).
- **Inner Message Framing**: `cmd (u16 LE) | bodyLen (u16 LE) | body`.
- **Upload Handshake** (for `.zip` install, `type = 5` for QuickJS):
  1. `ENTIRE_START_REQ` (`cmd=0`, body: `type:u16=5`, `phone:u8=2`, `totalBytes:u32`) → wait for `ENTIRE_START_RSP` (`cmd=1`, `result=0`, returns `maxDataLength`, `version`, `blockLength`)
  2. If `version > 0`: `SPACE_REQ` (`cmd=13`, body: `blocks:u32`) → wait for `SPACE_RSP` (`cmd=14`, `result=0`)
  3. For each file (largest first, `.gif` last):
     - `FILE_START_REQ` (`cmd=2`, body: `fileLen:u32`, `nameLen:u16`, `utf8Path` with leading `/`, e.g., `/dyn/dynamic_app/qjs_wf/JW_MyApp/JW_MyApp_main.js`) → wait for `FILE_START_RSP` (`cmd=3`, `result=0`)
     - `FILE_DATA_REQ` (`cmd=4`, body: `sliceIndex1Based:u32`, `sliceBytes` up to `min(4096, maxDataLength)`) → wait for `FILE_DATA_RSP` (`cmd=5`, `result=0`; handle `LOSE_CHECK` `cmd=10` by replying `LOSE_CHECK_RSP` `cmd=11` and rewinding to `expectIndex`)
     - `FILE_END_REQ` (`cmd=6`, empty body) → wait for `FILE_END_RSP` (`cmd=7`, `result=0`)
  4. `ENTIRE_END_REQ` (`cmd=8`, empty body) → wait for `ENTIRE_END_RSP` (`cmd=9`, `result=0`)
- **Remote Deletion of `JW_*` Watchfaces (Push-and-Abort)**:
  1. Strictly validate `name` starts with `JW_` and has a safe alphanumeric/underscore suffix (`len <= 15`).
  2. Send `ENTIRE_START_REQ` (`type=5`, `totalBytes=8`), `SPACE_REQ` (if `version > 0`), and `FILE_START_REQ` for `/dyn/dynamic_app/qjs_wf/<name>/<name>_main.js` (`fileLen=8`).
     - Before replying `FILE_START_RSP (0)`, the firmware deletes the existing `JW_<name>` folder, its watchface list entry, and its matching `AOD_<suffix>` companion.
  3. Immediately send `TERMINATE_REQ` (`cmd=12`, body: `0x0A`) — **never** send `FILE_END` or `ENTIRE_END`. The firmware's abort cleanup removes the newly created empty folder cleanly.
  4. Wait ~600 ms and re-read `GET 11` to confirm `<name>` is gone.

---

## 8. Agent Step-by-Step Procedure for Building a New Watch App

1. **Choose target type & unique ID (`<= 12` chars, max `15`)**:
   - Watchface: `dyn/dynamic_app/qjs_wf/JW_<Short>/` (+ optional `dyn/dynamic_app/qjs_aod/AOD_<Short>/`)
   - Standalone app: `dyn/dynamic_app/qjs_app/<Short>/`
2. **Design for `410 × 502` AMOLED (corner radius `108` px)**:
   - Keep interactive elements and text at least **32–40 px inside the corners** so they aren't clipped by the 108 px corner radius.
   - Prefer `#000000` (pure black) backgrounds for AMOLED battery savings and crispness.
   - Avoid built-in FreeType fonts at large sizes (`>64 px`); bake static labels into `cf=1` EZIP backgrounds and use `cf=2` bitmap digit sprites (`d_30..39.bin`) for dynamic numbers.
3. **Write `<APP_ID>_main.js`**:
   - Subclass `app` from `"lvapp"`, export via `globalThis.<APP_ID> = <APP_ID>;`.
   - Use only verified `/support_script/qjs/*.js` widgets and data IDs from Section 5.
   - **Always** clean up timers (`this.task()`), data demands (`lv.app_set_data_demand(..., 0)`), and crown capture (`this.encoder.request()`) inside `pause()`.
4. **Syntax-check JS locally**:
   - Run `node --check` (or `qjs`) on the raw `.js` file *before* appending the binary CRC trailer.
5. **Encode & Sign Assets**:
   - Encode static images to EZIP (`cf=1` opaque / `cf=2` alpha; palette PNG for AOD backgrounds) and rotating hands to `cf=5`.
   - Pack and sign every `.js` and `.bin` with `pad_and_sign()` / `pack_directory()` from Section 4.
6. **Verify Before Delivering**:
   - Run `verify_zip()` and assert `errors == []` (100% of files 4-byte aligned, valid CRC-32/MPEG-2, ID `<= 15` chars, `*_main.js` present).
   - Keep complete `.zip` size under ~380 KB for fast BLE transfer.
7. **Deploy ONLY with Explicit User Approval**:
   - Transfer the `.zip` to the phone and push via **Meridian → Watchface Studio → Pick Custom `.zip`** (or a `sifli_sd` BLE client).
   - If a watchface fails to render, switch back to a working face and remove the faulty `JW_*` face from Meridian (push-abort delete) or the watch's own picker — the main OS remains untouched.
