import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { IntentAgent } from "../src/dost/agents/intent-agent.js";
import { DostOrchestrator } from "../src/dost/orchestrator.js";
import {
  computeScreenFingerprint,
  extractScreenObservationFromArtemis,
  isFinalConfirmationLabel,
  type ExecutionRawResult,
  type ScreenExecutor,
  type ScreenObserver,
} from "../src/dost/screen-port.js";
import type {
  ProposedAction,
  ScreenControl,
  ScreenObservation,
} from "../src/dost/types.js";
import { createApp } from "../src/server.js";

/**
 * In-memory test harness implementing the exact same ScreenObserver + ScreenExecutor
 * contract as ArtemisScreenPort, mirroring the standalone localhost test portal.
 * Used strictly in automated unit/integration tests (never bundled in the Android app UI).
 */
class TestPortalHarness implements ScreenObserver, ScreenExecutor {
  step: "picker" | "details" | "review" | "confirmed" = "picker";
  scenario: "a" | "b";
  conflictTriggered = false;
  selectedSlotId: string | null = null;
  error = "";
  confirmationRef = "";
  mutationCount = 0;
  actionCount = 0;
  slots = [
    { id: "slot-tue-9am", label: "Next Tue · 9:00 AM (Morning)", period: "morning", available: true },
    { id: "slot-wed-1030am", label: "Next Wed · 10:30 AM (Morning)", period: "morning", available: true },
    { id: "slot-tue-2pm", label: "Next Tue · 2:00 PM (Afternoon)", period: "afternoon", available: true },
    { id: "slot-wed-330pm", label: "Next Wed · 3:30 PM (Afternoon)", period: "afternoon", available: true },
  ];
  patient = {
    "Full Name": "",
    "Phone Number": "",
    "Reason for Visit": "",
  };

  constructor(scenario: "a" | "b" = "a") {
    this.scenario = scenario;
  }

  fingerprint(obs: ScreenObservation): string {
    return computeScreenFingerprint(obs);
  }

  async observe(): Promise<ScreenObservation> {
    const controls: ScreenControl[] = [];
    const visibleLabels: string[] = ["City Health Clinic — Book Appointment"];
    const selectedValues: Record<string, string> = {};
    const formFields: Record<string, string> = {};
    const errors: string[] = this.error ? [this.error] : [];

    if (this.step === "picker") {
      visibleLabels.push("Step 1 of 3: Choose an available next-week date and time slot.");
      this.slots.forEach((slot, i) => {
        if (!slot.available) return;
        const selected = this.selectedSlotId === slot.id;
        if (selected) selectedValues[slot.id] = slot.label;
        visibleLabels.push(slot.label);
        controls.push({
          id: slot.id,
          elementIndex: i,
          label: slot.label,
          rawText: slot.label,
          contentDesc: slot.label,
          resourceId: slot.id,
          role: "option",
          bounds: { left: 40, top: 300 + i * 110, right: 1040, bottom: 390 + i * 110 },
          enabled: true,
          clickable: true,
          editable: false,
          selected,
          value: "",
          isFinalConfirmation: false,
        });
      });
      controls.push({
        id: "btn-continue-details",
        elementIndex: 10,
        label: "Continue to Patient Details",
        rawText: "Continue to Patient Details",
        contentDesc: "Continue to Patient Details",
        resourceId: "btn-continue-details",
        role: "button",
        bounds: { left: 40, top: 900, right: 1040, bottom: 1000 },
        enabled: true,
        clickable: true,
        editable: false,
        selected: false,
        value: "",
        isFinalConfirmation: false,
      });
    } else if (this.step === "details") {
      visibleLabels.push("Step 2 of 3: Patient Details");
      Object.entries(this.patient).forEach(([label, val], i) => {
        formFields[label] = val;
        controls.push({
          id: `field-${i}`,
          elementIndex: i,
          label,
          rawText: val,
          contentDesc: label,
          resourceId: `field-${i}`,
          role: "input",
          bounds: { left: 40, top: 300 + i * 120, right: 1040, bottom: 400 + i * 120 },
          enabled: true,
          clickable: true,
          editable: true,
          selected: false,
          value: val,
          isFinalConfirmation: false,
        });
      });
      controls.push({
        id: "btn-review",
        elementIndex: 20,
        label: "Review Appointment",
        rawText: "Review Appointment",
        contentDesc: "Review Appointment",
        resourceId: "btn-review",
        role: "button",
        bounds: { left: 40, top: 820, right: 1040, bottom: 920 },
        enabled: true,
        clickable: true,
        editable: false,
        selected: false,
        value: "",
        isFinalConfirmation: false,
      });
    } else if (this.step === "review") {
      const slot = this.slots.find((s) => s.id === this.selectedSlotId);
      visibleLabels.push(
        "Step 3 of 3: Review Appointment",
        `Slot: ${slot?.label || ""}`,
        `Full Name: ${this.patient["Full Name"]}`,
        `Phone Number: ${this.patient["Phone Number"]}`,
      );
      controls.push({
        id: "btn-confirm-booking",
        elementIndex: 30,
        label: "Confirm Booking",
        rawText: "Confirm Booking",
        contentDesc: "Confirm Booking",
        resourceId: "btn-confirm-booking",
        role: "button",
        bounds: { left: 40, top: 880, right: 1040, bottom: 980 },
        enabled: true,
        clickable: true,
        editable: false,
        selected: false,
        value: "",
        isFinalConfirmation: isFinalConfirmationLabel("Confirm Booking"),
      });
    } else if (this.step === "confirmed") {
      visibleLabels.push("Booking Confirmed", `Reference: ${this.confirmationRef}`);
    }

    const base: Omit<ScreenObservation, "fingerprint"> = {
      observationId: `obs-${this.step}-${this.mutationCount}`,
      capturedAt: Date.now(),
      packageName: "com.android.chrome",
      screenTitle: `City Health Clinic (${this.step})`,
      width: 1080,
      height: 2400,
      visibleLabels,
      controls,
      selectedValues,
      formFields,
      errors,
      confirmationReference: this.confirmationRef || undefined,
      hasConfirmationScreen: this.step === "confirmed" && Boolean(this.confirmationRef),
      untrustedDataNotice: "Untrusted screen UI data.",
    };
    return { ...base, fingerprint: computeScreenFingerprint(base) };
  }

  userConfirmBooking() {
    assert.equal(this.step, "review");
    this.confirmationRef = "DD-2026-8412";
    this.step = "confirmed";
    this.error = "";
    this.mutationCount++;
  }

  async execute(action: ProposedAction, expectedFingerprint: string): Promise<ExecutionRawResult> {
    const before = await this.observe();

    if (action.isFinalConfirmation || isFinalConfirmationLabel(action.targetLabel)) {
      return {
        executed: false,
        invalidatedDueToChange: false,
        blockedBySafetyRule: true,
        reason: "Final booking confirmation must be performed by the user.",
        beforeObservation: before,
      };
    }

    const control = before.controls.find(
      (c) => (c.id === action.targetControlId || c.label === action.targetLabel) && c.enabled,
    );

    if (before.fingerprint !== expectedFingerprint || !control) {
      return {
        executed: false,
        invalidatedDueToChange: true,
        blockedBySafetyRule: false,
        reason: "Screen state changed before execution.",
        beforeObservation: before,
      };
    }

    this.actionCount++;
    this.mutationCount++;

    if (this.step === "picker") {
      const slot = this.slots.find((s) => s.id === control.id && s.available);
      if (slot) {
        this.selectedSlotId = slot.id;
        this.error = "";
      } else if (control.id === "btn-continue-details") {
        this.step = "details";
        this.error = "";
      }
    } else if (this.step === "details") {
      if (action.actionType === "input_text") {
        (this.patient as any)[control.label] = action.inputText || "";
      } else if (control.id === "btn-review") {
        const chosen = this.slots.find((s) => s.id === this.selectedSlotId);
        if (this.scenario === "b" && !this.conflictTriggered && chosen?.period === "morning") {
          this.conflictTriggered = true;
          for (const s of this.slots) if (s.period === "morning") s.available = false;
          this.selectedSlotId = null;
          this.step = "picker";
          this.error = `Slot "${chosen.label}" is no longer available. All morning slots are now full.`;
        } else {
          this.step = "review";
          this.error = "";
        }
      }
    }

    const after = await this.observe();
    return {
      executed: true,
      invalidatedDueToChange: false,
      blockedBySafetyRule: false,
      beforeObservation: before,
      afterObservation: after,
    };
  }
}

test("IntentAgent parses Roman Urdu and English requests and asks one clarifying question when details are missing", () => {
  const intent = new IntentAgent();

  const roman = intent.parse("Mujhe next week subah ki appointment chahiye.");
  assert.equal(roman.intent, "book_appointment");
  assert.equal(roman.language, "roman_urdu");
  assert.equal(roman.timeframe, "next_week");
  assert.equal(roman.timePreference, "morning");
  assert.equal(roman.ready, true);

  const english = intent.parse("I need a morning appointment next week");
  assert.equal(english.intent, "book_appointment");
  assert.equal(english.language, "en");
  assert.equal(english.timeframe, "next_week");
  assert.equal(english.timePreference, "morning");
  assert.equal(english.ready, true);

  const missingUrdu = intent.parse("Mujhe appointment chahiye");
  assert.equal(missingUrdu.ready, false);
  assert.ok(missingUrdu.missingSlots.includes("timeframe"));
  assert.ok(missingUrdu.clarifyingQuestion && missingUrdu.clarifyingQuestion.length > 5);

  const followUp1 = intent.parse("agle hafte", missingUrdu);
  assert.equal(followUp1.timeframe, "next_week");
  assert.equal(followUp1.ready, false);
  assert.ok(followUp1.missingSlots.includes("timePreference"));

  const followUp2 = intent.parse("dopehar", followUp1);
  assert.equal(followUp2.timeframe, "next_week");
  assert.equal(followUp2.timePreference, "afternoon");
  assert.equal(followUp2.ready, true);
});

test("Run A (Happy Path): Roman Urdu request -> Show me -> Do this step -> user-only final confirmation -> verified reference", async () => {
  const portal = new TestPortalHarness("a");
  const dost = new DostOrchestrator(null, portal, portal);

  // Start in Show me mode
  let s = await dost.submitRequest("Mujhe next week subah ki appointment chahiye.");
  assert.equal(s.status, "guiding");
  assert.equal(s.currentGuidance?.targetLabel, "Next Tue · 9:00 AM (Morning)");
  assert.ok(s.currentGuidance?.stepSummary.includes("Next Tue · 9:00 AM (Morning)"));
  assert.equal(s.pendingApproval, null);

  // Switch mid-task to Do this step WITHOUT losing goal state
  s = await dost.updatePreferences({ assistMode: "do_this_step" });
  assert.equal(s.goal?.timeframe, "next_week");
  assert.equal(s.status, "awaiting_approval");
  assert.equal(s.pendingApproval?.action.targetLabel, "Next Tue · 9:00 AM (Morning)");

  // Approve slot selection -> executes & advances to Continue proposal
  s = await dost.approvePending(s.pendingApproval!.approvalId);
  assert.equal(portal.selectedSlotId, "slot-tue-9am");
  assert.equal(s.status, "awaiting_approval");
  assert.equal(s.pendingApproval?.action.targetLabel, "Continue to Patient Details");

  // Approve Continue -> enters Patient Details form
  s = await dost.approvePending(s.pendingApproval!.approvalId);
  assert.equal(portal.step, "details");
  assert.equal(s.status, "guiding"); // asks user to enter details

  // User fills patient details
  portal.patient["Full Name"] = "Amina Khan";
  portal.patient["Phone Number"] = "0300-5550199";
  portal.patient["Reason for Visit"] = "Routine checkup";

  // Re-observe -> proposes Review Appointment
  s = await dost.observeAndDecide();
  assert.equal(s.status, "awaiting_approval");
  assert.equal(s.pendingApproval?.action.targetLabel, "Review Appointment");

  // Approve Review Appointment -> reaches Review screen
  s = await dost.approvePending(s.pendingApproval!.approvalId);
  assert.equal(portal.step, "review");

  // HARD SAFETY RULE: Dost MUST NOT propose or execute Confirm Booking; must NOT report completed yet!
  assert.equal(s.status, "waiting_user_confirmation");
  assert.equal(s.pendingApproval, null);
  assert.equal(s.currentGuidance?.requiresUserFinalConfirmation, true);
  assert.ok(s.currentGuidance?.stepSummary.includes("Confirm Booking"));

  // Verify executor directly rejects final confirmation even if invoked directly
  const directBlock = await portal.execute(
    {
      actionType: "tap",
      targetControlId: "btn-confirm-booking",
      targetLabel: "Confirm Booking",
      plainLanguageSummary: "Confirm Booking",
      isFinalConfirmation: false,
    },
    s.currentScreen!.fingerprint,
  );
  assert.equal(directBlock.executed, false);
  assert.equal(directBlock.blockedBySafetyRule, true);
  assert.equal(portal.step, "review");

  // User manually performs final confirmation -> ONLY NOW does Dost verify & report completed!
  portal.userConfirmBooking();
  s = await dost.observeAndDecide();
  assert.equal(s.status, "completed");
  assert.equal(s.currentScreen?.confirmationReference, "DD-2026-8412");
  assert.ok(s.currentGuidance?.stepSummary.includes("DD-2026-8412"));
});

test("Run B (Slot Conflict & Recovery): preserves entered form details and asks user when no morning slots remain", async () => {
  const portal = new TestPortalHarness("b");
  const dost = new DostOrchestrator(null, portal, portal);
  await dost.updatePreferences({ assistMode: "do_this_step" });

  let s = await dost.submitRequest("Mujhe next week subah ki appointment chahiye.");
  s = await dost.approvePending(s.pendingApproval!.approvalId); // select morning slot
  s = await dost.approvePending(s.pendingApproval!.approvalId); // continue to details
  assert.equal(portal.step, "details");

  // Enter patient details
  portal.patient["Full Name"] = "Tariq Mahmood";
  portal.patient["Phone Number"] = "0321-5550144";
  portal.patient["Reason for Visit"] = "Blood pressure review";

  s = await dost.observeAndDecide();
  assert.equal(s.preservedFormFields["Full Name"], "Tariq Mahmood");
  assert.equal(s.pendingApproval?.action.targetLabel, "Review Appointment");

  // Approve Review Appointment -> triggers Run B slot conflict!
  s = await dost.approvePending(s.pendingApproval!.approvalId);
  assert.equal(portal.step, "picker");
  assert.equal(s.status, "recovering");
  assert.ok(s.currentRecovery?.needed);
  assert.equal(s.currentRecovery?.needsUserPreference, true);

  // Entered details MUST be preserved with zero re-typing
  assert.equal(s.preservedFormFields["Full Name"], "Tariq Mahmood");
  assert.equal(s.preservedFormFields["Phone Number"], "0321-5550144");
  assert.equal(s.currentRecovery?.preservedFields["Full Name"], "Tariq Mahmood");

  // Only actually available afternoon slots are offered
  const altLabels = s.currentRecovery?.availableAlternatives.map((a) => a.label) || [];
  assert.deepEqual(altLabels, [
    "Next Tue · 2:00 PM (Afternoon)",
    "Next Wed · 3:30 PM (Afternoon)",
  ]);

  // User accepts afternoon in Roman Urdu
  s = await dost.submitRequest("dopehar theek hai");
  assert.equal(s.goal?.timePreference, "afternoon");
  assert.equal(s.status, "awaiting_approval");
  assert.equal(s.pendingApproval?.action.targetLabel, "Next Tue · 2:00 PM (Afternoon)");

  // Approve afternoon slot -> continue -> verify details still populated -> review -> user confirms!
  s = await dost.approvePending(s.pendingApproval!.approvalId);
  s = await dost.approvePending(s.pendingApproval!.approvalId);
  assert.equal(portal.step, "details");
  assert.equal(portal.patient["Full Name"], "Tariq Mahmood");
  assert.equal(s.pendingApproval?.action.targetLabel, "Review Appointment");

  s = await dost.approvePending(s.pendingApproval!.approvalId);
  assert.equal(portal.step, "review");
  assert.equal(s.status, "waiting_user_confirmation");

  portal.userConfirmBooking();
  s = await dost.observeAndDecide();
  assert.equal(s.status, "completed");
  assert.ok(s.currentGuidance?.stepSummary.includes("DD-2026-8412"));
});

test("Decline leaves portal unchanged, Stop clears pending approval, and Staleness Guard invalidates on screen change", async () => {
  const portal = new TestPortalHarness("a");
  const dost = new DostOrchestrator(null, portal, portal);
  await dost.updatePreferences({ assistMode: "do_this_step" });

  // 1. Decline Test
  let s = await dost.submitRequest("I need a morning appointment next week");
  assert.equal(s.status, "awaiting_approval");
  const beforeActions = portal.actionCount;
  s = await dost.declinePending(s.pendingApproval!.approvalId);
  assert.equal(portal.actionCount, beforeActions);
  assert.equal(portal.selectedSlotId, null);
  assert.equal(s.pendingApproval, null);
  assert.ok(
    s.developerTrace.some(
      (t) => t.agent === "ExecutionAgent" && t.approvalStatus === "declined",
    ),
  );

  // 2. Stop Test: pressing Stop immediately clears/invalidates pending approval so it cannot execute
  s = await dost.observeAndDecide();
  assert.equal(s.status, "awaiting_approval");
  const staleApprovalId = s.pendingApproval!.approvalId;
  s = await dost.stop();
  assert.equal(s.status, "stopped");
  assert.equal(s.pendingApproval, null);
  s = await dost.approvePending(staleApprovalId);
  assert.equal(portal.actionCount, beforeActions);
  assert.equal(portal.selectedSlotId, null);

  // 3. Staleness / Change Guard Test: screen mutates after proposal -> approval is invalidated!
  s = await dost.submitRequest("I need a morning appointment next week");
  assert.equal(s.status, "awaiting_approval");
  const proposalId = s.pendingApproval!.approvalId;
  // Mutate screen underneath before approval arrives
  portal.slots[0].available = false;
  portal.mutationCount++;
  s = await dost.approvePending(proposalId);
  assert.equal(portal.actionCount, beforeActions);
  assert.equal(s.latestActionOutcome?.executed, false);
  assert.equal(s.latestActionOutcome?.invalidatedDueToChange, true);
  // Recovery automatically re-observed and proposed the remaining morning slot!
  assert.equal(s.currentRecovery?.needed, true);
  assert.equal(s.pendingApproval?.action.targetLabel, "Next Wed · 10:30 AM (Morning)");
});

test("extractScreenObservationFromArtemis sanitizes passwords, detects errors, and flags final confirmation", () => {
  const obs = extractScreenObservationFromArtemis({
    id: "artemis-1",
    captured: Date.now(),
    package: "com.android.chrome",
    width: 1080,
    height: 2400,
    rotation: 0,
    elements: [
      { text: "Review Appointment", class: "android.widget.TextView", clickable: false, enabled: true },
      { text: "secret123", password: true, editable: true, enabled: true },
      { text: "Confirm Booking", class: "android.widget.Button", clickable: true, enabled: true, parsed_bounds: { left: 50, top: 1800, right: 1030, bottom: 1940 } },
    ],
  });

  assert.equal(obs.controls.length, 1);
  assert.equal(obs.controls[0].label, "Confirm Booking");
  assert.equal(obs.controls[0].isFinalConfirmation, true);
  assert.deepEqual(obs.controls[0].bounds, { left: 50, top: 1800, right: 1030, bottom: 1940 });
  assert.ok(!JSON.stringify(obs).includes("secret123"));
});

test("Express API /api/dost/* endpoints and single Dost companion auto-bootstrap work end-to-end", async () => {
  const dir = mkdtempSync(join(tmpdir(), "dost-api-test-"));
  const runtime = await createApp({
    stateDir: join(dir, "state"),
    workspace: join(dir, "workspace"),
    port: 18991,
  });
  const server = runtime.app.listen(18991, "127.0.0.1");
  try {
    const headers = {
      Authorization: `Bearer ${runtime.token}`,
      "Content-Type": "application/json",
    };

    // Single Dost companion auto-bootstrapped on startup
    const stateRes = await fetch("http://127.0.0.1:18991/api/state", { headers });
    const stateJson = (await stateRes.json()) as any;
    assert.equal(stateJson.bots.length, 1);
    assert.equal(stateJson.bots[0].name, "Dost");
    assert.ok(stateJson.dost);

    // Preferences update mid-task
    const prefRes = await fetch("http://127.0.0.1:18991/api/dost/preferences", {
      method: "PUT",
      headers,
      body: JSON.stringify({ readAloud: true, largerText: true, assistMode: "do_this_step" }),
    });
    const prefJson = (await prefRes.json()) as any;
    assert.equal(prefJson.accessibilityPreferences.readAloud, true);
    assert.equal(prefJson.accessibilityPreferences.largerText, true);
    assert.equal(prefJson.accessibilityPreferences.assistMode, "do_this_step");

    // Clarifying question via /api/dost/request
    const reqRes = await fetch("http://127.0.0.1:18991/api/dost/request", {
      method: "POST",
      headers,
      body: JSON.stringify({ text: "Mujhe appointment chahiye" }),
    });
    const reqJson = (await reqRes.json()) as any;
    assert.equal(reqJson.status, "clarifying");
    assert.equal(reqJson.goal.intent, "book_appointment");
    assert.equal(reqJson.goal.language, "roman_urdu");

    // Stop endpoint immediately halts session
    const stopRes = await fetch("http://127.0.0.1:18991/api/dost/stop", {
      method: "POST",
      headers,
      body: JSON.stringify({}),
    });
    const stopJson = (await stopRes.json()) as any;
    assert.equal(stopJson.status, "stopped");
    assert.equal(stopJson.pendingApproval, null);
  } finally {
    await runtime.close();
    await new Promise<void>((resolve) => server.close(() => resolve()));
    try { rmSync(dir, { recursive: true, force: true, maxRetries: 3, retryDelay: 50 }); } catch {}
  }
});
