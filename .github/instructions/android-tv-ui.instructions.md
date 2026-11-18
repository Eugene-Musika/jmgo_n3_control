---
name: Android TV D-Pad UI & Launcher Icons
description: "Rules for WebView D-pad remote navigation, modal Back-key handling, and Google TV Adaptive Icons."
applyTo: "assets/**,**/MainActivity.java,**/CalibrationActivity.java,res/**,tools/**"
---

# Android TV Remote Control & Icon Guidelines

The dashboard in `assets/index.html` runs inside Android 14 Chromium `WebView` (`960×540dp` @ `320dpi`) controlled by a Bluetooth D-pad remote (`DPAD_UP`, `DPAD_DOWN`, `DPAD_LEFT`, `DPAD_RIGHT`, `DPAD_CENTER`, `KEYCODE_BACK`), as well as desktop/mobile browsers.

## 1. Never Put Raw `<input type="number">` or `<select>` on the Main Screen

In Android TV Chromium `WebView`:
- Focusing `<input type="number">` with D-pad arrows **immediately pops up the on-screen digits keyboard (`InputMethodManager`)**.
- Even after dismissing the keyboard with RC Back, pressing D-pad Up/Down (`ArrowUp`/`ArrowDown`) on `<input type="number">` or `<select>` **mutates the value** instead of moving spatial focus to the previous/next UI control.

✅ **Right**: Render every numeric field, dropdown, and toggle on the main screen as `<button type="button" class="num-pill | select-pill | toggle-pill">` and open `#numModal` or `#selModal` only on explicit click (`OK`).
❌ **Wrong**: `<input type="number" ...>` or `<select ...>` directly inside rows or tables.

## 2. Explicit On-Screen Keyboard & Escape from Text Inputs

Inside `#numModal`:
- Primary interaction uses focusable stepper buttons (`[ − ]`, `[ value ]` with `ArrowLeft`/`ArrowRight` shortcuts, `[ + ]`, `[ Готово ]`).
- Only reveal and `.focus()` `<input type="text" inputmode="decimal">` when the user explicitly clicks `[ ⌨ Ввести цифрами ]`. Never use `type="number"` even inside modals.
- Intercept `ArrowUp` and `ArrowDown` in capture phase (`document.addEventListener('keydown', ..., true)`) when the text input is active: call `e.preventDefault()`, `.blur()` the input, and `.focus()` an adjacent modal button so closing the soft keyboard with RC Back never traps D-pad navigation.

## 3. Two-Stage `KEYCODE_BACK` Handling (`IME` → `JS Modal` → `Activity`)

- Whenever any JS modal or TV calibration overlay opens/closes, notify Android via `window.TvBridge.setModalOpen(true / false)`.
- In `MainActivity.java`, intercept `KEYCODE_BACK` inside **`dispatchKeyEvent(KeyEvent)`** (not `onKeyDown` alone, because focused `WebView` and Android 14 `OnBackInvokedCallback` consume Back before `Activity.onKeyDown`):
  - When the soft keyboard (IME) is visible, Android handles the 1st Back in `dispatchKeyEventPreIme` and hides only the keyboard.
  - When `jsModalOpen == true`, `dispatchKeyEvent` consumes `KEYCODE_BACK` and calls `window.closeNumModal()` on `ACTION_UP` without exiting the app.
  - When `jsModalOpen == false`, `super.dispatchKeyEvent(event)` exits `MainActivity` back to Google TV Home.
- Always keep high-contrast focus styling (`box-shadow: 0 0 0 3px rgba(56, 189, 248, 0.9)`) and `focusin` `scrollIntoView({ block: 'nearest', behavior: 'smooth' })`.

## 4. Google TV `LauncherX` Adaptive Icons

Google TV masks launcher icons into circles over a white default OS plate. Legacy rounded-square PNGs with transparent corners produce ugly white crescent borders and shrunken artwork.

- Always keep `<adaptive-icon>` in `res/drawable-v26/ic_launcher.xml` referenced by both `android:icon` and `android:roundIcon`.
- `ic_launcher_bg.png` (`432×432`, `108dp` @ xxxhdpi) **must** be `BufferedImage.TYPE_INT_RGB` (100% opaque edge-to-edge, zero alpha).
- `ic_launcher_fg.png` (`432×432`) must keep foreground artwork centered within `236–264 px` diameter (`66dp` safe zone) so Google TV's `~288 px` (`72dp`) circular mask never clips gear teeth or shapes.
- Regenerate icons via `java -Djava.awt.headless=true tools/GenerateIcons.java .` whenever updating `tools/source_icon.png`.
