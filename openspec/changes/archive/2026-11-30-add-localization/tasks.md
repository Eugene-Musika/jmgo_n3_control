# Tasks

## 1. Language Setting & Backend Neutrality

- [x] 1.1 Add `language` (`"auto"` default; unknown values coerced to `auto`) to `ConfigStore.Config`, read/write it in `ConfigStore`, accept/return it via `WebServer` `/api/config`, and add `systemLanguage` (resolved to a supported tag or `en`) to `/api/status`; verify with `curl` that `POST /api/config {"language":"de"}` persists across a service restart.
- [x] 1.2 Convert `ControlEngine.logEvent` to `logEvent(key, args...)` storing `{t,k,a}` entries, replace all ~36 Russian log/calibration strings with keys, expose `calibrationStage` (0..5) instead of the prose `calibrationStep`, and replace `pictureModeLabelRu` / `JmgoBridge.pictureModeLabel(id, ru)` with a picture-mode id/slug in `/api/status`; verify `./build.sh` compiles and `curl /api/status` shows structured `logs` with no Cyrillic in the backend sources (`grep` finds none in `ControlEngine.java` / `JmgoBridge.java`).
- [x] 1.3 Add `tools/CheckI18n.java` (run with `java tools/CheckI18n.java`) that fails when the key sets of `res/values*/strings.xml` or `assets/i18n/*.json` differ from English, or a placeholder (`%1$s`, `{n}`) set differs; document it in `README.md` and verify it passes on the English-only baseline and fails when a key is removed.

## 2. Native UI Localization

- [x] 2.1 Add `LocaleHelper` (resolve `auto`/override to a `Locale`, `wrap(Context)`) and apply it in `attachBaseContext` of `MainActivity`, `QuickPanelActivity` and `CalibrationActivity`; verify the manual override beats the system locale by switching `language` and reopening the quick panel.
- [x] 2.2 Move all `QuickPanelActivity` and `CalibrationActivity` strings (incl. picture presets, 3 latency modes + hints, pin row, footer, calibration caption and 5 stage names) to `res/values/strings.xml` in English and use `getString()` with format args; verify `./build.sh` succeeds and the English quick panel matches the previous layout.
- [x] 2.3 Add `res/values-ru`, `values-zh-rCN`, `values-es`, `values-de`, `values-fr` translations of every native string (including `quick_panel_label`), keep `app_name` untranslated, and make quick-panel rows wrap/ellipsize; verify `java tools/CheckI18n.java` passes and `aapt2 dump resources build/JMGO-N3-Control.apk` lists all six locales.
- [x] 2.4 Localize the foreground service notification in all six languages and update the same notification when the effective language changes. On Android, verify a manual switch and a system language change in `Auto` update the text while preserving the notification ID and service process; verify the notification text and permissions behavior on the release build.

## 3. Web Dashboard Localization

- [x] 3.1 Add `assets/i18n/en.json` with every dashboard string extracted from `assets/index.html` (static `data-i18n` text, JS toasts, select options, modal titles, log keys, calibration stages, picture-mode names), the `t(key, args)` helper with English merge-fallback, `<html lang>` updates, and `WebServer` serving whitelisted `/i18n/<tag>.json`; verify the English dashboard renders with no remaining Cyrillic in `index.html` (`grep` check) and unknown tags return 404.
- [x] 3.2 Render the structured event log and `calibrationStage` via `t()` so history re-renders on language change; verify in the browser that switching language re-translates existing log lines without reloading.
- [x] 3.3 Add the language selector row (Auto, English, Русский, 简体中文, Español, Deutsch, Français) using the existing select modal with D-pad/Back support, persisting through `/api/config`; verify selection via keyboard arrows/Enter/Escape in a browser and that the WebView-equivalent view updates immediately.
- [x] 3.4 Add `ru`, `zh-Hans`, `es`, `de`, `fr` dictionaries (Russian from the existing text), adjust CSS for longer strings and CJK font fallback; verify `java tools/CheckI18n.java` passes and take a browser screenshot of the dashboard in each language at 1920×1080 to confirm no clipped buttons or overlapping rows.

## 4. Release & Live Verification

- [x] 4.1 Bump `versionCode` / `versionName` in `AndroidManifest.xml`, update `README.md` (supported languages, auto/manual behavior, API changes, how to add a language), and verify `./build.sh` yields a signed APK with the same package and signature.
- [x] 4.2 Non-disruptive live check (first `adb shell dumpsys power | grep mWakefulness=` and `dumpsys window | grep mCurrentFocus`): `adb install -r`, confirm existing prefs survive, check `auto` follows the system language, switch to each language from the dashboard, open `QuickPanelActivity` and a calibration (or skip calibration if the projector is in use), then restore the language to `auto`.
