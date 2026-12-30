# Meridian

**Zero-bloat, offline-first Android companion app, reverse-engineered BLE protocol spec, and mechanical QuickJS watchface toolkit for the Cellairis ULTIMA PRO (`KW333_MI` / SiFli `SF32LB551`).**

Meridian completely replaces the proprietary vendor companion app (`com.huawo.hawofit`) with a clean Material 3 Android app — **no accounts, no cloud sync, no telemetry, no Tencent Bugly, no ads**.

> **[Download the latest APK & standalone watchface `.zip` packs from Releases →](https://github.com/aymaanc/meridian/releases)**

---

## Mechanical Watchface Collection

Standalone `.zip` packages (with matching lume-in-the-dark Always-On Display companions) installable directly from **Meridian → Watchface Studio → Pick `.zip` file** — no APK rebuild or ADB required.

| Tank Classique | Monaco Chrono | Nautilus Steel | Speedy Moon | RM Skeleton Red |
| :---: | :---: | :---: | :---: | :---: |
| ![Tank Classique](docs/previews/JW_Tank_preview.png) | ![Monaco Chrono](docs/previews/JW_Monaco_preview.png) | ![Nautilus Steel](docs/previews/JW_Nautilus_preview.png) | ![Speedy Moon](docs/previews/JW_Speedy_preview.png) | ![RM Skeleton Red](docs/previews/JW_RMSkel_preview.png) |
| `JW_Tank.zip` | `JW_Monaco.zip` | `JW_Nautilus.zip` | `JW_Speedy.zip` | `JW_RMSkel.zip` |

### Matching Lume-in-the-Dark Always-On Displays (`qjs_aod`)
![All 5 AOD Previews](docs/previews/aod_all_preview.png)

*(96.2%–97.3% true `#000000` AMOLED pixels off via palette-PNG EZIP encoding, with no second hand so the watch sleeps cleanly.)*

---

## Companion App Features

### Today Dashboard
- **Hero Watch Card**: Live connection pulse indicator, battery bezel arc, estimated days remaining from local battery history, firmware version, and one-tap **Sync**, **Find**, and **Faces** shortcuts.
- **Customizable 2-Column Bento Grid**: Reorderable and hideable cards for Steps (with goal ring), Heart Rate (with sparkline), Sleep stages, SpO2, and Battery history.

### Notifications & Smart Controls
- **Independent Master Toggles**: Separate switches for **Notifications** and **Calls** (so you can silence app pings without missing calls).
- **Per-App Rule Engine**: Searchable app list with allow/mute keyword chips, quiet hours, "only when screen is off", and alert cooldown intervals.
- **On-Device Delivery Log**: Records every notification (`SENT` / `BLOCKED` / `FAILED`) with the exact reason — never wonder *"why didn't it buzz?"*.
- **256-App Watch Filter Sync (`0x9E`)**: Automatically enables all watch-side social switches so Meridian's phone-side rules are the single source of truth.
- **Quick Replies & Media Controls**: Reorderable canned replies (`RemoteInput`), active `MediaSession` metadata & transport controls, and Do Not Disturb sync (`Off` / `Phone → Watch` / `Two-way`).

### Device & 1:1 Watch Parity
- **Watchface Studio**: Real on-device SiFli EZIP (`cf=1`/`cf=2`) + `cf=5` preview decoder with an **Active | AOD** preview toggle, 2-column tap-to-switch installed grid, CRC-32/MPEG-2 preflight validation, and standalone `.zip` installer (zero watchfaces bundled in the APK).
- **Watch Apps & Features**: All 31 hardware feature switches grouped by category, plus one-tap **Hide / Disable Unused** to stop background polling and extend battery life.
- **Display & Preferences**: Brightness, Screen Timeout, Watch Language picker, 4-digit Passcode Lock, 12h/24h, km/mi, °C/°F, Heart Rate Alert, User Profile & Step Goal, Detailed Sedentary & Drink Water Reminder Schedules, and System Reboot / Factory Reset.
- **Alarms, Contacts & Weather**: Up to 10 watch alarms (`EditAlarm` + Load from Watch + one-tap Import next phone alarm + auto-sync), Favorite & SOS Contacts (`SetContacts2` + searchable multi-select phone import + auto-sync), and opt-in offline-searchable 69-city **Open-Meteo** weather sync (zero personal data).
- **Watch Photo Album**: On-device EZIP photo encoder (`PNG_<id>.bin` + `PRE_<id>.bin`) with free space readout, live upload progress, and delete.
- **Workouts & Connected GPS**: Live phone GPS route tracker with drift-filtered Haversine distance, pace, pause/resume segments, watch workout sync (`66`/`67`/`6E`), custom workout logging, and **GPX 1.1** export.
- **Local-First Data**: Room DB + **Health Connect** (deterministic IDs, gap-preserving) + one-tap **CSV / JSON** export via Android Storage Access Framework (zero storage permissions).

---

## Documentation & Research

All reverse-engineering notes, protocol specs, and agent-ready development guides are included in `docs/`:

- [**Research & Development Log**](docs/RESEARCH_LOG.md) — Hardware baseline (`SF32LB551`, CO5300 AMOLED, CHSC6x touch, SPI NAND), Secure Boot / RSA-2048 DFU analysis, QuickJS sandbox discovery, and live hardware findings.
- [**BLE & SiFli Protocol Specification**](docs/PROTOCOL_SPEC.md) — Byte-level `0x6F ... 0x8F` frame layouts, multi-packet reassembly, and SiFli `sifli_sd` file-push protocol.
- [**Watch App Development Guide**](docs/WATCH_APP_DEV_GUIDE.md) — Complete SOP for building custom QuickJS + LVGL watchfaces (`qjs_wf`), AODs (`qjs_aod`), and standalone dynamic apps (`qjs_app`).
- [**Mechanical Watchface Design Guide**](docs/WATCHFACE_DESIGN_GUIDE.md) — End-to-end guide to rendering 4× supersampled watchfaces, EZIP encoding (`cf=1`/`cf=2`/`cf=5`), palette-PNG AODs, and standalone `.zip` packaging.
- [**QuickJS LVGL API IDs**](docs/QJS_API_IDS.md) — Extracted `lv.app_db_get_val_*` data IDs and rotating crown (`encoder`) bindings.

---

## Repository Structure

```text
meridian/
├── docs/                  # Research log, protocol spec, dev & watchface guides, previews
├── meridian-android/      # Kotlin + Jetpack Compose + Material 3 Android companion app
├── watch-ui/              # Python QuickJS packer, mechanical face & AOD generators
└── tools/                 # Protocol extraction script & JSON spec
```

---

## Building from Source

### Requirements
- JDK 17 or 21
- Android SDK Platform 35 & Build-Tools 35.0.0 (`minSdk = 29`, `targetSdk = 35`)
- Python 3.10+ with `Pillow` & `numpy` (optional, for regenerating watchface `.zip` packages)

### Build & Run Tests
```bash
cd meridian-android
./gradlew testDebugUnitTest assembleDebug
```
The compiled APK is output to `meridian-android/app/build/outputs/apk/debug/app-debug.apk` (132 JVM unit tests covering BLE protocol framing, SiFli push, EZIP image decoding, notification rules, GPX/CSV/JSON export, and list sync).

> **Note on `libezip.so`**: `meridian-android/app/src/main/jniLibs/arm64-v8a/libezip.so` is used strictly for on-device SiFli EZIP photo-album encoding on arm64 Android devices.

---

## Disclaimer

This project is an independent, community-built open-source interoperability effort for personally owned hardware. It is not affiliated with or endorsed by Cellairis, Huawo, or SiFli. All custom watchface and app features operate strictly within the unsigned `/dyn/dynamic_app/` QuickJS sandbox and never modify signed firmware partitions.

## License

[MIT](LICENSE)
