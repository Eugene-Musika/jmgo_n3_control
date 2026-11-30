# JMGO N3 Control (`com.jmgo.n3control`)

Companion Android TV / Google TV service & dashboard for **JMGO N3 4K (`K970AN` / `lonavla`)**:

It manages ambient-light-based brightness and provides TV-friendly controls for picture settings, gaming latency, and automatic PlayStation HDMI profiles.

- **Smart Auto-Brightness** via built-in `GLS6152C` ambient light sensor with separate **Automatic (`⟳ Auto`)** and **Manual (`📌 Manual`)** checkpoints, 1-click room-light curve recalibration, anti-quantization (`~6 lx` LSB) trimmed-mean smoothing, full-screen multi-shade/RGB/white self-reflection calibration, and gradual **`1/10`-per-step** brightness ramping.
- **PlayStation (HDMI) Auto-Profile** (`+N` brightness offset capped at `10/10`, automatic SDR/HDR10 `Dynamic` picture mode, `Low Latency` mode, and full rollback when returning to Google TV).
- **TV Remote D-Pad UI & Optional LAN Web Dashboard** (`:8788`, switchable between LAN `0.0.0.0:8788` and TV-only loopback `127.0.0.1:8788`).
- **Translucent Right-Side Quick Panel (`com.jmgo.n3control/.QuickPanelActivity`)** — narrow (`280dp`) JMGO-styled native D-pad side-sheet for `tvQuickActions` (no extra launcher icon, zero extra permissions, non-disruptive over PlayStation HDMI) with live clock + lux/source telemetry, Auto-Brightness switch, `1..10` laser brightness slider + 1-click room-light curve pin, SDR/HDR10 Picture Preset selector, 3-mode Low Latency selector (`Off` / `Low` / `Ultra-low` with automatic 4-corner keystone & digital zoom save/restore when leaving `Ultra-low`), and full dashboard handoff.

## Screenshots

Captured at 1920×1080 with the app temporarily set to English:

| Main dashboard | Quick panel |
| --- | --- |
| ![Main dashboard in English](assets/screenshots/main-dashboard-en.png) | ![Quick panel in English](assets/screenshots/quick-panel-en.png) |

## Build & Install

```bash
./build.sh
adb install -r build/JMGO-N3-Control.apk
adb shell pm grant com.jmgo.n3control android.permission.WRITE_SECURE_SETTINGS
adb shell appops set com.jmgo.n3control GET_USAGE_STATS allow
adb shell dumpsys deviceidle whitelist +com.jmgo.n3control
adb shell am broadcast -a com.jmgo.action.STR_SCREEN_ON -n com.jmgo.n3control/.BootReceiver
```

## Publishing a release

Bump `versionCode` / `versionName` in `AndroidManifest.xml`, commit, then run:

```bash
./publish.sh            # extra flags go to `gh release create`, e.g. --draft or --notes-file NOTES.md
```

It requires a clean working tree, the existing `release.jks`, and a `gh` login for `Eugene-Musika` (override with `GH_USER=...`); the
script uses that account's token via `GH_TOKEN`, regardless of the active `gh` account. It builds and verifies
`build/JMGO-N3-Control-v<versionName>.apk`, pushes `HEAD` and the `v<versionName>` tag, and creates the GitHub
release with the APK attached (auto-generated notes unless you pass your own).

## Language

The dashboard, quick panel, calibration and service notification support English,
Russian, Simplified Chinese, Spanish, German and French. The default **Auto**
setting follows the projector's Android language and falls back to English if
it is unsupported. Choose **Language** in the dashboard to override it. The
choice is saved on the projector and shared by the TV and LAN browsers. The
dashboard and service notification update without a restart; the quick panel
and calibration use the new language the next time they open.

### Adding a language

1. Copy `res/values/strings.xml` into an Android `res/values-<locale>/` directory
   and `assets/i18n/en.json` to `assets/i18n/<tag>.json`. Translate the values
   without changing the keys, placeholders or app name.
2. Register the tag in `LocaleHelper.isSupported` and its Android locale mapping
   if needed. Add the language's native name to `NATIVE_LANGUAGE_NAMES` in
   `assets/index.html`.
3. Run `java tools/CheckI18n.java` from the repository root to verify keys and
   placeholders against each English catalog, then run `./build.sh`.

## HTTP API changes in 1.3.2

- `POST /api/config` accepts a partial update such as `{"language":"fr"}` and
  returns the saved setting in `config.language`. Valid values are `auto`,
  `en`, `ru`, `zh-Hans`, `es`, `de` and `fr`. Unknown values are reset to `auto`.
- `GET /api/status` includes `config.language` and `systemLanguage`, the
  projector's Android language resolved to a supported tag or `en`.
- `logs` entries are `{t,k,a}`: time (`HH:mm:ss`), message key and arguments.
  Translate the keys with the `GET /i18n/<tag>.json` catalogs.
- `calibrationStage` replaces `calibrationStep`: `0` is idle, `1`–`5` are
  active stages. `calibrationColor` still reports the current color.
- `pictureModePreset` replaces `pictureModeLabelRu` and `pictureModeLabelEn`;
  `rollback.gtvSdrPicturePreset` replaces `rollback.gtvSdrLabelRu` and
  `rollback.gtvSdrLabelEn`. The numeric mode IDs are unchanged.
