# Tasks

## 1. Engine & Foreground Tracking Support

- [x] 1.1 Update `JmgoBridge.pollForegroundPackage` to check both package and class names (`UsageEvents.Event.getClassName()`) so `com.jmgo.n3control.QuickPanelActivity` and `com.jmgo.n3control.CalibrationActivity` are treated as transient overlays without hiding full-screen `MainActivity`, and add a `modeIdToPreset(int mode)` helper; verify `./build.sh` compiles cleanly.
- [x] 1.2 Add synchronized quick-panel control helpers to `ControlEngine` (`setQuickBrightnessLevel`, `clearQuickBrightnessPreview`, `pinQuickBrightnessToCurve`, `setQuickPicturePreset`, `setQuickLowLatencyMode`, and `setAutoBrightnessEnabled`) that apply hardware changes immediately, respect active PlayStation brightness offsets and profile settings, and never touch `AudioFocus` or media keys; verify `./build.sh` compiles cleanly and `README.md` documents the new quick-panel capability.

## 2. Manifest, Translucent Theme & Native `QuickPanelActivity` UI

- [x] 2.1 Add a right-docked translucent theme (`Theme.QuickPanel` inheriting `@android:style/Theme.DeviceDefault.Translucent.NoTitleBar` with dim background and no window title) in `res/values/styles.xml`, register exported `.QuickPanelActivity` (`singleInstance`, `excludeFromRecents="true"`, `taskAffinity=""`, custom `OPEN_QUICK_PANEL` intent-filter, no launcher category) in `AndroidManifest.xml`, and bump `versionCode` / `versionName`; verify with `aapt2 dump badging build/JMGO-N3-Control.apk` (after build) that only `MainActivity` exposes `LEANBACK_LAUNCHER` while `QuickPanelActivity` is exported.
- [x] 2.2 Implement `src/com/jmgo/n3control/QuickPanelActivity.java` with a programmatic `360dp` right-aligned (`Gravity.END`) dark card layout, high-contrast `#38BDF8` D-pad focus rings, `DPAD_LEFT` / `DPAD_RIGHT` stepping on Brightness (`1..10`) and Picture Preset rows, pin-to-curve button, Auto-Brightness and Low Latency (`Off` / `14 ms`) toggles, `"Все настройки дашборда ->"` handoff to `MainActivity`, `onNewIntent` toggle-close, 1-second live telemetry refresh, and `onStop` preview cleanup; verify `./build.sh` produces a signed `build/JMGO-N3-Control.apk` with zero errors.

## 3. End-to-End Verification

- [x] 3.1 Verify non-disruptive live deployment and behavior on the projector (checking `mWakefulness` and `mCurrentFocus` first): install via `adb install -r build/JMGO-N3-Control.apk`, confirm `cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER` lists only `MainActivity`, verify launching `com.jmgo.n3control/.QuickPanelActivity` opens the right-side panel, D-pad/Back/repeat-launch toggle work, and PlayStation simulation (`POST /api/simulate {"mode":"ps5"}`) retains `Low Latency = 1` and active HDMI profile while `QuickPanelActivity` is open, then restore simulation to `"auto"`.
