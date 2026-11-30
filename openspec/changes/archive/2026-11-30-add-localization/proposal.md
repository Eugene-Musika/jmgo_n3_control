# Proposal

## Why

The dashboard, quick panel, and calibration overlay mostly use hardcoded Russian, while the foreground notification uses hardcoded English. Owners should be able to use these surfaces in their chosen language without changing Android's language for the entire projector.

## What Changes

- Support 6 languages: English (`en`, default/fallback), Russian (`ru`), Simplified Chinese (`zh-Hans`), Spanish (`es`), German (`de`), French (`fr`).
- Language selection: `auto` by default (follows the projector's Android system language, falling back to English when unsupported), plus a manual language switcher in the web dashboard that stores an override in `ConfigStore` and applies to the dashboard, `QuickPanelActivity` and `CalibrationActivity` alike.
- Native UI: move user-facing Java strings into Android string resources (`res/values/` = English, `res/values-ru|zh-rCN|es|de|fr/`), use `getString()` with format arguments, and wrap activity contexts so the manual override wins over the system locale. The foreground service notification follows the same selection and updates without a service restart.
- Web dashboard: extract all text from `assets/index.html` into per-language JSON dictionaries (`assets/i18n/<lang>.json`), apply them via `data-i18n` attributes and a `t(key, args)` helper, and add a language selector that is D-pad operable.
- Backend: stop emitting localized prose. `ControlEngine` event log entries and calibration steps become language-neutral keys + arguments, and `/api/status` exposes the picture-mode id instead of `pictureModeLabelRu`; each client renders text in its own language.
- **BREAKING**: devices whose system language is not one of the six (for example Ukrainian) previously saw Russian and will now see English until a language is picked manually.

## Capabilities

### New Capabilities
- `ui-localization`: Supported languages, automatic and manual language selection, persisted override, and consistent localized rendering across the web dashboard, quick panel, calibration overlay, and foreground service notification, with English fallback for missing translations.

### Modified Capabilities
<!-- None — the existing quick-panel-sidebar change has not been archived into openspec/specs/, and its behavior is unchanged apart from string sourcing. -->

## Impact

- `res/values*/strings.xml` — new string resources in 6 locales (the default `values/` file becomes English).
- `assets/index.html`, new `assets/i18n/*.json` — text extraction, `t()` helper, language selector.
- `src/com/jmgo/n3control/WebServer.java` — serve `/i18n/<lang>.json`; accept and return the `language` config field.
- `src/com/jmgo/n3control/ConfigStore.java` — new persisted `language` field (`"auto"` by default).
- `src/com/jmgo/n3control/ControlEngine.java`, `JmgoBridge.java` — structured log events, calibration step ids, picture-mode id labels.
- `src/com/jmgo/n3control/QuickPanelActivity.java`, `CalibrationActivity.java`, `MainActivity.java` — resource-based strings and locale-wrapped context.
- `src/com/jmgo/n3control/ControlService.java` — localized foreground notification and in-place updates when the effective language changes.
- `AndroidManifest.xml` — `versionCode` / `versionName` bump; `README.md` — document languages and how to add one.
- No new permissions, no new dependencies; package ID and signing key are unchanged.
