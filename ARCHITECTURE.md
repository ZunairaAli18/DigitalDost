# DigitalDost — Architecture

DigitalDost is built by directly forking and adapting the real **PockoBots** Android + on-device runtime codebase (`AliSharjeell/PockoBots`, baseline commit `aee24d0`) and its vendored **Google ARTEMIS** accessibility helper (`google/artemis`). Rather than replacing PockoBots with a disconnected prototype, DigitalDost preserves PockoBots' native Android UI/UX, floating obsidian pill, BYOK/BYOS plumbing, packaged Linux/Node runtime, and ARTEMIS accessibility transport while stripping out multi-bot and developer chrome into one accessible companion: **Dost**.

---

## 1. Five-Agent Architecture & Shared Session State

All five agents run inside PockoBots' on-device TypeScript backend (`backend/src/dost/`) and communicate exclusively through a single strongly typed **Shared Session State** (`DostSessionState` in `backend/src/dost/types.ts`) managed by `DostOrchestrator` (`backend/src/dost/orchestrator.ts`).

```mermaid
flowchart TD
    User["User Input (English / Roman Urdu, Typed or Voice)"] --> Intent["1. IntentAgent"]
    Intent --> State["Shared Session State (DostSessionState)"]
    Observer["Unified ScreenObserver (ArtemisScreenPort -> ARTEMIS 127.0.0.1:18889)"] --> Screen["2. ScreenUnderstandingAgent"]
    Screen --> State
    State --> Guidance["3. GuidanceAgent"]
    Guidance -->|"Show me / Let me try / Final Confirmation Handoff"| UI["Android UI & Floating Dost Pill"]
    Guidance -->|"Do this step (single non-final proposal)"| Exec["4. ExecutionAgent"]
    Exec -->|"Explicit Approve / Decline / Stop"| Approval{"User Approval + Staleness & Safety Guard"}
    Approval -->|"Approved & Fresh & Non-Final"| Executor["Unified ScreenExecutor (ArtemisScreenPort)"]
    Executor -->|"Fresh Post-Action Observation"| Screen
    Screen -->|"Mismatch / Error Banner / Slot Unavailable / Stale"| Recovery["5. RecoveryAgent"]
    Recovery -->|"Preserves Form Fields + Live Alternatives"| State
```

### Shared Session State (`backend/src/dost/types.ts`)
| Field | Purpose |
| --- | --- |
| `goal` | Structured `StructuredGoal` (`intent`, `language`, `timeframe`, `timePreference`, `missingSlots`, `clarifyingQuestion`, `ready`). |
| `currentScreen` | Latest `ScreenObservation` (SHA-256 `fingerprint`, `controls` with stable IDs & bounds, `visibleLabels`, `selectedValues`, `formFields`, `errors`, `confirmationReference`). |
| `currentGuidance` | Latest single-step `GuidanceDecision` referencing exact visible control labels (never visual-only cues). |
| `currentRecovery` | Latest `RecoveryDecision` when post-action state diverges or no preferred slots remain. |
| `completedSteps` | Chronological verified steps (`stepNumber`, `label`, `summary`, `verifiedAt`, `mode`). |
| `preservedFormFields` | User-entered form field values merged across observations so slot conflicts never force re-typing. |
| `accessibilityPreferences` | `readAloud`, `largerText`, `oneStepAtATime`, `assistMode` (`show_me` / `do_this_step` / `let_me_try`), `developerTrace`. Switchable mid-task without losing state. |
| `pendingApproval` | Single proposed action bound to `screenFingerprint` & `screenObservationId`, invalidated on screen change or `Stop`. |
| `latestActionOutcome` | Verification result (`executed`, `verified`, `invalidatedDueToChange`, `blockedBySafetyRule`, `beforeFingerprint`, `afterFingerprint`). |
| `developerTrace` | Chronological log of every agent's inputs, outputs, screen fingerprint, approval status, and verification result. |

### The 5 Agents
1. **`IntentAgent` (`backend/src/dost/agents/intent-agent.ts`)**
   - Parses typed or spoken English and Roman Urdu requests (e.g., `"Mujhe next week subah ki appointment chahiye."` -> `intent: book_appointment`, `timeframe: next_week`, `timePreference: morning`).
   - Merges follow-up replies cleanly into the active goal; asks one short clarifying question when required slots are missing.
2. **`ScreenUnderstandingAgent` (`backend/src/dost/agents/screen-understanding-agent.ts`)**
   - Calls `ScreenObserver.observe()` fresh after every action through `ArtemisScreenPort` (`backend/src/dost/screen-port.ts`).
   - Sanitizes all screen strings strictly as **untrusted data**, redacts password inputs, extracts controls with bounds, form field values, error banners, and confirmation references.
3. **`GuidanceAgent` (`backend/src/dost/agents/guidance-agent.ts`)**
   - Combines `goal` + latest `currentScreen` into one clear next step referencing the **exact visible control label**.
   - Supplies optional bounds for `DostHighlightOverlay` while keeping instructions 100% understandable via speech or text alone.
   - Detects final confirmation controls (`Confirm Booking`, `Confirm Appointment`, `Pay Now`, etc.) and enforces user-only handoff (`requiresUserFinalConfirmation: true`, `canProposeExecution: false`).
4. **`ExecutionAgent` (`backend/src/dost/agents/execution-agent.ts`)**
   - Proposes one plain-language action bound to `currentScreen.fingerprint` and pauses for explicit user approval.
   - **Staleness / Change Guard:** Re-observes live screen before acting; if fingerprint changed or target disappeared/disabled, invalidates approval and loops back to Screen Understanding / Recovery.
   - **Hard Safety Rule:** Never executes final booking confirmation buttons, enforced in both `ExecutionAgent` and `ScreenExecutor`.
   - Re-observes live screen after execution before reporting verification.
5. **`RecoveryAgent` (`backend/src/dost/agents/recovery-agent.ts`)**
   - Triggered on error banners, slot conflicts, invalidated approvals, or zero matching slots.
   - Preserves all user-entered `preservedFormFields`, lists only actually available live controls, and asks the user directly when a preference decision is needed (e.g., no morning slots left).

---

## 2. Reused PockoBots & ARTEMIS Components

### Reused from PockoBots (`AliSharjeell/PockoBots`)
- **Runtime & Backend Plumbing:** `android/app/src/main/java/dev/pocket/agent/RuntimeService.java`, `RuntimeInstaller.java`, `PackagedBackend.java`, `AgentApi.java`, `Io.java`, `backend/src/server.ts`, `backend/src/storage.ts`, `backend/src/models.ts`, `backend/src/providers.ts`, `backend/src/sessions.ts`, `backend/src/bots.ts` (adapted to auto-bootstrap one single `Dost` companion).
- **Floating Pill & Native UI/UX:** `MobileOverlayService.java` (adapted into the accessible Floating Dost Pill), `BotsActivity.java` (collapsed to unified Dost shell with Floating Pill at front), `AgentStyle.java` (obsidian/porcelain tokens + scalable typography), `GlassDock.kt`, `GlassControls.kt`, `ModernTheme.kt`, `CompoundMessaging.kt`, `CupertinoChatBubbleDrawable.kt`, `BloubView.kt`, `WorkingAvatarView.java`, `ShimmerTextView.java`, `ElapsedTimeView.java`, `AgentSheet.java`, `AgentIcon.java`, `ChatMarkdown.java`, `ChatScrollView.java`.
- **BYOK & BYOS Configuration:** `BotWorkspace.java` (BYOK model form, BYOS `ModernSubscriptions.kt` + `SubscriptionsController`, Permissions & Accessibility).

### Reused from Google ARTEMIS (`google/artemis`)
- **On-device Accessibility Helper:** `third_party/artemis/helper/com/artemis/helper/ArtemisAccessibilityService.java`, `CommandServer.java`, `HierarchyDumper.java`, `GestureController.java`, `A11yNode.java`, `DisplayUtils.java`, `TokenStore.java`, `TokenReceiver.java`, `XmlUtils.java`.
- **TypeScript Bridge & Privacy Gate:** `backend/src/artemis.ts` (`ArtemisBridge`), `backend/src/mobile-tools.ts`, `android/app/src/main/java/dev/pocket/agent/MobileAccess.java` (restricts screen inspection strictly to active user-enabled assistance sessions).

---

## 3. What Was Hidden vs. Stripped

| Category | Components | Action Taken |
| --- | --- | --- |
| **Kept under the hood, hidden from UI** | `backend/src/terminals.ts`, `backend/src/browser-tools.ts`, `backend/src/browser-bridge.ts`, `BotBrowserManager.java`, `BotBrowserServer.java`, `BotBrowserInstance.java`, `TerminalCanvas.java`, `android/terminal/` | Preserved in runtime/APK so the underlying agent retains browser/terminal tool capabilities, while removing all user-facing Terminal, Browser, and Files tabs and buttons from `GlassDock.kt`, `BotsActivity.java`, and `BotWorkspace.java`. |
| **Stripped completely from UX** | `MarketplaceUi.java`, `ModernMarketplace.kt`, `ModernInbox.kt`, `ModernSheet.kt`; multi-bot creation/switchers/groups; MCP server management UI; Servers/Webhooks/Device Connect developer pages; in-app simulated demo mode / simulated portal | Deleted UI classes and removed navigation routes so users experience one clean companion (**Dost**) and Settings (Accessibility, BYOK, BYOS, Permissions). External testing uses standalone localhost webpages (`test-portal/`). |

---

## 4. Upstream Licenses Preserved
- **PockoBots (MIT License):** `LICENSE`
- **Google ARTEMIS (Apache-2.0 License):** `third_party/artemis/LICENSE`, `third_party/artemis/UPSTREAM.md`, `android/app/src/main/assets/artemis/LICENSE.txt`, `android/app/src/main/assets/artemis/UPSTREAM.md`
- **Third-Party UI & Runtime Notices:** `third_party/lucide/LICENSE`, `third_party/phosphor/LICENSE`, `android/app/src/main/assets/fonts/Inter-OFL.txt`, `android/terminal/LICENSE`, `third_party/proot-loader/assets/proot-loader-source/COPYING`, `runtime/NOTICE.md`
