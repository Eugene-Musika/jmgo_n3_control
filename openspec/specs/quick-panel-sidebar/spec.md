# quick-panel-sidebar Specification

## Purpose

Provides a fast, translucent right-aligned TV quick-settings side panel for adjusting projector brightness, room-light curve checkpoints, picture mode, and game latency with a D-pad remote without cluttering the Google TV launcher or disrupting PlayStation HDMI sessions.

## Requirements

### Requirement: Separate entry points for full dashboard and quick side panel
The application SHALL keep a single Google TV Home launcher icon that opens the full dashboard while exposing a separate, directly launchable activity entry point for the quick side panel without requiring any new runtime or ADB permissions.

#### Scenario: Launching from Google TV Home screen
- **WHEN** the user selects the application icon from the Google TV Home apps row
- **THEN** the full dashboard opens full-screen and no duplicate icon for the quick side panel appears in the Google TV Home launcher

#### Scenario: Triggering quick side panel from an external button mapper
- **WHEN** an external button mapper launches the quick side panel activity over an active app, system settings screen, or HDMI input
- **THEN** the translucent side panel opens aligned to the right edge of the screen

#### Scenario: Toggling the quick side panel closed on repeated trigger
- **WHEN** the quick side panel is already visible and its entry point is triggered again
- **THEN** the quick side panel closes and returns focus to the underlying screen

### Requirement: Translucent right-aligned side panel with D-pad navigation
The quick side panel SHALL render as a narrow translucent charcoal card docked to the right edge of the viewport with proportions and item styling matching native Google TV and JMGO settings side panels (borderless dark item pills that invert to a solid light fill with dark text when focused), fully operable via D-pad keys, select (`OK`), and `Back` without invoking any on-screen keyboard or browser engine.

#### Scenario: Navigating and dismissing with TV remote
- **WHEN** the quick side panel is open and the user presses D-pad Up, Down, Left, or Right
- **THEN** the focused control row highlights with a solid light surface and dark foreground text without focus leaving the panel
- **AND** pressing the remote `Back` button closes the panel immediately

### Requirement: Live telemetry display in the quick side panel
While open, the quick side panel SHALL display and periodically refresh current effective ambient illuminance in lux, active source state (`Google TV` or `PlayStation / HDMI`), current laser brightness (`1..10`), and current time.

#### Scenario: Viewing live sensor and source telemetry
- **WHEN** the quick side panel remains open across control loop updates
- **THEN** the header updates displayed illuminance, brightness level, and source indicator within 2 seconds of state changes

### Requirement: Quick auto-brightness toggle, laser brightness stepping, and room-light curve pinning
The quick side panel SHALL allow toggling automatic brightness on or off, stepping laser brightness across discrete levels `1..10`, and pinning the selected brightness to the current room illuminance to recalculate automatic curve checkpoints while preserving existing manual checkpoints.

#### Scenario: Stepping laser brightness manually when auto-brightness is off
- **WHEN** automatic brightness is disabled and the user increments or decrements brightness in the quick side panel
- **THEN** hardware laser brightness changes immediately within `1..10` and persists across subsequent control loop ticks

#### Scenario: Previewing and pinning brightness for current room light
- **WHEN** the user adjusts brightness in the quick side panel and activates the pin-for-current-light action
- **THEN** the system saves a manual curve checkpoint for the current effective room lux (accounting for any active HDMI brightness offset) and recalculates automatic curve checkpoints

### Requirement: Quick picture mode and low-latency controls synchronized across sources
The quick side panel SHALL allow cycling picture presets (automatically applying the matching SDR or HDR10 mode identifier) and cycling all three projector Low Latency modes (`Off`, `Low Latency` with keystone preserved, and `Ultra-low Latency`) without being reverted by the background control loop.

#### Scenario: Changing picture preset or low latency on Google TV
- **WHEN** Google TV is the active source and the user changes the picture preset or selects any Low Latency mode (`Off`, `Low Latency`, or `Ultra-low Latency`) in the quick side panel
- **THEN** the projector applies the selected SDR or HDR10 picture mode or Low Latency mode immediately

#### Scenario: Changing picture preset or low latency during active PlayStation HDMI session
- **WHEN** the PlayStation HDMI profile is active and the user changes the picture preset or selects `Off`, `Low Latency`, or `Ultra-low Latency` in the quick side panel
- **THEN** the projector applies the new setting immediately and updates the active PlayStation profile preference so the background loop keeps the chosen state

### Requirement: Automatic keystone and digital zoom restoration after Ultra-low Latency
Because projector firmware resets 4-corner keystone and digital zoom to flat defaults when entering `Ultra-low Latency`, the system SHALL snapshot active 4-corner keystone and digital zoom coordinates prior to `Ultra-low Latency` activation and automatically restore them when transitioning from `Ultra-low Latency` back to `Low Latency` or `Off`.

#### Scenario: Exiting Ultra-low Latency to Low Latency or Off
- **WHEN** the projector has non-flat keystone or digital zoom configured, enters `Ultra-low Latency`, and subsequently switches to `Low Latency` or `Off` (manually or via HDMI profile rollback)
- **THEN** the previously saved 4-corner keystone coordinates and digital zoom settings are automatically re-applied after the display pipeline finishes switching modes

### Requirement: Non-disruptive PlayStation HDMI profile and audio preservation
Opening, operating, or closing the quick side panel over an active HDMI session MUST NOT request audio focus, dispatch media pause events, mute HDMI audio, or trigger a rollback from the PlayStation HDMI profile to Google TV settings.

#### Scenario: Opening quick side panel during PlayStation HDMI gameplay
- **WHEN** PlayStation HDMI is active with Low Latency and HDMI brightness offset applied and the user opens the quick side panel
- **THEN** HDMI video and audio continue without muting or ducking and the PlayStation HDMI profile remains active

### Requirement: Full dashboard handoff from the quick side panel
The quick side panel SHALL include a bottom action that opens the full configuration dashboard and closes the side panel.

#### Scenario: Navigating from quick side panel to full dashboard
- **WHEN** the user activates the "All dashboard settings" button at the bottom of the quick side panel
- **THEN** the full dashboard opens and the quick side panel dismisses itself
