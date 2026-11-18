# JMGO N3 Control — Project Instructions

`JMGO N3 Control` (`com.jmgo.n3control`) is a lightweight, zero-Gradle, non-root Android TV / Google TV foreground service and dashboard for the **JMGO N3 4K** projector (`K970AN`, board `lonavla`, MediaTek MT9629, Android 14).

## Architecture Overview

- `AndroidManifest.xml` — Package `com.jmgo.n3control` (`minSdkVersion=28`, `targetSdkVersion=28`), Leanback TV launcher `MainActivity`, full-screen test-pattern `CalibrationActivity`, non-exported `ControlService`, and `BootReceiver` (`BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, `com.jmgo.action.STR_SCREEN_ON`).
- `src/com/jmgo/n3control/JmgoBridge.java` — Bound-service Binder client talking to `com.jmgo.hippo` (`LocalService`) and `com.jmgo.autobrightness` (`AutoBrightnessService`), `Settings.Global` picture mode controller, and `UsageStatsManager` HDMI foreground detector.
- `src/com/jmgo/n3control/ConfigStore.java` — `SharedPreferences` (`n3_control_prefs`) persistence for checkpoints (`manual` vs `auto`), curve recalculation in perceptual log-lux space, smoothing/hysteresis/ramp settings, LAN toggle, and PlayStation ↔ Google TV rollback state.
- `src/com/jmgo/n3control/ControlEngine.java` — 2-second control daemon: `GLS6152C` ambient lux reading, screen self-reflection subtraction, spike-rejected trimmed-mean smoothing, hysteresis curve evaluation, gradual `1/10`-per-step brightness ramping, multi-shade/RGB/white reflection calibration, and PlayStation HDMI profile switching.
- `src/com/jmgo/n3control/WebServer.java` — Embedded HTTP server on port `8788` (`0.0.0.0:8788` when `lanAccessEnabled=true`, hot-rebound to `127.0.0.1:8788` when `false`).
- `assets/index.html` — TV-remote D-pad optimized dashboard rendered both inside `MainActivity`'s `WebView` (`http://127.0.0.1:8788/`) and optionally in LAN browsers.
- `tools/GenerateIcons.java` & `build.sh` — Pure OpenJDK 21 + Android SDK CLI build (`aapt2`, `javac`, `d8`, `zipalign`, `apksigner`).

## Non-Negotiable Project Invariants

1. **Preserve package ID & signing keystore**:
   - Keep `package="com.jmgo.n3control"`. The `com.jmgo.*` prefix prevents JMGO's system daemon (`com.jmgo.hippo`) from force-stopping the service in background or across STR sleep.
   - Sign builds with the existing local `release.jks` (gitignored; never commit `*.jks` or `*.keystore`) so `adb install -r` updates in place without wiping user `SharedPreferences` or revoking `WRITE_SECURE_SETTINGS` / `GET_USAGE_STATS`.
2. **Respect Android 14 SELinux (`untrusted_app`)**:
   - Never call `ServiceManager.getService(...)` or read `/sys/class/jmgo_*` / `vendor.jmgo.*` properties directly — SELinux blocks them (`avc: denied`). Always bind via `Context.bindService(...)` to exported JMGO services (`JmgoBridge.ensureBound`).
3. **Zero Gradle / Zero external dependencies**:
   - Keep Java sources compatible with `javac --release 11` against `android.jar` (`platforms/android-35`, `--min-api 28`). Build exclusively via `./build.sh` and bump `versionCode` / `versionName` in `AndroidManifest.xml` when shipping APK updates.
4. **Non-disruptive live ADB testing**:
   - Before interacting with a connected projector over ADB, check `adb shell dumpsys power | grep mWakefulness=` and `adb shell dumpsys window | grep mCurrentFocus` so you never wake a sleeping projector, interrupt active video/gaming, or leave test configuration changes behind.
