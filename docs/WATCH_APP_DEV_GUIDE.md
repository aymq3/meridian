# Watch App & Watchface Development Guide — Cellairis ULTIMA PRO (`KW333_MI` / SiFli `SF32LB551`)

> **Purpose**: Self-contained procedure and technical reference so any developer or AI agent can reliably design, write, package, verify, and (when explicitly authorized) deploy custom **QuickJS + LVGL** watchfaces and standalone dynamic apps for this smartwatch.

---

## 1. Hardware & Runtime Target

| Property | Value |
| :--- | :--- |
| **Model / Product Code** | Cellairis ULTIMA PRO (`M-SWULTIMAPGM`) / OEM `KW333_MI` |
| **SoC / OS** | SiFli `SF32LB551` (Dual Cortex-M33 HCPU + LCPU), **RT-Thread** + **LVGL** + **QuickJS (`qjs`)** |
| **Display** | CO5300 AMOLED, **`410 × 502` px**, corner radius **`108` px** |
| **Thumbnail Size** | **`244 × 300` px**, corner radius **`64` px** |
| **Inputs** | Capacitive touch (`CHSC6x`), **3 physical buttons** + **rotating crown (`encoder`)** |
| **Dynamic Storage** | SPI NAND FAT filesystem mounted at `/dyn/` |
| **Bluetooth** | Dual-mode BLE + BT Classic (SPP / HFP / AVRCP) |

---

## 2. What Can Be Deleted vs. Built

| App Category | Location on Watch | Can Delete Over BLE? | Can Build & Install? |
| :--- | :--- | :--- | :--- |
| **Built-in C Apps** (HR, Workouts, AI, etc.) | Compiled into `HCPU` flash (`/built_in_app/`) | **No** (`HCPU` OTA enforces RSA signature verification on `ctrl_packet.bin`) | **No** (blocked by signed `ctrl_packet.bin` over BLE) |
| **Dynamic Watchfaces** | `/dyn/dynamic_app/qjs_wf/<NAME>/` | **Yes** (`DeleteWatchfaceByName` over `00006006`) | **Yes** — plaintext QuickJS + EZIP assets, **no signature** |
| **Dynamic AOD Faces** | `/dyn/dynamic_app/qjs_aod/AOD_<NAME>/` | **Yes** (paired with watchface) | **Yes** — plaintext QuickJS + EZIP assets, **no signature** |
| **Dynamic Standalone Apps** | `/dyn/dynamic_app/qjs_app/<NAME>/` | **Yes** (`app_fat_qjs_del_app` / dynamic app manager) | **Yes** — plaintext QuickJS (`QJS.APP`), **no signature** |

> [!IMPORTANT]
> **Safety Rule**: Never flash full firmware (`HCPU`/`LCPU`/bootloader) over BLE — this watch has **no external USB/UART recovery port**. Stick to `/dyn/dynamic_app/` QuickJS packages, which are sandboxed on the NAND FAT filesystem and cannot brick the bootloader.

---

## 3. Package Directory Structure

A deployable package is a standard `.zip` archive whose internal paths map directly onto the watch's `/dyn/` FAT filesystem.

### A. Watchface (+ Optional AOD) Package
```text
dyn/
└── dynamic_app/
    ├── qjs_wf/
    │   └── <APP_ID>/
    │       ├── <APP_ID>_main.js        # Required: QuickJS entry point
    │       ├── <APP_ID>_thumb.bin      # Required: 244x300 EZIP thumbnail
    │       ├── <APP_ID>_language.js    # Optional: localized strings
    │       └── <APP_ID>_*.bin          # Optional: EZIP image/font/pointer assets
    └── qjs_aod/                        # Optional: Always-On Display companion
        └── AOD_<SUFFIX>/
            ├── AOD_<SUFFIX>_main.js
            └── AOD_<SUFFIX>_*.bin
```
- **Naming convention**: Official watchfaces use `JW_<ID>` (e.g., `JW_KHMI033301` with main script `JW_KHMI033301_main.js` and `globalThis.JW_KHMI033301 = JW_KHMI033301;`).
- Always match:
  1. Directory name = `<APP_ID>`
  2. Entry script filename = `<APP_ID>_main.js`
  3. Exported class name = `globalThis.<APP_ID> = <APP_ID>;`

### B. Standalone QuickJS App (`QJS.APP`) Package
```text
dyn/
└── dynamic_app/
    └── qjs_app/
        └── <APP_ID>/
            ├── <APP_ID>_main.js        # Required: QuickJS entry point
            ├── <APP_ID>_thumb.bin      # Recommended: app icon/thumbnail (EZIP)
            ├── <APP_ID>_language.js    # Optional: i18n strings
            └── <APP_ID>_*.bin          # Optional: EZIP assets
```
- The `HCPU` loader resolves scripts with the format strings `%s%s/%s_main.js`, `%s%s/%s_thumb.bin`, and `%s%s/%s_language.js`.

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

### Reference Python Packer / Verifier
```python
import struct, zipfile
from pathlib import Path

def crc32_mpeg2(data: bytes) -> int:
    crc = 0xFFFFFFFF
    for b in data:
        crc ^= (b << 24)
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
    if len(raw) < 4 or (len(raw) % 4) != 0:
        return False
    body, trailer = raw[:-4], struct.unpack("<I", raw[-4:])[0]
    return crc32_mpeg2(body) == trailer
```
> Verified against official `KW333_MI` files (`work/wf01/`):
> - `JW_KHMI033301_main.js` → `0xbe36fcb5` (exact match)
> - `AOD_KHMI033301_main.js` → `0x5ed8400e` (exact match)
> - `JW_KHMI033301_img0.bin` → `0xefa88a24` (exact match)

---

## 5. QuickJS + LVGL Programming Model

### Built-in Modules
- `import * as lv from "lv"` — Core LVGL bindings (`lv.color_make(r, g, b)`, `lv.app_db_get_val_*`, `lv.app_set_data_demand`, `lv.get_agif_support`, etc. — 565 extracted symbols listed in `work/qjs_lv_api.txt`).
- `import { app } from "lvapp"` — Base application lifecycle class.
- `lvext` — Extended LVGL bindings compiled into `HCPU`.

### Built-in Widget Modules (`/support_script/qjs/*.js`)
Verified from `com.huawo.watchface.custom` in `classes6.dex`:

| Module Path | Class | Purpose |
| :--- | :--- | :--- |
| `/support_script/qjs/cont.js` | `cont` | Container / layout panel |
| `/support_script/qjs/label.js` | `label` | Text & bitmap-font label (`set_text`, `set_pos`, `set_size`, `set_align`, `set_long_mode`, `set_font_image`, `bind`) |
| `/support_script/qjs/img.js` | `img` | Static EZIP image (`set_src`, `set_pos`) |
| `/support_script/qjs/idximg.js` | `idximg` | Indexed sprite/icon switcher (`prefix`, `select`, `bind`) |
| `/support_script/qjs/pointer.js` | `pointer` | Rotating analog hand (`set_src`, `set_range`, `set_pos`, `set_pivot`, `set_value`, `bind`) |
| `/support_script/qjs/encoder.js` | `encoder` | **Rotating crown input** (`request()`, `release()`) |
| `/support_script/qjs/linebar.js` | `linebar` | Linear progress bar |
| `/support_script/qjs/roundbar.js` | `roundbar` | Circular/arc progress bar |
| `/support_script/qjs/linegraph.js` | `linegraph` | Line chart / sparkline |
| `/support_script/qjs/linklabel.js` | `linklabel` | Clickable / linked label |
| `/support_script/qjs/launcher.js` | `launcher` | Shortcut launcher widget |
| `/support_script/qjs/gif.js` | `gif` | Animated GIF / AGIF |
| `/support_script/qjs/idxanimimg.js` | `idxanimimg` | Indexed frame animation |
| `/support_script/qjs/seqframe.js` | `seqframe` | Sequential frame animation |
| `/support_script/qjs/bubbles.js` | `bubbles` | Interactive bubble physics widget |
| `/support_script/qjs/rainbow.js` | `rainbow` | Rainbow arc widget |
| `/support_script/qjs/straight.js` | `straight` | Straight indicator |
| `/support_script/qjs/splitpart.js` | `splitpart` | Split-part widget |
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
        super(1); // 1 = watchface/active app, 0 = AOD
    }

    start() {
        // Create LVGL widgets attached to this.root()
        // Use this.path() + "asset.bin" for assets in the same directory
        this.bg = new cont(this.root());
        this.bg.set_pos(0, 0);
        this.bg.set_size(410, 502);

        this.encoder = new encoder(this.root());
    }

    resume() {
        // Refresh data from lv.app_db_get_val_* and claim crown if needed
        lv.app_set_data_demand(5, 0);
        this.encoder.request();
    }

    pause() {
        // ALWAYS stop timers & release crown/data demands to prevent battery drain!
        this.task();
        lv.app_set_data_demand(5, 1);
        this.encoder.release();
    }
}

globalThis.JW_MyApp = JW_MyApp;
```

### Known `lv.app_db_get_val_*` Data IDs (Observed in Official Watchfaces)
- `lv.app_db_get_val_text(17)` — Day of month text
- `lv.app_db_get_val_enum(52)` — Day of week enum (`0`–`6`)
- `lv.app_db_get_val_percent(150)` — Hour hand percent (`0`–`10000`, map to `0`–`3600` tenths of a degree)
- `lv.app_db_get_val_percent(153)` — Minute hand percent (`0`–`10000`)
- `lv.app_db_get_val_percent(542)` — Second hand percent (`0`–`10000`; requires `lv.app_set_data_demand(3, 32)` in `resume()` and `lv.app_set_data_demand(3, 0)` in `pause()`)
- Additional IDs (battery, steps, HR, SpO2, weather, etc.) can be extracted from `com.huawo.watchface.custom` in `app/com.huawo.hawofit-base.apk` (`classes6.dex`) or other official watchface `.zip`s listed in `KW333_MI.json`.

---

## 6. Asset Format (`EZIP` `.bin` Files)

- Watch images (backgrounds, icons, thumbnails, bitmap font digits) use SiFli's hardware-accelerated **EZIP** `.bin` format (`lv_img_dsc_t` header + EZIP compressed payload + 4-byte alignment + 4-byte LE CRC-32/MPEG-2).
- Header inspection of `JW_KHMI033301_img0.bin`: bytes 12–15 encode width & height (`0x019a` = 410, `0x01f6` = 502).
- **Conversion options**:
  - **Pure-LVGL / vector UI**: Avoid large `.bin` backgrounds altogether by using `cont`, `label`, `linebar`, `roundbar`, and `lv.color_make(r, g, b)` on a pure-black AMOLED background (fastest boot, smallest size, zero EZIP dependency except optional thumbnail).
  - **Custom graphics**: Convert PNG → EZIP `.bin` using SiFli's open-source `ezip` tool from `OpenSiFli/SiFli-SDK` (target `SF55x`, `rgb565`/`rgb565A`/`rgb888`), or the `libezip.so` JNI library (`com.sifli.ezip`) on Android.

---

## 7. Deployment & Deletion Over Bluetooth (BLE)

### Channel 1: Watch Control & App/Watchface Management
- **Service UUID**: `00006006-0000-1000-8000-00805f9b34fb`
- **TX (Write)**: `00008001-0000-1000-8000-00805f9b34fb`
- **RX (Notify)**: `00008002-0000-1000-8000-00805f9b34fb`
- **Framing**: `0x6f ... 0x8f`
- **Relevant Ops** (in `com.huawo.sdk.bluetoothsdk.interfaces.ops`):
  - `GetWatchfaceNameList` — list installed dynamic watchfaces
  - `SwitchWatchface` — switch active watchface
  - `DeleteWatchfaceByName` — delete a dynamic watchface from `/dyn/dynamic_app/`
  - `GetDeviceWatchfaceAvailableStorage` — check free NAND space

### Channel 2: SiFli File Push (`sifli_sd`)
- **Service UUID**: `00000000-0000-0000-6473-5f696c666973`
- **Data Characteristic**: `00000000-0000-0200-6473-5f696c666973` (Classic BT SPP `00001101-...` also supported)
- **Transfer Handshake** (`com.sifli.watchfacesdk`):
  1. `SFWatchfaceFileSpaceRequest` → verify free NAND blocks
  2. `SFWatchfaceEntireStartRequest` (`type`, `totalBytes`)
  3. For each file in `.zip`: `FileStart` → sliced `FileData` (1024–4096 B chunks, with `LoseCheck` retransmit on packet loss) → `FileEnd`
  4. `SFWatchfaceEntireEndRequest`

---

## 8. Agent Step-by-Step Procedure for Building a New Watch App

When an agent is asked to create a new watch app or watchface:

1. **Choose target type & unique ID**:
   - Watchface: `dyn/dynamic_app/qjs_wf/JW_<ShortName>/`
   - Standalone app: `dyn/dynamic_app/qjs_app/<ShortName>/`
   - Keep `<ShortName>` short, alphanumeric + underscore, no spaces.
2. **Design for `410 × 502` AMOLED (radius `108` px)**:
   - Keep interactive elements and text at least **32–40 px inside the corners** so they aren't clipped by the 108 px corner radius.
   - Prefer `#000000` (pure black) backgrounds for AMOLED battery savings and crispness.
   - Minimize large images/animations so wake-up latency stays instant.
3. **Write `<APP_ID>_main.js`**:
   - Subclass `app` from `"lvapp"`, export via `globalThis.<APP_ID> = <APP_ID>;`.
   - Use only verified `/support_script/qjs/*.js` widgets and symbols present in `work/qjs_lv_api.txt`.
   - **Always** clean up timers (`this.task()`), data demands (`lv.app_set_data_demand(..., 0)`), and crown capture (`this.encoder.release()`) inside `pause()`.
4. **Syntax-check JS locally**:
   - Run a quick syntax check (`node --check` or QuickJS `qjs` if installed, or basic parser check) *before* appending the binary CRC trailer.
5. **Package & Sign with CRC-32/MPEG-2**:
   - Run `pad_and_sign()` on **every** `.js` and `.bin` file.
   - Zip with `dyn/dynamic_app/...` relative paths (using standard `ZIP_DEFLATED` or `ZIP_STORED`).
6. **Verify before pushing**:
   - Unzip in a temp directory and assert `verify_file(raw) == True` for 100% of files inside the `.zip`.
   - Confirm total uncompressed size fits comfortably in available watch NAND storage.
7. **Deploy ONLY with explicit user approval**:
   - Push via **Meridian** (Watchface & QuickJS Studio) or the SiFli `sifli_sd` BLE client.
   - If the watch rejects or fails to render an app, simply switch back to a working watchface and delete the faulty one via `DeleteWatchfaceByName` — the main OS remains untouched.
