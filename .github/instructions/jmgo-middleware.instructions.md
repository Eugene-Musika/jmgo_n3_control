---
name: JMGO Middleware, Sensor Filtering & Control Loop
description: "Rules for Binder communication, GLS6152C sensor quantization handling, curve recalculation, brightness ramping, and LAN socket binding."
applyTo: "src/**/*.java"
---

# Java Control Engine & Middleware Guidelines

## 1. Binder & SELinux Constraints (`JmgoBridge.java`)

- Never call hidden `android.os.ServiceManager.getService(...)` or read `/sys/class/jmgo_*` directly; Android 14 SELinux denies `untrusted_app` access.
- Always obtain `IBinder` handles via `Context.bindService(..., Context.BIND_AUTO_CREATE)`:
  - `com.jmgo.hippo` / `com.jmgo.middleware.service.LocalService` (action `action.jmgo.middleware.service`) → `IJmGOSystemService`.
  - `com.jmgo.autobrightness` / `com.jmgo.autobrightness.core.AutoBrightnessService` (action `com.jmgo.autobrightness.core.service`) → `IAutoBrightnessInterface`.
- Reset cached sub-binders (`dlpBinder`, `tvSetBinder`, `tvSrcBinder`, `alsBinder`) on `RemoteException` / dead binder so the next 2-second tick transparently rebinds if `com.jmgo.hippo` restarts.

## 2. `GLS6152C` `~6.02 lx` Quantization & Hysteresis (`ControlEngine.java`)

- Behind JMGO N3 4K's smoked front bezel glass, 1 integer ADC count (`1 LSB`) of `GLS6152C` equals **`~6.02 lx`** (`0.00`, `5.48`, `11.51`, `17.53`, …, `150.1`, `156.1 lx`). At constant illuminance between two integer steps, raw readings alternate by `6.02 lx`.
- **Do NOT use a pure median filter** on `luxWindow`: a median jumps abruptly by the full `6.02 lx` step as soon as one sample flips the majority. Keep the **Spike-Rejected Trimmed Mean** (sort window; for `N >= 5`, drop 1 min and 1 max flash outlier and average the middle `N - 2` samples).
- **Apply `hysteresisLux` in BOTH `"step"` and `"linear"` modes**:
  - ✅ In `"linear"` mode, shift `lux` by `±hysteresisLux * 0.5` toward the previous state before testing `|shiftedCont - prevLevel| >= 0.65`.
  - ❌ Never leave `"linear"` mode without lux-domain hysteresis, or `6 lx` dithering will bounce brightness between adjacent levels.

## 3. Manual vs Automatic Checkpoints & Curve Recalculation (`ConfigStore.java`)

- Checkpoints carry `boolean manual`:
  - `manual == true` (`📌 Ручная`): user-created, manually edited, or pinned via room-light calibration. **Must never be overwritten** when recalculating the curve for another lighting condition (only merge/update if the new room-light anchor is within `±2.2 lx` of an existing point).
  - `manual == false` (`⟳ Авто`): recalculated smoothly in perceptual log-lux space `u(L) = ln(1 + L / 6.0)` across/around all `manual == true` anchors.
- Maintain backward-compatible `JSONObject` parsing (`optBoolean`, `optInt`, `optDouble` using `base` values as defaults) so partial `POST /api/config` patches and APK upgrades never clobber unrelated settings.

## 4. Gradual `1/10` Brightness Stepping & Self-Reflection Calibration

- JMGO N3 4K calibrates RGB laser white balance (`D65`) across 10 discrete hardware LUT steps (`1/10 … 10/10`, `LUMEN_CURVE`).
- On ambient light changes when `rampStepSeconds > 0`, change brightness by **at most `±1` step (`1/10`) every `rampStepSeconds` seconds** (`lastRampStepMs`). Apply `targetFinalLevel` in a single jump **only** when `sourceJustSwitched` (`Google TV ↔ PlayStation`, while HDMI video is already blanking for signal sync) or when `rampStepSeconds == 0`.
- Keep self-reflection calibration (`runCalibration`) running against full-screen blank shades/colors via `CalibrationActivity` (`#101010` @ `1/10`, then `#808080`, `#E05A2B`, `#1496C8`, `#FFFFFF` @ `10/10`), never against the dark `#0b1120` app UI.

## 5. LAN Web Access Toggle (`WebServer.java`)

- When `lanAccessEnabled == false`, `ServerSocket` must bind strictly to `127.0.0.1:8788` (closing port `8788` on Wi-Fi) **and** `handleClient` must reject non-loopback sockets with `403 Forbidden`, while keeping `http://127.0.0.1:8788` alive for `MainActivity`.
- Always flush the HTTP response before calling `rebindAsyncIfNeeded(...)` when toggling `lanAccessEnabled`.
