# DigitalDost — Digital Independence for Everyone

DigitalDost is an ultra-accessible Android companion forked and adapted from **PockoBots** (`AliSharjeell/PockoBots`) and powered by the on-device **Google ARTEMIS** accessibility helper (`google/artemis`). It combines PockoBots' native obsidian/glass UI, draggable **Floating Dost Pill**, amber speech-bubble mascot, on-device offline system-wide control, and BYOS/BYOK model setup with a **5-agent guidance loop** designed for older adults and people with disabilities.

## Key Capabilities
- **One Single Companion (`Dost`):** Opens directly into a clean unified **Dost** chat with an `"Ask Dost Anything"` composer, an attach/take image `+` sheet, and a top-left **Floating Dost Pill** launcher (`↑ Click to enable your always-on assistant`).
- **System-Wide Offline Dost (Zunaira's `fb6d47c` integration):**
  - Custom **amber speech-bubble mascot** (`MascotDrawable`) with breathing/working animations across the app and overlay.
  - **Offline English & Roman Urdu command parser** (`DostCommands`) and **on-device controller** (`DostOfflineController`) that opens apps, reads screens aloud, scrolls, navigates Back/Home/Recents/Notifications, searches, opens the dialer by contact name (`READ_CONTACTS`), and taps safe buttons in any app—plus offline voice input (`RECORD_AUDIO`) and Android Accessibility button toggle (`flagRequestAccessibilityButton`).
  - Safe actions execute directly without extra prompts; sensitive actions (payments, sending, buying, deleting, calling, confirming) always require explicit user approval and never auto-confirm.
- **Floating Dost Pill (`MobileOverlayService`):**
  - Rests collapsed at **right-middle** when idle, moves to **bottom-center** while working, and expands at **bottom-center** with keyboard-aware repositioning.
  - Displays scrollable **Markdown-formatted** chat bubbles synced with the main app, live **thinking & elapsed time** indicators, **tool-usage** chips, **Enable Artemis / Open Permissions** prompts when permissions are missing, and **Repeat / Back / Cancel / Stop** safety controls that cancel active jobs.
- **Companion Menu & Controls (Top-Right):**
  - **Offline mode (No LLM)** toggle (ON by default) to run strictly offline or switch to **BYOS / BYOK** LLM + 5-Agent mode.
  - **Provider**, **Model**, and **Effort** (`Low`, `Medium`, `High`, `X-High`, `Max (Ultra)`) selectors, plus **Accessibility & Model Settings** and **Clear chat**.
- **Accessible Onboarding & Persistence:** Prompts for required permissions and background access on startup, shows a red badge on **Settings** when any permission is missing, and preserves Artemis accessibility recognition across app restarts. Independent `Read aloud` (Android TTS), `Larger text`, `One step at a time`, and optional `Developer trace` toggles remain available in **Settings**.
- **BYOS & BYOK:** Configure **Bring your own subscription** (BYOS) or **Bring your own key** (BYOK) in **Settings**.
- **No In-App Simulated Demo Mode:** The Android app stays focused on real live assistance. For repeatable testing in Chrome on Android, use the standalone localhost webpage server in `test-portal/`.

## Quick Links
- [Build, Run, BYOK/BYOS & Testing Guide](BUILD_AND_DEMO.md)
- [5-Agent Architecture & Reuse Audit](ARCHITECTURE.md)
- [Honest Verification Report](VERIFICATION.md)

## Licenses
Preserves upstream **PockoBots** (`MIT`, see `LICENSE`) and **Google ARTEMIS** (`Apache-2.0`, see `third_party/artemis/LICENSE` and `android/app/src/main/assets/artemis/LICENSE.txt`).
