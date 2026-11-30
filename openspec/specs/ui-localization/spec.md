# ui-localization Specification

## Purpose

Defines which languages JMGO N3 Control supports and how the active language is chosen, persisted and applied consistently across the web dashboard, the native quick panel, the calibration overlay, and the foreground service notification.

## Requirements

### Requirement: Supported languages
The app SHALL provide a complete translation of all user-visible text in English, Russian, Simplified Chinese, Spanish, German and French, with English as the default and fallback language.

#### Scenario: Every supported language is complete
- **WHEN** any supported language is active
- **THEN** every label, hint, button, toast, status line and modal in the dashboard, quick panel and calibration overlay is shown in that language

#### Scenario: Missing translation falls back
- **WHEN** a string key has no translation in the active language
- **THEN** the English text is shown instead of an empty value or a raw key

### Requirement: Automatic language selection
By default the app SHALL follow the projector's Android system language, using English when that language is not supported.

#### Scenario: Supported system language
- **GIVEN** the language setting is `auto` and the system language is German
- **WHEN** the dashboard or quick panel is opened
- **THEN** all text is shown in German

#### Scenario: Unsupported system language
- **GIVEN** the language setting is `auto` and the system language is not one of the six
- **WHEN** the dashboard or quick panel is opened
- **THEN** all text is shown in English

### Requirement: Manual language override
The dashboard SHALL offer a D-pad operable language selector listing `Auto` and each supported language by its native name, and the selection SHALL persist across restarts and app updates.

#### Scenario: Override applies everywhere
- **WHEN** the user selects Français in the dashboard
- **THEN** the dashboard re-renders in French without a page reload, and the next time the quick panel or calibration overlay opens it is also in French

#### Scenario: Returning to automatic
- **WHEN** the user selects `Auto`
- **THEN** the language follows the system language again

#### Scenario: Persistence
- **GIVEN** a manual language is selected
- **WHEN** the service restarts or the device reboots
- **THEN** the same language is still active

### Requirement: Language-neutral backend data
Status, event log and calibration progress data SHALL be delivered without localized prose, so each client renders them in its active language.

#### Scenario: Event log follows the active language
- **GIVEN** log events were recorded while Russian was active
- **WHEN** the user switches the dashboard to English
- **THEN** the already-recorded log entries are shown in English

#### Scenario: Calibration caption
- **WHEN** a calibration runs with a non-English language active
- **THEN** the full-screen caption shows the step text and the cancel hint in that language

### Requirement: Localized foreground notification
The foreground service notification SHALL display its status text in the active app language and update in place when that language changes, without restarting the service.

#### Scenario: Dashboard language switch updates the notification
- **GIVEN** the running service's notification is visible in English
- **WHEN** the user selects one of the other supported languages in the dashboard
- **THEN** the same notification displays its status text in the selected language without restarting the service or posting a duplicate notification

#### Scenario: Automatic notification language follows Android
- **GIVEN** the service is running with the language setting on `Auto`
- **WHEN** the Android language changes
- **THEN** the same notification updates to that language if supported, or to English otherwise

### Requirement: Layout resilience
Translated text SHALL remain legible and operable with D-pad focus on a 1080p/4K TV, without clipped controls in the quick panel or dashboard.

#### Scenario: Longest translation
- **WHEN** the longest translation of a label is shown in the 280dp quick panel
- **THEN** the text wraps or ellipsizes inside its row without hiding the row's value or focus highlight
