# DigitalDost Android CUA Plan

Goal: Make **DigitalDost** reliably control common Android apps (**YouTube, InDrive, WhatsApp, Phone/Contacts, Chrome, Settings**) via **English & Urdu (Roman + script) text and voice commands**, with a clear **guiding UI** (floating pill, live step narration, target highlights, and safe approval gates)—similar to a PC/web CUA agent (`cchack`), adapted for Android.

We start with **text commands first**, verify end-to-end on `Pixel_7` (`x86_64`), and then layer on **voice**.

---

## Current State & Immediate Findings

1. **Build Edition (`-PenableMobileUse`):**
   - The app currently running on `Pixel_7` was built *without* `-PenableMobileUse`, so `ArtemisAccessibilityService` is not declared in the manifest and cannot observe/tap other apps.
   - All phone-control testing must use `-PenableMobileUse -PruntimeAbi=x86_64`.
2. **Why `"yaar youtube pe viideo play kardo junaid jamshed naat ki"` returned `{"exitCode":null,"output":"","timedOut":false,"cancelled":true}`:**
   - Raw backend/process JSON leaked directly into the chat bubble instead of a clear user-facing message or routing into the phone-control loop.
   - Right now, phone control is split across two paths:
     - **Backend / LLM CUA (`backend/src/artemis.ts`, `mobile-tools.ts`, `dost/orchestrator.ts`)** — full LLM-driven `observe_screen` -> `tap_element` / `type_text` / `launch_app` / `open_url` loop.
     - **On-device (`DostOfflineController.java`, `DostCommands.java`, `DostAiAgent.java`)** — regex offline steps + BYOK loop.

---

## Phase 1: Text Commands + Working Phone Control (Start Here)

### 1.1 Fix Build, Permissions & Error UX
- [ ] Build and install **Mobile Use** edition on `Pixel_7`:
  ```powershell
  .\android\gradlew.bat -p android :app:assembleDebug -PenableMobileUse -PruntimeAbi=x86_64
  ```
- [ ] Verify **Artemis Accessibility Service** and **Display over other apps (Floating Pill)** permissions are enabled and stay detected across restarts.
- [ ] Never show raw JSON (`{"exitCode":null...}`) in chat bubbles—map cancelled/unconfigured/offline states to clean English/Roman Urdu guidance (e.g., *"Accessibility service enable karein"* or *"API key / backend connect karein"*).

### 1.2 Reliable CUA Execution Loop (Text -> App Actions)
Make a single, predictable execution path for text commands (e.g. `"yaar youtube pe video play kardo junaid jamshed naat ki"`, `"indrive pe gulshan se saddar ki ride book karo"`):
- [ ] **Fast Intent & Language Routing (English + Roman Urdu + Urdu):**
  - Detect language of the user's message (English vs Roman Urdu vs Urdu script) and reply in the **same language/tone**.
  - Normalize common Roman Urdu patterns (`kholo`, `chalao`, `play kardo`, `search karo`, `bhejo`, `book karo`, `wapas jao`).
- [ ] **Smart App Launch + Deep Links:**
  - Map common app aliases (`youtube`, `yt`, `indrive`, `whatsapp`, `wa`, `maps`, `chrome`, `settings`) to exact Android package names and launch immediately on Turn 1 without wasting an `observe_screen` turn.
- [ ] **Observe -> Highlight -> Act -> Verify Loop:**
  - Read compact interactive UI tree (`ArtemisAccessibilityService` + `mobile-tools.ts` / `DostAiAgent.java`).
  - Handle scrolling when the target isn't visible yet, keyboard search submit (`IME_ACTION_SEARCH` / Enter), and back/recovery if a popup/ad/permission dialog blocks the flow.
  - Detect repetition loops (already started in `b61c9ef`) and recover instead of clicking the same element repeatedly.

### 1.3 Guiding UI (The "CUA" Experience on Android)
Give the user full visibility and control while Dost operates another app:
- [ ] **Floating Pill (`MobileOverlayService.java`):**
  - Compact live status chip while working (e.g. `"Step 2/4: Searching 'Junaid Jamshed naat'..."`).
  - Expandable mini-panel showing: current goal, completed steps, current action, **Pause / Stop / Take Over** buttons.
- [ ] **Visual Target Highlight (`DostHighlightOverlay.java`):**
  - Before/during tapping or typing on an element, briefly draw an amber/accent bounding box + label around the target control so the user sees *where* Dost is acting.
- [ ] **Safety & Approval Gates (`pendingApproval`):**
  - Always pause and ask the user in the Floating Pill (and chat) before irreversible actions:
    - **InDrive:** Confirming/requesting a ride or fare offer
    - **WhatsApp / SMS:** Pressing Send
    - **Calls / Payments / Delete / Settings changes:** Final confirmation
  - Let the user tap **Approve** (or reply *"haan / yes"*) or **Cancel / I'll do it**.

---

## Phase 2: App-Specific Verification (Text Commands)

Test and harden these exact core journeys on `Pixel_7` (in English & Roman Urdu):
1. **YouTube (`Yt krlo`):**
   - `"youtube pe junaid jamshed naat play karo"` -> open YouTube -> search query -> skip ads/shorts -> tap & play video -> confirm playback.
2. **Brightness (`brightness upar neechay`):**
   - `"brightness barhao"`, `"brightness kam karo"`, `"brightness 50% karo"` -> adjust system brightness reliably (via Android `Settings.System` / Quick Settings + `WRITE_SETTINGS` handling) with clear Roman Urdu/English feedback.
3. **Flashlight (`flash on off`):**
   - `"flash on karo"`, `"torch off karo"` -> toggle camera torch directly via `CameraManager.setTorchMode` (instant, no UI navigation needed, works even offline!).
4. **Google Forms (`form google pe bna kr submit` / fill & submit):**
   - Open Google Form (or Chrome / Forms), create or fill form fields step-by-step with Guiding UI highlights, and **pause for user approval** before final Submit.
5. **inDrive (`Indrive`):**
   - `"indrive pe gulshan se saddar ki ride book karo"` -> open inDrive -> handle location/promo popups -> fill pickup & destination -> show fare/ride options -> **pause for user approval** before booking/confirming.
6. **foodpanda (`foodpanda`):**
   - `"foodpanda pe biryani order karo"` -> open foodpanda -> handle location/promo popups -> search dish/restaurant -> select items -> **pause for user approval** before checkout/placing order.

---

## Phase 3: Voice Commands (English + Urdu)

Once Phase 1 & 2 text commands are solid:
- [ ] **Bilingual Speech-to-Text (`DostSpeech.java`):**
  - Support English (`en-US` / `en-PK`) and Urdu (`ur-PK`) voice input from the mic button in both the main chat and the Floating Pill.
  - Show live partial transcript so the user can see what Dost heard before/as it runs.
- [ ] **Optional Spoken Guidance (TTS):**
  - Short, toggleable voice feedback for key milestones and approval prompts (e.g., *"Ride ready hai, confirm karein?"*).
- [ ] **Hands-free Floating Pill Trigger:**
  - One-tap mic on the Floating Pill to issue follow-up commands (`"pehle wali video chalao"`, `"wapas jao"`, `"ruk jao"`) without switching back to the Dost app.

---

## Immediate Next Step

1. Rebuild and install the **Mobile Use** APK (`-PenableMobileUse -PruntimeAbi=x86_64`) on `Pixel_7` and enable the Artemis Accessibility Service + Overlay permission.
2. Trace and fix the YouTube Roman Urdu command (`"yaar youtube pe video play kardo junaid jamshed naat ki"`) end-to-end so it stops returning raw JSON and actually opens YouTube, searches, and plays the video with the Guiding UI visible.
