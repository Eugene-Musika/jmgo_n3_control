# Proposal

## Why

Adjusting laser brightness, pinning a room-light curve checkpoint, or switching picture/latency modes currently requires leaving active video playback or PlayStation HDMI input to open the full-screen `WebView` dashboard (`MainActivity`), which takes extra memory and interrupts viewing. Google TV's built-in Quick Settings panel (`LauncherX` `DashboardHandler`) ignores third-party `TileService` plugins on non-root firmware, so `JMGO N3 Control` needs its own lightweight, native right-side translucent quick panel (`QuickPanelActivity`) that can be bound directly in `tvQuickActions` without adding a duplicate icon on the Google TV Home screen or disrupting HDMI audio/low-latency state.

## What Changes

- Add an exported, translucent right-aligned side-sheet activity (`com.jmgo.n3control.QuickPanelActivity`) built with zero-dependency native Android `View` controls (`~360dp` width, `Gravity.END`, no `WebView`, zero new permissions) for instant D-pad operation over any app, system screen, or HDMI input.
- Keep `MainActivity` as the sole `LEANBACK_LAUNCHER` icon on the Google TV Home screen while exposing `QuickPanelActivity` (without launcher categories) so button mappers such as `tvQuickActions Free` can trigger the side panel directly as an app activity, including toggle-close when invoked again while open.
- Provide live telemetry and immediate D-pad controls inside `QuickPanelActivity`:
  - Header with live effective/raw ambient lux, active input source (`Google TV` vs `HDMI / PlayStation`), and clock.
  - `Auto-Brightness` on/off toggle.
  - `1..10` laser brightness `[-]` / `[+]` stepper with one-click **"Pin for current light"** curve recalculation (`ConfigStore.recalculateCurveForRoomLight`, accounting for any active PlayStation brightness offset).
  - `Picture Mode` selector (automatically mapping presets across SDR and HDR10 mode IDs, updating `psPicturePreset` when PlayStation profile is active so the 2-second loop preserves the choice).
  - `Low Latency` toggle (`Off` vs `14 ms` keystone-safe game mode, synchronized with `psLowLatencyMode` when PlayStation profile is active).
  - Footer button to open the full `MainActivity` dashboard and dismiss the side panel.
- Update foreground package tracking in `JmgoBridge.pollForegroundPackage` to ignore `QuickPanelActivity` as a transient overlay component (without touching `AudioFocus` or media keys), ensuring PlayStation HDMI detection, audio passthrough, and `Low Latency` state remain uninterrupted while the side panel is open.

## Capabilities

### New Capabilities
- `quick-panel-sidebar`: Native translucent right-side D-pad quick settings panel (`QuickPanelActivity`), direct `ControlEngine` live actions, `tvQuickActions` activity entry point separation from `MainActivity`, and transient-overlay exclusion during PlayStation HDMI sessions.

### Modified Capabilities
<!-- None — no prior specs exist in openspec/specs/. -->

## Impact

- `AndroidManifest.xml` — Register exported `.QuickPanelActivity` (`singleInstance` / translucent NoTitleBar theme, `excludeFromRecents="true"`, no `LAUNCHER` / `LEANBACK_LAUNCHER` category) and bump `versionCode` / `versionName` on release build.
- `src/com/jmgo/n3control/QuickPanelActivity.java` (new) — Programmatic native TV side-sheet UI, D-pad focus/Left-Right/Back handling, and 2-second live status refresh while visible.
- `src/com/jmgo/n3control/ControlEngine.java` — Helper methods for immediate manual/preview brightness stepping, picture preset switching, and low-latency toggling from native UI in the same process without race conditions against the 2-second control loop.
- `src/com/jmgo/n3control/JmgoBridge.java` — Component-level transient overlay check ignoring `com.jmgo.n3control.QuickPanelActivity` in `pollForegroundPackage` and helper lookup from raw `picture_mode` ID to preset key.
- `res/values/styles.xml` (new or inline resource) — Translucent side-sheet theme derived from `@android:style/Theme.DeviceDefault.Translucent.NoTitleBar`.
