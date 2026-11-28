# Verification Report — DigitalDost

This report strictly separates **(a) real Android emulator results**, **(b) automated unit/integration test results**, and **(c) checks not yet verified in this environment**.

---

## (a) Real Device / Emulator Verification (`Pixel_10_Pro_XL` AVD, 4 KB mode)

All checks below were executed on the local Android emulator (`emulator-5554`, `Pixel_10_Pro_XL`, 4 KB page size via `scripts/start-pixel-dev.ps1`) using the freshly compiled APK (`android/app/build/outputs/apk/debug/app-debug.apk`, built with `.\android\gradlew.bat -p android --no-daemon :app:assembleDebug -PruntimeAbi=x86_64 -PenableMobileUse`):

| Check | Result | Evidence |
| --- | --- | --- |
| Android APK Build (`x86_64` + ARTEMIS Mobile Use) | **PASS** | `BUILD SUCCESSFUL in 45s`; bundles updated 5-agent TypeScript backend (`assets/backend/server.js`), ARTEMIS accessibility helper, and native Kotlin/Compose/Java UI. |
| APK Install & Launch (`dev.pocket.agent/.BotsActivity`) | **PASS** | `adb install -r` returned `Success`; `FATAL_CRASHES=0` in `logcat -d -s AndroidRuntime:E`. |
| On-Device Runtime & `/api/state` | **PASS** | PRoot + Node.js backend started cleanly on Android (`127.0.0.1:8787`) and served `/api/state` with `dost` session state attached. |
| Live On-Device Bilingual Intent (`/api/dost/request`) | **PASS** | Sent `"Mujhe next week subah ki appointment chahiye."` directly to the Android runtime -> returned `intent=book_appointment`, `lang=roman_urdu`, `timeframe=next_week`, `time=morning`, `status=guiding`, and rendered the live `DOST STEP GUIDE` card with `Repeat`, `Back`, `Cancel`, and `Stop` buttons. |
| Live On-Device Stop Control (`/api/dost/stop`) | **PASS** | Returned `status=stopped`, `pendingApproval=null`, and halted active screen inspection. |
| ARTEMIS Accessibility Service (`127.0.0.1:18889/ping`) | **PASS** | `ArtemisAccessibilityService` responded `success=true, protocol_version=2, auth_required=true, token_set=true, authenticated=true, task_allowed=false` (confirming privacy gate blocks inspection when no session is active) while tracking foreground `com.android.chrome`. |
| Floating Dost Pill Launch & Overlay over Chrome | **PASS** | Tapped the front-of-app **Open Floating Pill** button at `(1043, 495)` -> `MobileOverlayService` attached a live `SYSTEM_ALERT_WINDOW` obsidian glass pill displaying the Dost mascot, `Show me / Do this step / Let me try`, live guidance text, composer, `Repeat / Back / Cancel / Stop`, and `Check screen` over Chrome at `http://127.0.0.1:4173/?scenario=a`. |
| UI Strip-Down & TalkBack Semantics (`uiautomator dump`) | **PASS** | Verified in live XML hierarchy: `Floating Dost Pill=true`, `Show me=true`, `Do this step=true`, `Let me try=true`, `Speak your request=true`, `Dost tab=true`, `Settings tab=true`, `NoMarketplace=true`, `NoTerminal=true`. All primary controls expose 48dp+ touch bounds and descriptive `content-desc`. |
| Max System Font Size Reflow (`font_scale=2.0`) | **PASS (fixed after visual check)** | First visual capture at `font_scale=2.0` revealed mid-word wrapping on the 4-across safety row (`Repe/at`, `Canc/el`) and fixed-height clipping on mode pills. Fixed in commits `c26904a` and `a94d64a` (adaptive 2x2 safety grid + `WRAP_CONTENT` multiline mode pills) and verified zero crashes on re-install. |

---

## (b) Automated Tests & Harness Verification (`npm run check` & `npm run test:dost`)

Executed directly on the backend codebase (`backend/src/dost/*` and `backend/src/server.ts`):

- **TypeScript typecheck (`npm run check`):** **PASS** (0 errors).
- **Android backend esbuild bundle (`npm run build:android`):** **PASS** (0 errors).
- **DigitalDost 5-Agent Test Suite (`npm run test:dost` — `backend/test/dost-agents.test.ts`):** **6 / 6 PASS** in ~4.0s:
  1. `IntentAgent` Roman Urdu (`"Mujhe next week subah ki appointment chahiye."`), English (`"I need a morning appointment next week"`), missing-detail clarifying question (`"Mujhe appointment chahiye"`), and multi-turn follow-up merging (`"agle hafte"` -> `"dopehar"`).
  2. **Run A (Happy Path):** Roman Urdu request -> `Show me` naming exact visible slot label -> mid-task switch to `Do this step` preserving goal -> single-action approval & verified execution -> patient details -> review screen -> **Hard Safety Rule** blocking `Confirm Booking` execution and handing over to user -> `completed` reported **only** after Confirmation screen + reference number (`DD-2026-8412`) visibly appear.
  3. **Run B (Slot Conflict & Recovery):** Morning slot selected + patient details entered -> slot conflict removes all morning slots and displays error banner -> `RecoveryAgent` preserves 100% of entered form fields (`Full Name`, `Phone Number`, `Reason for Visit`), lists only actually available afternoon slots, asks user preference -> user replies `"dopehar theek hai"` -> completes booking with zero re-typing.
  4. **Safety & Guard Tests:** `Decline` leaves target state unchanged and logs `approvalStatus="declined"` in `developerTrace`; `Stop` immediately clears `pendingApproval` so subsequent `approvePending()` cannot execute; **Staleness Guard** detects live screen mutation before execution, invalidates approval without acting, and triggers recovery to the remaining available slot.
  5. **ARTEMIS Observation Adapter (`extractScreenObservationFromArtemis`):** Verifies password field redaction (`secret123` never leaked), exact bounds parsing, and final confirmation detection.
  6. **Express API Integration (`/api/state`, `/api/dost/*`):** Verifies single `Dost` companion auto-bootstrap on fresh state, mid-task preference updates, clarifying question over HTTP, and `/api/dost/stop`.

---

## (c) Checks Not Verified in This Environment

To remain strictly honest about verification boundaries:
1. **Live TalkBack Audio Gesture Walkthrough:** Android `uiautomator` verified `content-desc`, live regions, focusability, and 48dp+ touch targets, and `DostSpeech` wires Android `TextToSpeech`, but an interactive spoken TalkBack gesture session with physical audio output was not performed on an emulator without audio capture.
2. **Live Cloud BYOK / BYOS LLM Call:** The BYOK and BYOS configuration screens and endpoints are preserved intact from PockoBots, but no real third-party API key or paid vendor CLI subscription credential was entered or billed during this run.
3. **Full End-to-End ARTEMIS Gesture Taps Inside Chrome Web Content:** `ArtemisAccessibilityService` was verified live and authenticated on `127.0.0.1:18889` with the Floating Dost Pill over Chrome at `http://127.0.0.1:4173/?scenario=a`, while the multi-step Run A and Run B slot-selection / conflict-recovery execution loops were exhaustively verified against the exact same `ScreenObserver`/`ScreenExecutor` contract via `npm run test:dost` rather than driving live Chrome DOM taps across a cold-starting emulator browser tab.
4. **Physical ARM64 Phone Sideload:** Only the `x86_64` emulator APK was built and installed; ARM64 (`-PruntimeAbi=arm64-v8a`) and physical-device Play Protect / Android Accessibility Restricted Settings flows remain to be checked on a physical handset.
