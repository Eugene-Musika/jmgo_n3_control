# Design

## Context

Dashboard, quick panel, calibration and status strings are mostly hardcoded in Russian across `assets/index.html`, `QuickPanelActivity`, `CalibrationActivity`, `ControlEngine` and `JmgoBridge`. The foreground service notification in `ControlService` has a hardcoded English status line. The web dashboard runs both in the `MainActivity` `WebView` and in LAN browsers, so it cannot read Android resources. The build is zero-Gradle (`aapt2` compiles `res/`, `assets/` are bundled verbatim), `javac --release 11`, no external dependencies. See proposal.md for motivation.

## Goals / Non-Goals

**Goals:**
- One language setting that drives the dashboard, quick panel, calibration overlay, and foreground service notification.
- Add a language later by adding one `values-xx/strings.xml` and one `i18n/xx.json`.
- Keep the backend free of localized prose.

**Non-Goals:**
- RTL languages (Arabic/Hebrew) and non-Latin-script font work beyond Simplified Chinese.
- Translating the app name `JMGO N3 Control` or hardware/standard terms (`HDR10`, `SDR`, `Low Latency`, `lx`, `PlayStation`, `HDMI`).
- Plural-rule engine; wording is chosen to avoid counts needing plurals.
- Localizing `README.md` and the ADB/log text emitted to `logcat`.

## Decisions

1. **Two string catalogs, one key set.** Native code uses `res/values*/strings.xml`; the web uses `assets/i18n/<lang>.json`. Keys are identical (`snake_case`) and English is the source. *Alternative:* one JSON read by both — rejected because native resources get free system-locale fallback and `aapt2` validation, and a hand-rolled JSON loader in Java adds code for no benefit. A build-step check (task 1.3) compares key sets to prevent drift.

2. **Language state lives in `ConfigStore`** as `language` = `"auto"` | `"en"|"ru"|"zh-Hans"|"es"|"de"|"fr"`, exposed through the existing `/api/config`. `/api/status` additionally returns `systemLanguage` (resolved to a supported tag or `en`). The dashboard resolves `auto` using that field, so the WebView and LAN browsers agree with the projector. *Alternative:* `navigator.language` in LAN browsers — rejected for consistency (one household language setting) and simplicity.

3. **Native locale override via context wrapper.** A small `LocaleHelper.wrap(Context)` applied in `attachBaseContext` of `QuickPanelActivity`, `CalibrationActivity` and `MainActivity` builds a `Configuration` with the chosen `Locale` (`zh-Hans` → `Locale.SIMPLIFIED_CHINESE`) via `createConfigurationContext`. Resources are read at activity creation, so a changed language takes effect the next time an activity opens; the dashboard needs no restart. *Alternative:* `AppCompat` per-app locales — unavailable (no dependencies).

4. **Structured events instead of prose.** `ControlEngine.logEvent(String key, Object... args)` stores `{t: "HH:mm:ss", k: key, a: [..]}` in the 40-entry ring; `/api/status` returns these objects and the dashboard renders `t(k, a)`. Hence switching language re-renders history. Calibration progress is exposed as `calibrationStage` (`1..5`, `0` when idle) plus `calibrationColorHex`; the dashboard and `CalibrationActivity` map stage → text locally. Free-form error text (`e.getMessage()`) is passed as an argument unlocalized. *Alternative:* localize on the server at log time using Android resources — rejected: history would stay in the old language and the server would have to guess which client language to use.

5. **Picture mode and latency labels by id.** `/api/status` returns `pictureMode` (raw id) and preset slug; `JmgoBridge.pictureModeLabel(id, ru)` is replaced by a key lookup (`picture_mode_<slug>`, plus `hdr10`/`sdr` suffix kept as technical tokens). `pictureModeLabelRu` is removed from the API (the dashboard is its only consumer).

6. **Web i18n mechanics.** Static text uses `data-i18n="key"` (and `data-i18n-attr="title:key"` where needed); dynamic text uses `t(key, {n})` with `{n}`-style placeholders. `WebServer` serves `/i18n/<tag>.json` from assets (whitelisted tags only, `Cache-Control: no-cache`); the page loads `en.json` first as the fallback and then the active language, merging key-by-key. Language switch re-applies `data-i18n`, re-renders dynamic parts and sets `<html lang>`.

7. **Language selector UI.** A row in the existing settings section opening the existing select-modal (`openSelect`) with native language names (`Auto`, `English`, `Русский`, `简体中文`, `Español`, `Deutsch`, `Français`), so D-pad and Back behavior comes for free.

8. **Fallback policy.** Unsupported system language → English. This changes behavior for e.g. Ukrainian users (previously Russian); they can pick Русский manually.

9. **Fonts.** Android's system CJK fallback is used for `zh-Hans`; the CSS font stack adds `"Noto Sans SC"`/`sans-serif` and no web fonts are bundled.

10. **Update the existing foreground notification in place.** Resolve strings from a localized context at service startup and re-resolve them after a persisted language change or an Android locale change. On the service's main thread, update the existing notification ID only if the effective app language changed. Keep the notification channel, app title, permissions, and foreground service lifecycle unchanged. *Alternative:* Restarting the service would refresh the text but interrupt the control loop and HTTP server.

## Risks / Trade-offs

- **Catalog drift between XML and JSON** → key-parity check script in the build verification step; English fallback prevents blank text.
- **Longer German/French strings overflow the 280dp quick panel and dashboard buttons** → allow wrapping (`setMaxLines(2)` + ellipsize) in quick panel rows, `min-width`/wrap in CSS; verify visually per language (screenshots through the WebView/ADB).
- **Machine-quality translations** → keep terms short and consistent with JMGO's own menu terminology; flag the first release as needing native-speaker review.
- **API change** (`logs` objects, `pictureModeLabelRu` removed, `calibrationStep` string replaced) breaks any external script reading them → dashboard is the only known client; mention in README.
- **Native language change not instant for an already open quick panel** → acceptable; it is a transient overlay.
- **Hand-edited 135 string conversion in `index.html` is error-prone** → do it in small sections, run a browser smoke test in each language.

## Migration Plan

Existing installs upgrade in place (`adb install -r`, same keystore). `language` is absent in stored prefs and defaults to `auto`; no data migration is needed. Rollback is reinstalling the previous APK; an unknown `language` value in prefs is treated as `auto`.
