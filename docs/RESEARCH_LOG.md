# Cellairis ULTIMA PRO (`KW333_MI`) — Research & Development Log

## 1. Device Identification & Hardware Baseline

From the watch About screen (`watch/IMG_20261224_234818755_HDR.jpg`), box (`watch/IMG_20261224_234732393_HDR.jpg`), manual (`watch/IMG_20261224_234334001_HDR.jpg`), and `KW333_MI.json`:

| Field | Value |
| :--- | :--- |
| **Retail Name / Model** | Cellairis ULTIMA PRO (`M-SWULTIMAPGM`) |
| **OEM Product Code** | `KW333_MI` (Huawo / HaWoFit) |
| **Companion App** | `com.huawo.hawofit` (HaWoFit) |
| **MCU** | **SiFli** (`"mcu": "sifli"` — SF32LB52x / SF32LB55x / SF32LB56x family, RT-Thread OS) |
| **Display** | Xinli, 410 × 502 px, corner radius 108, rectangular |
| **Buttons** | 3 (including rotating crown encoder!) |
| **Firmware Version** | `V1.0.2R0.1T0.3H0.0B38` |
| **Bluetooth** | Dual-mode: BLE + BT Classic / SPP / HFP / AVRCP |
| **Physical Ports** | None externally (magnetic charging contacts only, DC 5V-1A) |

### Environment
- **Android phone**: Android 11 (API 30) device via ADB, paired to the watch.
- **Host PC**: Linux host with Bluetooth adapter (`bluetoothctl` installed).
- **Companion APKs** (`app/`): `com.huawo.hawofit-base.apk` (8 DEX files) + `com.huawo.hawofit-split_config.arm64_v8a.apk`.

---

## 2. APK & Protocol Findings

### Native Libraries (`arm64-v8a`)
- `libezip.so` — SiFli EZIP hardware-accelerated image compression library
- `libsfwatchface.so` — SiFli watchface library
- `libqiwo_bmp_convert.so`, `libqiwo_pack.so` — Huawo/Qiwo asset conversion & packing

### SiFli SDKs Embedded in APK
- **`classes6.dex`**: `com.huawo.sdk.bluetoothsdk.slifi.*` and `com.huawo.watchface.custom.*` (Huawo QuickJS watchface generator & BLE/SPP file push)
- **`classes7.dex`**:
  - `com.sifli.siflidfu` — Official SiFli Android DFU SDK
  - `com.sifli.watchfacesdk` — Official SiFli Watchface / File Push SDK
  - `com.sifli.ezip` — SiFli EZIP JNI bindings
  - `com.sifli.siflicore` — BLE (`blecore`) and Classic BT (`btbr` / SPP) transport layers

### Bluetooth UUIDs Found in APK
- **SiFli Serial Data / DFU / Watchface Service**:
  - `00000000-0000-0000-6473-5f696c666973` (ASCII suffix `6473-5f696c666973` = `"sifli_sd"` reversed)
  - `00000000-0000-0100-6473-5f696c666973`
  - `00000000-0000-0200-6473-5f696c666973`
- **Classic BT SPP**: `00001101-0000-1000-8000-00805f9b34fb`

---

## 3. MAJOR BREAKTHROUGH — Plaintext QuickJS (`qjs`) + LVGL Runtime!

Downloading a real watchface package for `KW333_MI` (`JW_KHMI033301(9).zip`, 472,734 bytes, using IPv4 `curl -4` from `https://static.huawo-wear.com/files/2025-10-13/f419f45df213870739368426a6af7ff6/JW_KHMI033301(9).zip`) and extracting it into `work/wf01/` revealed:

### Directory Structure inside Watchface `.zip`
```
dyn/dynamic_app/
├── qjs_aod/AOD_KHMI033301/
│   ├── AOD_KHMI033301_main.js       (Plaintext QuickJS source!)
│   └── AOD_KHMI033301_*.bin         (EZIP compressed assets)
└── qjs_wf/JW_KHMI033301/
    ├── JW_KHMI033301_main.js        (Plaintext QuickJS source!)
    ├── JW_KHMI033301_img0.bin       (410x502 EZIP background)
    ├── JW_KHMI033301_thumb.bin      (Thumbnail)
    └── JW_KHMI033301_*.bin          (Fonts, pointers, icons)
```

### File Checksum Format (Verified!)
- **NO cryptographic signature or encryption** on watchface/dynamic app `.js` or `.bin` files!
- Every file is **4-byte aligned** (`.js` padded with `0x20` spaces; `.bin` padded with `0x00` bytes) followed by a **4-byte little-endian CRC-32/MPEG-2** (`poly=0x04C11DB7, init=0xFFFFFFFF, refin=false, refout=false, xorout=0x00000000`).
- Verified exact match on `JW_KHMI033301_main.js` (`0xbe36fcb5`), `AOD_KHMI033301_main.js` (`0x5ed8400e`), and `JW_KHMI033301_img0.bin` (`0xefa88a24`).

### Built-in QuickJS + LVGL APIs Found in APK (`classes6.dex`)
Watchfaces import directly from `lv`, `lvapp`, and `/support_script/qjs/`:
- **Core**: `import * as lv from "lv"`, `import { app } from "lvapp"` (lifecycle hooks: `start()`, `resume()`, `pause()`, `this.root()`, `this.path()`, `this.task()`)
- **Hardware Input**: `new encoder(this.root())` with `encoder.request()` / `encoder.release()` (rotating crown!) + touch/click events
- **Widgets (`/support_script/qjs/`)**: `cont`, `img`, `label`, `idximg`, `pointer`, `gif`, `idxanimimg`, `seqframe`, `linebar`, `linegraph`, `roundbar`, `rainbow`, `straight`, `bubbles`, `checkin_calendar`, `launcher`, `linklabel`, `splitpart`
- **Data / Sensors**: `lv.app_db_get_val_text(id)`, `lv.app_db_get_val_enum(id)`, `lv.app_db_get_val_percent(id)`, `lv.app_db_get_val_raw(id)`, `lv.app_set_data_demand(...)`, `lv.color_make(r, g, b)`

This means **arbitrary custom interactive software** (games, utilities, custom UIs, crown-controlled apps) can be written in plain JavaScript and loaded as a QuickJS dynamic app/watchface over BLE/SPP — **with zero risk of bricking the bootloader or main firmware!**

---

## 4. Firmware Update API & Linux BLE Probe Results

### Firmware Update API (`api.huawo-wear.com`)
- `curl -4` to `https://api.huawo-wear.com/api/v1/devices/upgrades?...` reached the server over IPv4 and returned `{"code":500000,"msg":"未知错误","data":null,"ok":false}` (needs the app's auth token/exact parameters; `api.huawo-wear.com` also occasionally times out from this network).
- `hzstatic.huawo-wear.com` returned HTTP 404 for the `KW333_MI` watchface; `static.huawo-wear.com` over IPv4 (`-4`) returned HTTP 200 immediately (previous timeout was IPv6).
- Checking HaWoFit's "Firmware Update" screen on the phone while watching `adb logcat` is the cleanest way to see if an official OTA `.zip` exists for `KW333_MI` (and whether `ctrl_packet.bin` is signed/encrypted).

### Linux BLE Scan (`bluetoothctl`)
- A 5-second BLE scan from Linux saw no advertisements from the watch — expected, because the watch is actively connected to the Android phone, and BLE peripherals stop advertising while connected to a central.
- To inspect the watch's live GATT services directly from Linux, the watch would need to be temporarily disconnected from the phone (e.g., turning Bluetooth off on the phone briefly).

---

## 5. Watch BLE Command Surface (`com.huawo.sdk.bluetoothsdk.interfaces.ops`)

Extracted **437 BLE op classes** from `classes6.dex`, including direct watch control & background-service toggles:
- **Feature & App Toggles**: `GetFeatureSwitches` / `SetFeatureSwitches`, `SetAppStatus`, `GetDeviceFeatures`
- **Background Sensor Polling (performance/battery impact)**: `SetHeartrateMonitorInterval`, `SetSpO2MonitorInterval`, `SetStressMonitorInterval`, `SetRespiratoryRateMonitorInterval`, `SetSkinTemperatureMonitorInterval`, `SetAutoDetectWorkoutsSwitch`, `SetSedentaryReminder`, `SetDrinkWaterReminder`, `SetWashHandReminder`
- **Watchface / Storage Management**: `GetWatchfaceNameList`, `DeleteWatchfaceByName`, `SwitchWatchface`, `GetDeviceWatchfaceAvailableStorage`, `DelAlbumFiles`
- **System / OTA**: `GetFirmwareVersion`, `GetOtaAddress`, `EnterOta`, `RebootDevice`, `ResetDevice`

---

## 6. Official Firmware Analysis (`HS09_KW333_MI_V1.2.0B49.zip`)

Triggered a read-only Firmware Update check in HaWoFit while monitoring `adb logcat`.

### Live BLE Control Channel Observed in Logcat
- **Service**: `00006006-0000-1000-8000-00805f9b34fb`
- **TX (Write)**: `00008001-0000-1000-8000-00805f9b34fb` (e.g., `6f94700100008f`)
- **RX (Notify)**: `00008002-0000-1000-8000-00805f9b34fb` (e.g., `6f94800100018f`)
- Frame delimiters: `0x6f` ... `0x8f`.

### Official OTA Package Discovered & Inspected (Read-Only, Not Flashed)
- **URL**: `https://static.huawo-wear.com/files/2026-01-28/e7f6f688aa091214873465abe803b99b/HS09_KW333_MI_V1.2.0B49.zip` (2,492,672 bytes, MD5 verified)
- **Diff Resource URL**: `https://static.huawo-wear.com/files/2026-01-28/ca3a75d0dda8d62e372d29c627d466b4/V1.0.2B38_to_V1.2.0B49_diff.zip`
- **Contents**:
  - `Ota/ctrl_HS09_KW333_MI_V1.2.0B49.bin` (1,653 bytes, entropy 7.89 — encrypted/signed control packet)
  - `Ota/hcpu_HS09_KW333_MI_V1.2.0B49.bin` (3,255,208 bytes — **plaintext** ARM Cortex-M33 firmware after 36-byte header; MSP `0x20057780`, Reset `0x100031cd`)
  - `Ota/lcpu_HS09_KW333_MI_V1.2.0B49.bin` (448,880 bytes — plaintext LCPU/BLE firmware)
  - `Ota/patch_lcpu_HS09_KW333_MI_V1.2.0B49.bin` (15,216 bytes)
  - `Diff/diff_ctrl_HS09_KW333_MI_V1.2.0B49.bin` (1,127 bytes, entropy 7.85)

### Exact Hardware Identified from `hcpu` Strings
| Component | Identified Part |
| :--- | :--- |
| **SoC** | **SiFli `SF32LB551`** (Dual Cortex-M33 HCPU + LCPU, RT-Thread + LVGL + QuickJS) |
| **Display IC** | **CO5300** (AMOLED, 410 × 502) |
| **Touch IC** | **CHSC6x** (`chsc6x`) |
| **Audio Amp** | **AW8155** (`sifli_aw8155`) |
| **Flash Storage** | **SPI NAND** (`drv.spi_nand`, FAL MTD NAND + FAT filesystem) |

### BLE DFU Signature / Full-Firmware Verdict (not proof of hardware secure-boot state)
- `hcpu` explicitly performs control-header signature verification during BLE DFU:
  - `dfu_ctrl_ctrl_header_sig_verify_ext FAIL!!!!!!!!!!!!!!`
  - `dfu_ctrl_packet_code_fw_handler reject`
- `ctrl_HS09_KW333_MI_V1.2.0B49.bin` is encrypted/signed (entropy 7.89), so **unsigned/custom full-firmware flashes over BLE DFU will be rejected** (and attempting full-firmware replacement over BLE without external UART/SWD recovery ports carries permanent brick risk).
- This proves that the stock **BLE update path** checks a signature. It does **not** by itself prove whether the chip's efuse-backed secure boot is enabled when programming through JTAG/SWD or the boot-ROM download interface; that still requires a read-only flash/security-state check.

### Major Bonus Discovery: Standalone QuickJS Apps (`QJS.APP`)!
`hcpu` supports **full standalone QuickJS apps**, not just watchfaces:
- `/dyn/dynamic_app/qjs_app/` — Standalone QuickJS dynamic apps (`QJS.APP`, `qjs_app_init`, `qjs_app_handler`)
- `/dyn/dynamic_app/qjs_wf/` — QuickJS watchfaces
- `/dyn/dynamic_app/qjs_aod/` — QuickJS Always-On Displays
- `/built_in_app/qjs_app/` — Built-in QuickJS apps
- All pushed via SiFli's unsigned CRC-32/MPEG-2 file push protocol — **zero signature checks, zero brick risk**.

---

## 7. QuickJS Runtime API & SiFli BLE File-Push Protocol

### QuickJS + LVGL API Surface (Extracted from `hcpu`)
- Extracted the LVGL/QuickJS binding string table from `hcpu` (`0x2d6800..0x2d9177`) into `work/qjs_lv_api.txt`.
- Confirmed modules & entry points:
  - Modules: `lv`, `lvext`, `lvapp`, plus `/support_script/qjs/*.js`
  - App entry pattern: `%s%s/%s_main.js` (and optional `%s%s/%s_language.js`)
  - Dynamic directories on SPI NAND FAT (`/dyn/`):
    - `/dyn/dynamic_app/qjs_wf/` (QuickJS watchfaces)
    - `/dyn/dynamic_app/qjs_aod/` (QuickJS AOD)
    - `/dyn/dynamic_app/qjs_app/` (Standalone QuickJS apps)
  - Full LVGL UI primitives available to JS: buttons (`btn_*`), containers (`cont_*`), labels (`label_*`), images (`img_*`), animations (`anim_*`), curved text (`lvsfcurve_*`), drag/touch (`set_drag_throw`, `get_act_x/y`), rotating crown (`encoder`), timers (`this.task()`), and watch DB sensors (`app_db_get_val_*`).
- Bonus finding: `hcpu` also contains a hidden `app_set_developer` settings page string.

### Resource Diff Package (`V1.0.2B38_to_V1.2.0B49_diff.zip`)
- Downloaded into `work/res_diff.zip` (405,913 bytes, read-only).
- Contains `/app_config/ota_file_list_ota.txt`, `ota_file_list_order.txt`, and `/ota_res_diff/*` (language `.bin`s, icons, `.agif`, `.wav`) — all unsigned with the same 4-byte CRC-32/MPEG-2 trailer.

### SiFli Watchface / File-Push BLE Protocol (`com.sifli.watchfacesdk`)
- **BLE Service**: `00000000-0000-0000-6473-5f696c666973` (`sifli_sd`)
- **Data Characteristic**: `00000000-0000-0200-6473-5f696c666973` (also supports Classic BT SPP `00001101-...`)
- **Packet Flow** (`SFSerialTransportPack` + `SFWatchfaceCommandType`):
  1. `SFWatchfaceFileSpaceRequest` -> `SFWatchfaceSpaceResponse` (check free NAND space)
  2. `SFWatchfaceEntireStartRequest` (`type`, `totalBytes`) -> `SFWatchfaceEntireStartResponse`
  3. Per file in `.zip`:
     - `SFWatchfaceFileStartRequest` -> `SFWatchfaceFileStartResponse`
     - `SFWatchfaceFileDataRequest` (sliced chunks, default 1024–4096 B, with `SFWatchfaceLoseCheck` retransmit support) -> `SFWatchfaceFileDataResponse`
     - `SFWatchfaceFileEndRequest` -> `SFWatchfaceFileEndResponse`
  4. `SFWatchfaceEntireEndRequest` -> `SFWatchfaceEntireEndResponse`
- **File Packaging**: Standard `.zip` containing `dyn/dynamic_app/qjs_wf/<NAME>/<NAME>_main.js` (or `qjs_app/`) + EZIP `.bin` assets, each 4-byte aligned with a 4-byte LE CRC-32/MPEG-2 trailer.

---

## 8. Full Custom Firmware vs Dynamic QuickJS Packages (2026-12-25)

- **Scope correction:** QuickJS watchfaces/AODs/standalone apps under `/dyn/dynamic_app/` do not replace the built-in launcher, system UI, or preinstalled C apps. They only add or skin functionality on top of the stock HCPU firmware.
- **To change the built-in UI or remove/replace preinstalled apps, the HCPU firmware itself must be replaced** (and likely the LCPU image/bootloader as well). This is a full-firmware project, not a `.zip` push.
- **Stock BLE DFU is not a custom-firmware path:** `hcpu` contains `dfu_ctrl_ctrl_header_sig_verify_ext FAIL!!!!!!!!!!!!!!` and `dfu_ctrl_packet_code_fw_handler reject`; the stock `ctrl_*` header is encrypted/signed. An unsigned custom image cannot be assumed to pass the stock update flow.
- **Physical recovery/flashing is required:** SiFli documents SF32LB55x recovery via `MODE` pin (high = boot ROM/download mode) plus UART (UART3/UART4 depending on flow) or SWD/J-Link. Those test points are internal on the watch, so no closed-case or purely-BLE rescue path is known for `ULTIMA PRO`.
- **Secure boot must be checked before touching flash:** SiFli's boot ROM supports unsigned plaintext images in non-secure/default setups (e.g. JTAG/Flash-table path), but once secure boot is enabled with efuse root key and RSA key hash, images must be signed by the matching private key. A read-only SWD/Flash dump of the device's flash config/security state is needed to determine which case applies. Do not write efuses.
- **Safe engineering sequence (if hardware access is approved):**
  1. Open the watch and identify SWD (`SWDIO`, `SWCLK`, `RSTN`, GND/Vref) and/or UART/boot-mode pads; use level-correct wiring.
  2. Read/dump the full stock SPI NAND first (including calibration/MAC/NV data), store multiple copies, and verify readback. Do not erase efuse or calibration blocks.
  3. Inspect the flash config/secure-boot state. If secure boot is enabled with no vendor key, stop: unsigned custom firmware is not possible without a signature bypass/vendor key.
  4. Bring up a minimal SiFli SDK image targeting KW333 hardware (display CO5300 410x502, touch, PMU, NAND, buttons/crown, sensors, BLE LCPU), ideally RAM-run/debug first, then A/B ping-pong slots with rollback.
- **Comparable community projects (not drops for KW333, but prove feasibility on sibling SF32 chips):**
  - `reezpatel/alt1` — custom RT-Thread/LVGL OS on SF32LB527 with custom bootloader, A/B updates, and `sftool` UART flashing.
  - `amir1387aht/hk_watchs_hack` — SiFli SDK build and UART flashing for HK watches (SF32LB525).
- **Current status:** No hardware was opened, no flash was read or written, and no custom full-firmware image has been built or tested for KW333.


---

## 12. Hardware-Verified Protocol & Watchface Findings

Additional findings confirmed through live hardware testing on `KW333_MI` (`V1.0.2R0.1T0.3H0.0B38`) and `hcpu` disassembly:

### Watchface & EZIP Format Findings
- **15-character ID limit**: The watch firmware stores watchface names in a 16-byte C buffer (`15` chars + NUL). Watchface IDs of 16+ characters render as a **black screen** and appear truncated in `GetWatchfaceNameList`. Keep IDs `<= 12` chars (`JW_<Short>` / `AOD_<Short>`).
- **Deleting dynamic `JW_*` watchfaces**: On `KW333_MI`, BLE command `0x11` action `0x01` (`DeleteWatchfaceByName`) is **unconditionally rejected with `status 01`** before reading the name (`0x11` only implements action `0x00` switch). **Do not** send `0x42/01` or `0x42/02` (`SwitchWatchface`/`DeleteWatchface` by ID in the SDK) — on this firmware `0x42` is `EcardCmdCB`, where `0x42/02` erases all e-cards! Instead, remote deletion of `JW_<name>` (and its paired `AOD_<name>`) works via the SiFli push service (`00000200-6473-5f696c666973`): send `ENTIRE_START` (`type=5`, `total=8`), `SPACE_REQ` (if `version > 0`), and `FILE_START` for `/dyn/dynamic_app/qjs_wf/<name>/<name>_main.js` — the firmware deletes the existing folder, list entry, and `AOD_` companion before acknowledging `FILE_START` — then immediately send `TERMINATE` (`0x0C`, reason `0x0A`) so the error cleanup path removes the empty partial folder without installing a broken face.
- **Mandatory native EZIP (`cf=1` / `cf=2`)**: Uncompressed `cf=4` (`LV_IMG_CF_TRUE_COLOR`) backgrounds render as a **black screen** on this LVGL build. Static images require SiFli EZIP via `libezip.so` (`png2EzipWithTypeNDK(png, len, "rgb565"|"rgb565a", 0, 1, 1)` → `cf=1` opaque / `cf=2` alpha), while live-rotated analog hands require uncompressed `cf=5` (`LV_IMG_CF_TRUE_COLOR_ALPHA`, 3 B/px: RGB565 LE + Alpha8).
- **AOD dithering quirk**: `libezip.so` dithers 24-bit RGB PNGs to RGB565, lighting ~34% of `#000000` pixels faintly. Converting AOD backgrounds to **palette (indexed) PNGs** before `libezip.so` bypasses dithering and keeps 96–97%+ of AMOLED pixels pure `#000000` off.
- **`/images/ezip/` safety boundary**: Never push files to `/images/ezip/` over the unsigned `ble_watchface` channel — `app_fat_manager_remove_js_file: del_dir:%s` deletes the parent directory on cleanup/error. Official `/images/ezip/` resource updates go through RSA-2048 signed BLE DFU (`DFU_APP_RES_FILE_START_IND` + `diff_ctrl_*.bin`). Keep all custom pushes strictly inside `/dyn/dynamic_app/` (`qjs_wf`, `qjs_aod`, `qjs_app`) or `/music/photo/`.

### BLE Control Protocol Quirks (`00006006`)
- **Per-app watch notification filter (`0x9E`)**: `SetSocialAppSwitches` (`6F 9E 71 22 00 00 00 <32-byte mask> 8F`) controls a 256-bit watch-side filter (LSB-first); `GetSocialAppSwitches` (`6F 9E 70 01 00 00 8F`) returns the 32-byte mask directly at payload offset 0. Setting all 32 bytes to `0xFF` lets the phone companion app act as the sole notification filter.
- **Always-On Display & Raise-to-Wake (`0x90`, `0x91`, `0x15`)**: `FeatureSwitch` bit 28 (`OFF_SCREEN_DISPLAY`, *息屏显示*) controls Always-On Display; bit 24 (`SCREEN_ALWAYS_ON`) is keep-screen-awake; bit 14 (`RAISE_TO_WAKE`) is Raise to Wake. Always write individual switches via `SetFeatureSwitch` (`6F 90 71 03 00 01 <bit> <0|1> 8F`) rather than the full 32-bit mask: the firmware's `User_WristUpdateState` keeps the saved Raise-to-Wake setting separately from runtime bit 14 and forces runtime bit 14 to `0` whenever **Do Not Disturb** (`GET 15 00`: `[scheduled, startH, startM, endH, endM, allDay]`), **Theatre Mode** (`GET 91 00` bit 5), or a Pomodoro session is active. Writing the full mask back while DND/Theatre Mode is active would silently overwrite the saved Raise-to-Wake setting to OFF.
- **Contacts (`0x06`)**: `KW333_MI` silently ACKs legacy `SetContacts` (`00 01`) without storing contacts; use `SetContacts2` (`06 04 <count u32 LE>`, item prefix `05 04 <index u32 LE>`).
- **Alarms (`0x9C`)**: HaWoFit creates alarms one-by-one via `GetReminderOrAlarmAvailableID` + `EditAlarm` (up to 10 alarms) rather than the bulk `SetAlarms` command.
- **Health History & Workouts**: `BD` packed history is unsupported (returns an empty frame); SpO2 and Stress arrive via a combined `5F` record. Workouts use `66` (count) / `67` (records, calories in cal ÷ 1000, duration in seconds) and `6E` for live start/pause/resume/stop.
- **Photo Album Transfer**: Uses SiFli push type `3` (`CUSTOM`) with paired EZIP files `/music/photo/PNG_<id>.bin` (`410×502`) and `/music/photo/PRE_<id>.bin` (`136×167`), IDs `1..50` (`41/08` list IDs, `41/04` free space in KB, `63/06` delete by ID, `63/05` delete all).
- **Passcode & Hardware Controls**: Passcode lock uses command `12` (with older `10`/`11` fallback, 4-digit PIN). Physical button shortcuts for Down Click/Double-Click/Long-Press and Mid/Up Double-Click are configurable on the watch under *Settings → Button shortcuts*; Mid single-click is hardcoded in `hcpu` (`button_keypad_back_home`).
- **DFU Security**: `hcpu` strings confirm RSA-2048 (`rsaEncryption`, `rsa.N`, `rsa.E`) + `SHA256` (`id-sha256`) signature verification on AES-CTR encrypted `ctrl_packet.bin` — full custom C firmware cannot be flashed safely over BLE.
