# Design

## Context

See `proposal.md` for user motivation. On JMGO N3 4K (`K970AN`, Android 14 Google TV, `1.78 GB` RAM, `960x540dp` @ `320dpi`), the system Quick Settings sidebar belongs to `com.google.android.apps.tv.launcherx/.dashboard.DashboardHandler`, which ignores standard Android `TileService` (`QS_TILE`) registrations from `untrusted_app` packages and restricts dashboard slices to privileged `/system_ext/priv-app/jmgo_settings`.

Meanwhile, the device already runs `tvQuickActions Free` (`dev.vodik7.tvquickactions.free`), which can bind any remote button press (e.g., double/long press on Settings) to launch any exported `Activity` inside an installed APK. JMGO's own picture side-menu (`com.android.tv.settings/.partnercustomizer.picture.PictureActivity`) uses a right-docked translucent `Activity` (`Gravity.END`), which keeps `com.google.android.tv.inputplayer` visible (`onPause` without `onStop`) so live HDMI video and audio continue uninterrupted.

## Goals / Non-Goals

**Goals:**
- Sub-30 ms cold/warm open latency and near-zero memory overhead using programmatic native Android `View` widgets in the existing `com.jmgo.n3control` process (no `WebView` or external libraries).
- Zero new permissions in `AndroidManifest.xml` (no `SYSTEM_ALERT_WINDOW` / `appops` step required).
- Clean entry-point separation: `MainActivity` stays the only `LEANBACK_LAUNCHER` icon on Google TV Home, while `QuickPanelActivity` is directly selectable in `tvQuickActions Free`.
- Zero disruption to PlayStation HDMI gameplay: never request `AudioFocus`, never send `KEYCODE_MEDIA_PAUSE`, and never trigger a false HDMI -> Google TV rollback in `ControlEngine`.

**Non-Goals:**
- Injecting custom tiles into `LauncherX` `DashboardHandler` (blocked by Google TV platform privileges).
- Replacing `MainActivity` (`assets/index.html`) for multi-point curve table editing, event logs, or 5-stage full-screen reflection calibration.
- Pausing background OTT media apps via `AudioFocus` or media keys (explicitly excluded to guarantee zero impact on HDMI `PassthroughPlayerActivity` audio).

## Decisions

### 1. Translucent Side-Sheet `Activity` (Variant B) over `WindowManager` `TYPE_APPLICATION_OVERLAY` (Variant A)
- **Decision**: Implement `com.jmgo.n3control.QuickPanelActivity` using a translucent theme (`@android:style/Theme.DeviceDefault.Translucent.NoTitleBar` / `windowIsTranslucent=true`, `dimAmount=0.30f`), right-aligned (`Gravity.END | Gravity.CENTER_VERTICAL`), width `360dp`, margin `16dp`, rounded dark card background (`#EB0F172A` with subtle border `#3338BDF8`).
- **Rationale**:
  - Works over **every** screen on Android 14 (including protected `Settings` / `PermissionController` screens where `setHideOverlayWindows(true)` hides `TYPE_APPLICATION_OVERLAY`).
  - Requires **zero** `appops` setup.
  - Android natively manages D-pad key routing, `KEYCODE_BACK`, `Home` dismissal, and `STR_SCREEN_OFF` lifecycle.
  - Because `tvQuickActions Free` triggers an `Activity` anyway, a `WindowManager` trampoline `Activity` would still incur an `Activity` transition while adding manual focus/window-cleanup complexity.
- **Alternatives considered**:
  - *`WindowManager` `TYPE_APPLICATION_OVERLAY` (Variant A)*: Keeps OTT video players in `onResume()`, but requires `SYSTEM_ALERT_WINDOW` via ADB, manual key/sleep handling, and is hidden over system Settings screens.
  - *Separate companion plugin APK*: Unnecessary because `tvQuickActions Free` can target `com.jmgo.n3control/.QuickPanelActivity` directly when `exported="true"`.

### 2. Manifest Configuration & Toggle-Close Behavior
- **Decision**: Register `QuickPanelActivity` in `AndroidManifest.xml` with:
  - `android:exported="true"`
  - `android:launchMode="singleInstance"`
  - `android:excludeFromRecents="true"`
  - `android:taskAffinity=""`
  - Custom action intent-filter `com.jmgo.n3control.OPEN_QUICK_PANEL` (`DEFAULT` category), and **no** `LAUNCHER` or `LEANBACK_LAUNCHER` category.
  - Also remove `android.intent.category.LAUNCHER` from `MainActivity` or keep `MainActivity` as the sole launcher activity while `QuickPanelActivity` has no launcher category so Google TV Home shows only one app icon (`JMGO N3 Control`).
  - Track open state (`isResumed` / `onNewIntent`): if `QuickPanelActivity` receives `onNewIntent` while already visible (user presses the mapped `tvQuickActions` shortcut a second time), call `finish()` so the shortcut acts as a clean open/close toggle.

### 3. Component-Level Transient Overlay Exclusion in `JmgoBridge`
- **Decision**: Extend `JmgoBridge.pollForegroundPackage(Context)` to inspect both `ev.getPackageName()` and `ev.getClassName()`. Treat `com.jmgo.n3control.QuickPanelActivity` (and `CalibrationActivity` if ever checked) as a transient overlay component so `lastForegroundPkg` is **not** overwritten when `QuickPanelActivity` resumes over `com.google.android.tv.inputplayer`.
- **Rationale**: `MainActivity` is a full-screen Google TV app (entering it from Home means Google TV is genuinely in front), whereas `QuickPanelActivity` floats over whatever source is currently playing. Filtering by class name preserves exact PlayStation HDMI profile state (`Low Latency = 1`, `psBrightnessOffset`, HDR/SDR preset) while the side panel is open.

### 4. Synchronizing Quick Panel Controls with `ControlEngine`'s 2-Second Loop
```text
+-----------------------+       same process       +-------------------------+
|  QuickPanelActivity   | -----------------------> |      ControlEngine      |
|  (UI Handler @ 1s)    | <----------------------- |  (2s background loop)   |
+-----------------------+   status + direct calls  +-------------------------+
```
To prevent the 2-second `ControlEngine.tick()` loop from reverting quick-panel edits:
- **Brightness `[-]` / `[+]`**:
  - Add `ControlEngine.stepManualOrPreviewBrightness(int delta)` / `setQuickBrightnessLevel(int level)`:
    - Clamps target display level `L` to `1..10` and applies `bridge.setBrightnessLevel(L)` immediately for instant visual feedback on live video/gameplay.
    - When `autoBrightnessEnabled == false`: updates `rollback.gtvManualBrightness` (`rollback.active ? clamp(L - appliedOffset, 1, 10) : L`, persisted via `store.saveRollback`) so `tick()` keeps `L` steady.
    - When `autoBrightnessEnabled == true`: holds a temporary preview override (`quickPreviewLevel`, e.g., valid while `QuickPanelActivity` is open or for 15 seconds) so the user can visually test levels `1..10` on live content before clicking **"Закрепить X/10 для текущего света"**, which converts `L` back to base curve level `clamp(L - appliedOffset, 1, 10)` and invokes `recalculateCurveForCurrentLight(baseDesired, null)`.
- **Picture Mode `< Preset >`**:
  - Cycles through the 6 calibrated presets (`dynamic`, `vivid`, `standard`, `movie`, `soft`, `office`), resolving SDR vs HDR10 ID via `JmgoBridge.isHdrPictureMode(curPm)` + `JmgoBridge.presetToModeId(preset, isHdr)` and applying `bridge.setPictureMode(ctx, id)` immediately.
  - If `psActiveNow && cfg.psProfileEnabled`, also updates `cfg.psPicturePreset = preset` via `updateConfig` so `handleSourceProfile` does not overwrite it on the next 2-second tick.
- **Low Latency `[ ВЫКЛ ] / [ 14 мс ]`**:
  - Applies `bridge.setLowLatencyMode(mode)` (`0` or `1`) immediately.
  - If `psActiveNow && cfg.psProfileEnabled`, also updates `cfg.psLowLatencyMode = mode` via `updateConfig` so `handleSourceProfile` preserves it.

### 5. D-Pad Ergonomics Without `WebView`
- Every row uses programmatic `StateListDrawable` / focus listener matching the project's high-contrast focus ring (`#38BDF8` border/glow, dark slate fill).
- Composite rows (`Brightness [- / +]` and `Picture Preset [< / >]`) focus as single full-width pill rows where `KEYCODE_DPAD_LEFT` / `KEYCODE_DPAD_RIGHT` step values directly and `KEYCODE_DPAD_UP` / `KEYCODE_DPAD_DOWN` move cleanly between vertical rows — zero focus traps and single-hand eyes-free operation.

## Risks / Trade-offs

- **[Risk] Some Android TV video players pause playback in `onPause()` while a translucent `Activity` is focused** -> Mitigation: Accepted trade-off of pure Variant B; panel opens/closes in `<30 ms` with single `Back` press, and HDMI `PassthroughPlayerActivity` (PS5) continues live video and audio without pausing.
- **[Risk] Quick-panel brightness preview while Auto-Brightness is ON could linger if user exits with `Back` without pinning** -> Mitigation: Clear any unpinned preview override in `QuickPanelActivity.onStop()` (or after a short timeout) so Auto-Brightness resumes tracking the saved curve cleanly when the user dismisses the panel without pinning.
- **[Risk] Pure SDK CLI build (`aapt2` + `javac --release 11`, zero AndroidX)** -> Mitigation: Build the entire `QuickPanelActivity` view hierarchy programmatically with `android.widget.*` and `android.graphics.drawable.GradientDrawable` (same pattern as `CalibrationActivity`), keeping XML resource changes minimal (`styles.xml` + `AndroidManifest.xml`).

## Migration Plan

1. Build signed APK with `./build.sh` (using existing `release.jks`, bumping `versionCode` to `4` / `versionName` to `1.3.0`).
2. Upgrade in-place via `adb install -r build/JMGO-N3-Control.apk` — preserves all existing `SharedPreferences`, `WRITE_SECURE_SETTINGS`, and `GET_USAGE_STATS` grants with zero extra `appops` commands.
3. In `tvQuickActions Free` on the projector, bind the desired remote button action (e.g., double/long press Settings) -> **App Activity** -> `JMGO N3 Control` -> `com.jmgo.n3control.QuickPanelActivity`.
4. Rollback: reinstalling the previous APK or unbinding the shortcut in `tvQuickActions` leaves `ControlService` and `MainActivity` behavior unchanged.
