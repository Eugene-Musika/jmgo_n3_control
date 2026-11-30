# JMGO N3 Control (`com.jmgo.n3control`)

Companion Android TV / Google TV service & dashboard for **JMGO N3 4K (`K970AN` / `lonavla`)**:
- **Smart Auto-Brightness** via built-in `GLS6152C` ambient light sensor with separate **Automatic (`⟳ Авто`)** and **Manual (`📌 Ручная`)** checkpoints, 1-click room-light curve recalibration, anti-quantization (`~6 lx` LSB) trimmed-mean smoothing, full-screen multi-shade/RGB/white self-reflection calibration, and gradual **`1/10`-per-step** brightness ramping.
- **PlayStation (HDMI) Auto-Profile** (`+N` brightness offset capped at `10/10`, automatic SDR/HDR10 `Dynamic` picture mode, `Low Latency` mode, and full rollback when returning to Google TV).
- **TV Remote D-Pad UI & Optional LAN Web Dashboard** (`:8788`, switchable between LAN `0.0.0.0:8788` and TV-only loopback `127.0.0.1:8788`).
- **Translucent Right-Side Quick Panel (`com.jmgo.n3control/.QuickPanelActivity`)** — instant native D-pad side-sheet for `tvQuickActions` (no extra launcher icon, zero extra permissions, non-disruptive over PlayStation HDMI) with live lux/source telemetry, Auto-Brightness toggle, `1..10` laser brightness stepping + 1-click room-light curve pin, SDR/HDR10 Picture Preset selector, `14 ms` Low Latency toggle, and full dashboard handoff.

## Build & Install

```bash
./build.sh
adb install -r build/JMGO-N3-Control.apk
adb shell pm grant com.jmgo.n3control android.permission.WRITE_SECURE_SETTINGS
adb shell appops set com.jmgo.n3control GET_USAGE_STATS allow
adb shell dumpsys deviceidle whitelist +com.jmgo.n3control
adb shell am broadcast -a com.jmgo.action.STR_SCREEN_ON -n com.jmgo.n3control/.BootReceiver
```
