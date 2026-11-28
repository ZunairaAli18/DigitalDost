# DigitalDost — Digital Independence for Everyone

DigitalDost is an ultra-accessible Android companion forked and adapted directly from **PockoBots** (`AliSharjeell/PockoBots`) and powered by the on-device **Google ARTEMIS** accessibility helper (`google/artemis`). It combines PockoBots' native obsidian/glass UI, draggable **Floating Dost Pill**, BYOK/BYOS model setup, and on-device runtime with a structured **5-agent guidance loop** designed for older adults and people with disabilities.

## Key Capabilities
- **One Single Companion (`Dost`):** Opens directly into a clean unified chat with the **Floating Dost Pill** launcher prominently at the front of the app—no multi-bot clutter, Marketplace, MCP server screens, or visible terminals/browsers.
- **5-Agent Screen Companion:** `IntentAgent` (English & Roman Urdu), `ScreenUnderstandingAgent` (live ARTEMIS observation), `GuidanceAgent` (exact visible label coaching), `ExecutionAgent` (single-action explicit approval, staleness guard, never clicks final booking confirmation), and `RecoveryAgent` (form preservation + live alternatives).
- **Accessible Controls:** Switch mid-task between `Show me`, `Do this step`, and `Let me try`; always-reachable `Repeat`, `Back`, `Cancel`, and `Stop` safety bar; independent `Read aloud` (Android TTS), `Larger text`, `One step at a time`, and optional `Developer trace` toggles; voice + typed input; TalkBack semantics and 48dp+ touch targets.
- **BYOK & BYOS:** Configure your own OpenAI/Anthropic-compatible API key (BYOK) or vendor subscription CLI (BYOS) in **Settings**.
- **No In-App Simulated Demo Mode:** The Android app stays focused on real live assistance. For repeatable testing in Chrome on Android, use the standalone localhost webpage server in `test-portal/`.

## Quick Links
- [Build, Run, BYOK/BYOS & Testing Guide](BUILD_AND_DEMO.md)
- [5-Agent Architecture & Reuse Audit](ARCHITECTURE.md)
- [Honest Verification Report](VERIFICATION.md)

## Licenses
Preserves upstream **PockoBots** (`MIT`, see `LICENSE`) and **Google ARTEMIS** (`Apache-2.0`, see `third_party/artemis/LICENSE` and `android/app/src/main/assets/artemis/LICENSE.txt`).
