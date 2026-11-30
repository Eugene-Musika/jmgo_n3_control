---
name: jmgo-n3-hardware-adb
description: "Use when working on JMGO N3 4K (K970AN / lonavla) Binder AIDL calls, GLS6152C light sensor, DLP laser brightness, SDR/HDR10 picture modes, Low Latency, PlayStation HDMI detection, sleep/CEC/Doze settings, or building and deploying JMGO N3 Control via ADB."
---

# JMGO N3 4K (`K970AN` / `lonavla`) Hardware, Binder & ADB Reference

Use this verified hardware and firmware reference instead of pulling or reverse-engineering system APKs (`hippo.apk`, `jmgo_settings.apk`, `JmGOAutoBrightness.apk`) from scratch.

## 1. Device Profile

- **Model**: JMGO N3 4K (`ro.product.model=K970AN`, board `lonavla`, `hw=16`, `dlpModel=20`, SoC MediaTek T31 / MT9629, 1.78 GB RAM).
- **OS**: Google TV / Android 14 (`JMGO/Y4/lonavla:14/UKNV.260415.001/15213046:user/release-keys`, non-root `user` build).
- **Display Viewport**: `1920×1080` physical UI layer at `320 dpi` → `960×540 dp` CSS viewport in `WebView`.
- **ADB Connection**: Wireless debugging over LAN (default IP `192.168.50.172`, mDNS TLS auto-connect `adb-K970EO38259P00378-*._adb-tls-connect._tcp`).

---

## 2. Verified Bound Services & AIDL Transaction Codes

> **SELinux Rule**: `ServiceManager.getService("jmgomiddle-01")` and `ServiceManager.getService("autobrightness.server")` fail from `untrusted_app` with `avc: denied { find } tclass=service_manager`. Always bind via `Context.bindService` to the exported wrapper services below.

### A. Ambient Light Sensor (`GLS6152C`)
- **Component**: `com.jmgo.autobrightness/com.jmgo.autobrightness.core.AutoBrightnessService` (action `com.jmgo.autobrightness.core.service`)
- **Descriptor**: `com.jmgo.autobrightnessaidl.IAutoBrightnessInterface`
- **Transaction**: `transact(3, data, reply, 0)` → `reply.readException(); float lux = reply.readFloat();`
- **Hardware Characteristics**:
  - Located on the **front bezel** next to the projection lens and `VL53L5` 940 nm ToF laser (`com.jmgo.autokeystone.tof.TofRealTimeKeystone` running at 50 Hz) — **not** on the top plate.
  - Putting a hand right in front of or overhanging the front bezel reflects lens scatter + 940 nm IR into the silicon photodiode, spiking readings to `40–77 lx` (data is **not** inverted).
  - Quantization step behind tinted cover glass: **`1 LSB ≈ 6.02 lx`** (`0.00`, `5.48`, `11.51`, `17.53`, …, `150.1`, `156.1 lx`).
  - Why stock JMGO Auto-Brightness was broken: stock `JmGOAutoBrightness` multiplies target lux by `(throwDistanceCm / 160)^2` (`(295/160)^2 = 3.4×`), pinning brightness to `10/10` even at `5.5 lx`.
  - Disable stock auto-brightness whenever custom auto-brightness is active by setting `Settings.Global` `"auto_brightness"` = `0` and all 8 `key_picture_mode_*_auto_backlight` keys = `0` (`WRITE_SECURE_SETTINGS`).

### B. JMGO Middleware Hub (`IJmGOSystemService`)
- **Component**: `com.jmgo.hippo/com.jmgo.middleware.service.LocalService` (action `action.jmgo.middleware.service`)
- **Descriptor**: `com.jmgo.middleware.service.IJmGOSystemService`
- **Sub-service transactions** (`reply.readStrongBinder()`):
  - `tx 1` → `com.jmgo.middleware.tv.IJmGOTvSettingService`
  - `tx 3` → `com.jmgo.middleware.tv.IJmGOTvInputSrcService` (`tx 1` = `getIptsRslt() -> String` HDMI timing info; note `lonavla` hippo v2 only implements `tx 1..6`)
  - `tx 5` → `com.jmgo.middleware.dlp.IJmGODlpManagerService`

### C. DLP Laser Manager (`IJmGODlpManagerService`)
- **Descriptor**: `com.jmgo.middleware.dlp.IJmGODlpManagerService`
- **Transactions**:
  - `tx 1` (`SET`): `writeInt(idx)`, `writeInt(val)` → `readInt()`
  - `tx 2` (`GET`): `writeInt(idx)` → `readInt()`
  - `tx 5` (`SET_ARRAY`): `writeInt(idx)`, `writeIntArray(values)` → `readInt()`
  - `tx 6` (`GET_ARRAY`): `writeInt(idx)` → `createIntArray()`
- **Key indices**:
  - `0x200` (`IDX_BRIGHTNESS`): `0..100` mapped to discrete D65-calibrated levels `1..10` via `pct = round((level - 1) * 100f / 9f)`.
  - `0x64` (`IDX_BRIGHTNESS_MODE`): `14` (or `-1`) = Normal calibrated mode, `15` = Brightness Boost / Overlap (`R1023 G1023 B1023`, green tint + hardcoded 100% minimum fan speed in `FAN_PID_CONTROL_CONFIG`), `22` = Factory white screen. Never set mode `15`; cap normal brightness at `10/10` (`R1023 G890 B880`, whisper-quiet fan).
  - `0x6d` (`IDX_BRIGHTNESS_RGB`): `[R, G, B, C]` DAC values (`5/10`=`R590 G540 B560`, `7/10`=`R742 G676 B686`, `9/10`=`R891 G821 B815`, `10/10`=`R1023 G890 B880`).
  - `0xa8` (`IDX_TRAPEZOID_COORD`): `int[8]` 4-corner trapezoid coordinates (`FocusKeystonePolicy.getTrapezoidCorrection` / `setTrapezoidCorrectionExt`, flat default `[0, 0, 3840, 0, 0, 2160, 3840, 2160]`).
  - `0xf9` (`IDX_ZOOM_AND_MOVE`): `int[6]` digital zoom & shift (`ZoomAndMovePolicy.loadZoomAndMoveDate` / `setZoomAndMoveDate`, default `[100, 0, 0, *, 0, 0]`; always apply `0xa8` trapezoid before `0xf9` zoom).
- **Normalized Lumen Output Curve (`configs-K970AN-hw-16.xml`, levels `1..10`)**:
  `{ 0.307, 0.387, 0.461, 0.532, 0.620, 0.687, 0.770, 0.841, 0.920, 1.000 }`

### D. TV Picture & Latency Service (`IJmGOTvSettingService`)
- **Descriptor**: `com.jmgo.middleware.tv.IJmGOTvSettingService`
- **Transactions**:
  - `tx 1` (`set`): `writeInt(funcId)`, `writeInt(arg0)`, `writeInt(arg1)` → `readInt()`
  - `tx 2` (`get`): `writeInt(funcId)`, `writeInt(defaultVal)` → `readInt()`
- **Function IDs**:
  - **Low Latency (Game Mode)**:
    - Read: `get(0x40f, -1)`
    - Write: `set(0x27, mode, 0)` where `0` = Off, **`1` = Low Latency (~14 ms, preserves keystone correction!)**, `2` = Ultra-low Latency (stock `LowLatencyControl` wipes `0xa8` trapezoid & `0xf9` zoom without saving them; when exiting `2` → `1`/`0`, re-apply saved `0xa8` then `0xf9` both at `~650 ms` and `~2400 ms` after `DlpDisplayPolicy` finishes its `~1.8 s` hardware bypass reset).
  - **Input Source**:
    - Read: `get(0x3ea, 0)` → `0` = Google TV internal, `1` = HDMI 1, `4` = HDMI 2 (eARC / PS5).
    - Combine with `UsageStatsManager` foreground package/class detection (`com.google.android.tv.inputplayer` or `com.mediatek.tvinput` = active HDMI player; ignore transient overlays `com.android.tv.settings`, `com.android.systemui`, `com.jmgo.*`, `dev.vodik7.tvquickactions*`, and overlay classes `QuickPanelActivity` / `CalibrationActivity` in `com.jmgo.n3control`).
  - **Picture Mode (`K970AN` SDR vs HDR10 IDs)**:
    - Read via `Settings.Global.getInt(cr, "picture_mode", -1)` (fallback `get(0x3f6, -1)`).
    - Write **both** `Settings.Global.putInt(cr, "picture_mode", id)` and `set(0x0e, id, 1)`:

| Preset (`psPicturePreset`) | UI Label (RU / EN) | SDR ID | HDR10 ID |
| --- | --- | --- | --- |
| `dynamic` | Динамический / Dynamic | `0` | `22` |
| `vivid` | Яркий / Vivid | `3` | `16` |
| `standard` | Стандартный / Standard | `7` | `17` |
| `movie` | Кино / Movie | `9` | `19` |
| `soft` | Мягкий / Soft | `11` | `18` |
| `office` | Офис / Office | `2` | `21` |
| *(User)* | Пользовательский / User | `10` | `20` |

---

## 3. Build, Install & Non-Disruptive ADB Workflow

### Build & Upgrade (Preserving User Settings)
```bash
./build.sh
adb install -r build/JMGO-N3-Control.apk
# ControlService is exported="false"; wake via BootReceiver:
adb shell am broadcast -a com.jmgo.action.STR_SCREEN_ON -n com.jmgo.n3control/.BootReceiver
```

### One-Time Permissions (Only Needed After Fresh Install, Preserved Across `install -r`)
```bash
adb shell pm grant com.jmgo.n3control android.permission.WRITE_SECURE_SETTINGS
adb shell appops set com.jmgo.n3control GET_USAGE_STATS allow
adb shell dumpsys deviceidle whitelist +com.jmgo.n3control
```

### Live HTTP API (`:8788`)
- For HTTP tests, allocate a temporary host port with `adb -s <serial> forward tcp:0 tcp:8788`. Before requests that change state, use `adb forward --list` to confirm that the allocated port still maps to the expected serial and `tcp:8788`. If it does not, stop. Remove only the test's own verified mapping with `adb -s <serial> forward --remove tcp:<port>` when finished.
- `GET /api/status` — Live sensor, brightness, ramping state, active source, picture mode, rollback state, config, and event log.
- `POST /api/config` — Partial or full JSON config patch (saves to `SharedPreferences` and hot-rebinds `:8788` if `lanAccessEnabled` changed).
- `POST /api/recalculate-curve` — `{"desiredLevel": 6}` (optional `"lux": 11.5`): pins manual checkpoint and recalculates all `manual: false` checkpoints.
- `POST /api/calibrate` / `POST /api/calibrate-cancel` — Starts/cancels 5-stage full-screen shade/RGB/white reflection calibration (`CalibrationActivity`).
- `POST /api/simulate` — `{"mode": "ps5" | "gtv" | "auto"}` for testing profile switching & rollback without turning on the console.
- Note: If `lanAccessEnabled` is `false`, port `8788` binds only to `127.0.0.1:8788` inside the projector (test via `adb shell` loopback, not external LAN IP).

### Projector Sleep & Bluetooth Remote Settings Configured on Device
- Google TV Energy Mode set in UI to **«Оптимизированное потребление» (`moderate_energy_use`)** (prevents STR deep-sleep lockups and `WIFI_POWER_RESET_GPIO` Bluetooth wake drops).
- Applied via ADB:
  - `adb shell cmd hdmi_control cec_setting set power_state_change_on_active_source_lost none`
  - `adb shell dumpsys deviceidle whitelist +com.android.bluetooth`
  - `adb shell dumpsys deviceidle whitelist +com.jmgo.hippo`
- **Warning**: Do **not** set `settings put secure screensaver_activate_on_sleep 0` on AC-powered Android TV — it disables the 10-minute screensaver and causes early sleep instead.
