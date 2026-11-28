import { randomUUID } from "node:crypto";
import type { Store } from "../storage.js";
import type { ScreenExecutor, ScreenObserver } from "./screen-port.js";
import { IntentAgent } from "./agents/intent-agent.js";
import { ScreenUnderstandingAgent } from "./agents/screen-understanding-agent.js";
import { GuidanceAgent } from "./agents/guidance-agent.js";
import { ExecutionAgent } from "./agents/execution-agent.js";
import { RecoveryAgent } from "./agents/recovery-agent.js";
import {
  DEFAULT_ACCESSIBILITY_PREFERENCES,
  type AccessibilityPreferences,
  type AgentName,
  type DostSessionState,
  type ScreenObservation,
  type TraceEntry,
} from "./types.js";

/**
 * DigitalDost Goal-Driven 5-Agent Orchestrator.
 * Loop: understand -> observe -> decide -> guide or request approval -> act -> verify -> adapt
 * Maintains one Shared Session State with chronological developerTrace.
 */
export class DostOrchestrator {
  private intentAgent = new IntentAgent();
  private screenAgent = new ScreenUnderstandingAgent();
  private guidanceAgent = new GuidanceAgent();
  private executionAgent = new ExecutionAgent();
  private recoveryAgent = new RecoveryAgent();

  private state: DostSessionState;
  private stepHistory: Array<{ guidanceText: string; targetLabel?: string }> = [];

  constructor(
    private store: Store | null,
    private observer: ScreenObserver,
    private executor: ScreenExecutor,
    private publish: (event: unknown) => void = () => {},
  ) {
    this.state = this.createFreshState();
  }

  private createFreshState(
    prefs: AccessibilityPreferences = { ...DEFAULT_ACCESSIBILITY_PREFERENCES },
  ): DostSessionState {
    return {
      sessionId: randomUUID(),
      active: false,
      status: "idle",
      goal: null,
      currentScreen: null,
      currentGuidance: null,
      currentRecovery: null,
      completedSteps: [],
      preservedFormFields: {},
      accessibilityPreferences: { ...prefs },
      pendingApproval: null,
      latestActionOutcome: null,
      developerTrace: [],
      lastUpdated: Date.now(),
    };
  }

  async init() {
    if (!this.store) return;
    const saved = await this.store.read<Partial<DostSessionState> | null>(
      "dost-session",
      null,
    );
    if (saved && saved.accessibilityPreferences) {
      this.state.accessibilityPreferences = {
        ...DEFAULT_ACCESSIBILITY_PREFERENCES,
        ...saved.accessibilityPreferences,
      };
    }
  }

  getState(): DostSessionState {
    return structuredClone(this.state);
  }

  private trace(
    agent: AgentName,
    action: string,
    inputSummary: string,
    outputSummary: string,
    extra: Partial<Pick<TraceEntry, "screenFingerprint" | "approvalStatus" | "verified">> = {},
  ) {
    const entry: TraceEntry = {
      id: randomUUID(),
      timestamp: Date.now(),
      agent,
      action,
      inputSummary: inputSummary.slice(0, 300),
      outputSummary: outputSummary.slice(0, 400),
      screenFingerprint: extra.screenFingerprint,
      approvalStatus: extra.approvalStatus,
      verified: extra.verified,
    };
    this.state.developerTrace.push(entry);
    if (this.state.developerTrace.length > 120) {
      this.state.developerTrace = this.state.developerTrace.slice(-120);
    }
  }

  private async sync() {
    this.state.lastUpdated = Date.now();
    if (this.store) {
      await this.store.write("dost-session", {
        accessibilityPreferences: this.state.accessibilityPreferences,
      });
    }
    this.publish({ type: "dost", state: this.getState() });
  }

  private mergePreservedFields(obs: ScreenObservation) {
    for (const [key, value] of Object.entries(obs.formFields)) {
      if (value && value.trim()) {
        this.state.preservedFormFields[key] = value.trim();
      }
    }
  }

  /** Step 1: Understand user's English or Roman Urdu request, then observe & decide if ready. */
  async submitRequest(rawText: string, signal?: AbortSignal): Promise<DostSessionState> {
    const previousGoal = this.state.goal;
    const goal = this.intentAgent.parse(rawText, previousGoal);
    this.state.goal = goal;
    this.state.active = true;
    this.state.pendingApproval = null;
    this.state.currentRecovery = null;

    this.trace(
      "IntentAgent",
      "parse_request",
      rawText,
      `intent=${goal.intent}, lang=${goal.language}, timeframe=${goal.timeframe || "none"}, time=${goal.timePreference || "none"}, ready=${goal.ready}`,
    );

    if (!goal.ready) {
      this.state.status = "clarifying";
      const question =
        goal.clarifyingQuestion ||
        "Could you share one more detail so I can help?";
      this.state.currentGuidance = {
        stepSummary: question,
        spokenSummary: question,
        requiresUserFinalConfirmation: false,
        canProposeExecution: false,
        waitingForUserPreference: true,
        reasoning: `Missing required slot(s): ${goal.missingSlots.join(", ")}`,
      };
      await this.sync();
      return this.getState();
    }

    return this.observeAndDecide(signal);
  }

  /** Step 2-4: Observe fresh screen -> decide guidance -> propose approval or recover. */
  async observeAndDecide(signal?: AbortSignal): Promise<DostSessionState> {
    if (!this.state.goal) {
      this.state.status = "idle";
      await this.sync();
      return this.getState();
    }

    this.state.status = "observing";
    this.state.pendingApproval = null;
    this.state.currentRecovery = null;

    let understanding;
    try {
      understanding = await this.screenAgent.observe(this.observer, signal);
    } catch (error: any) {
      const msg = String(error?.message || error || "Could not inspect the screen.");
      this.trace(
        "ScreenUnderstandingAgent",
        "observe_failed",
        "observe_screen",
        msg,
      );
      this.state.status = "guiding";
      this.state.currentGuidance = {
        stepSummary: `Screen inspection is not ready yet: ${msg}. Open the target app and ensure Screen Guide permission is enabled.`,
        spokenSummary: `Screen inspection is not ready yet. ${msg}`,
        requiresUserFinalConfirmation: false,
        canProposeExecution: false,
        reasoning: msg,
      };
      await this.sync();
      return this.getState();
    }

    const obs = understanding.observation;
    this.state.currentScreen = obs;
    this.mergePreservedFields(obs);

    this.trace(
      "ScreenUnderstandingAgent",
      "observe_screen",
      `goal=${this.state.goal.intent}`,
      understanding.summary,
      { screenFingerprint: obs.fingerprint },
    );

    const mode = this.state.accessibilityPreferences.assistMode;
    const guidance = this.guidanceAgent.decide(
      this.state.goal,
      understanding,
      mode,
      this.state.preservedFormFields,
    );
    this.state.currentGuidance = guidance;

    this.trace(
      "GuidanceAgent",
      "plan_next_step",
      `stage=${understanding.stage}, mode=${mode}`,
      `${guidance.stepSummary} (${guidance.reasoning})`,
      { screenFingerprint: obs.fingerprint },
    );

    // Verified completion ONLY when confirmation screen + reference number visibly appear
    if (understanding.stage === "confirmation" && obs.confirmationReference) {
      this.state.status = "completed";
      this.state.pendingApproval = null;
      this.state.completedSteps.push({
        stepNumber: this.state.completedSteps.length + 1,
        label: "Booking Confirmed",
        summary: `Verified reference ${obs.confirmationReference}`,
        verifiedAt: Date.now(),
        mode,
      });
      this.trace(
        "Orchestrator",
        "verified_completion",
        `ref=${obs.confirmationReference}`,
        `Booking confirmation verified on live screen (${obs.confirmationReference}).`,
        { screenFingerprint: obs.fingerprint, verified: true },
      );
      await this.sync();
      return this.getState();
    }

    // Recovery branch for error banners or unavailable preference slots
    if (guidance.needsRecovery) {
      const recovery = this.recoveryAgent.recover(
        this.state.goal,
        obs,
        this.state.preservedFormFields,
        this.state.latestActionOutcome,
        mode,
      );
      this.state.preservedFormFields = { ...recovery.preservedFields };
      this.state.currentRecovery = recovery;
      this.state.status = "recovering";
      this.state.currentGuidance = {
        stepSummary: recovery.recommendedStep,
        spokenSummary: recovery.recommendedStep,
        targetControlId: recovery.recommendedAction?.targetControlId,
        targetLabel: recovery.recommendedAction?.targetLabel,
        targetBounds: recovery.recommendedAction?.targetBounds,
        requiresUserFinalConfirmation: false,
        canProposeExecution: Boolean(recovery.recommendedAction && mode === "do_this_step"),
        proposedAction: recovery.recommendedAction,
        needsRecovery: true,
        waitingForUserPreference: recovery.needsUserPreference,
        reasoning: recovery.diagnosis,
      };

      this.trace(
        "RecoveryAgent",
        "diagnose_and_adapt",
        `errors=${obs.errors.length}, preserved=${Object.keys(recovery.preservedFields).length}`,
        `${recovery.diagnosis} -> alternatives=${recovery.availableAlternatives.map((a) => a.label).join(", ") || "none"} (needsPreference=${recovery.needsUserPreference})`,
        { screenFingerprint: obs.fingerprint },
      );

      if (recovery.recommendedAction && mode === "do_this_step") {
        const proposal = this.executionAgent.propose(this.state.currentGuidance, obs);
        if (proposal) {
          this.state.pendingApproval = proposal;
          this.state.status = "awaiting_approval";
          this.trace(
            "ExecutionAgent",
            "propose_recovery_action",
            proposal.action.targetLabel,
            proposal.action.plainLanguageSummary,
            { screenFingerprint: obs.fingerprint, approvalStatus: "pending" },
          );
        }
      }

      await this.sync();
      return this.getState();
    }

    // Final confirmation handoff: NEVER propose execution
    if (guidance.requiresUserFinalConfirmation) {
      this.state.status = "waiting_user_confirmation";
      this.state.pendingApproval = null;
      this.stepHistory.push({
        guidanceText: guidance.stepSummary,
        targetLabel: guidance.targetLabel,
      });
      await this.sync();
      return this.getState();
    }

    // Let me try mode: step back, keep awareness, let user act directly
    if (mode === "let_me_try") {
      this.state.status = "guiding";
      this.state.pendingApproval = null;
      this.state.currentGuidance = {
        ...guidance,
        canProposeExecution: false,
        proposedAction: undefined,
        stepSummary: `Let me try mode is on. Take your time on "${obs.screenTitle}". Tap "I did this step" whenever you want Dost to check the updated screen.`,
        spokenSummary: `Take your time. Let me know when you are ready for me to check the updated screen.`,
      };
      await this.sync();
      return this.getState();
    }

    // Do this step mode: propose single action and wait for explicit approval
    if (mode === "do_this_step" && guidance.canProposeExecution && guidance.proposedAction) {
      const proposal = this.executionAgent.propose(guidance, obs);
      if (proposal) {
        this.state.pendingApproval = proposal;
        this.state.status = "awaiting_approval";
        this.stepHistory.push({
          guidanceText: guidance.stepSummary,
          targetLabel: guidance.targetLabel,
        });
        this.trace(
          "ExecutionAgent",
          "propose_action",
          proposal.action.targetLabel,
          proposal.action.plainLanguageSummary,
          { screenFingerprint: obs.fingerprint, approvalStatus: "pending" },
        );
        await this.sync();
        return this.getState();
      }
    }

    // Show me mode: explain & highlight target
    this.state.status = "guiding";
    this.stepHistory.push({
      guidanceText: guidance.stepSummary,
      targetLabel: guidance.targetLabel,
    });
    await this.sync();
    return this.getState();
  }

  /** Approve the pending single action, verify freshness, execute, re-observe, and adapt. */
  async approvePending(
    approvalId?: string,
    signal?: AbortSignal,
  ): Promise<DostSessionState> {
    const pending = this.state.pendingApproval;
    if (!pending || pending.status !== "pending") {
      this.trace(
        "ExecutionAgent",
        "approve_rejected_no_pending",
        approvalId || "(none)",
        "No pending approval exists (may have been stopped, declined, or invalidated).",
        { approvalStatus: "invalidated", verified: false },
      );
      await this.sync();
      return this.getState();
    }

    if (approvalId && pending.approvalId !== approvalId) {
      this.trace(
        "ExecutionAgent",
        "approve_rejected_mismatch",
        approvalId,
        `Approval ID mismatch (expected ${pending.approvalId}).`,
        { approvalStatus: "invalidated", verified: false },
      );
      await this.sync();
      return this.getState();
    }

    this.state.status = "executing";
    const { outcome, freshObservation, needsRecovery } =
      await this.executionAgent.executeApproved(
        pending,
        this.executor,
        this.observer,
        signal,
      );

    this.state.latestActionOutcome = outcome;
    this.state.currentScreen = freshObservation;
    this.mergePreservedFields(freshObservation);
    this.state.pendingApproval = null;

    this.trace(
      "ExecutionAgent",
      "execute_approved",
      pending.action.targetLabel,
      outcome.summary,
      {
        screenFingerprint: freshObservation.fingerprint,
        approvalStatus: pending.status,
        verified: outcome.verified,
      },
    );

    if (outcome.executed && outcome.verified) {
      this.state.completedSteps.push({
        stepNumber: this.state.completedSteps.length + 1,
        label: pending.action.targetLabel,
        summary: outcome.summary,
        verifiedAt: outcome.timestamp,
        mode: this.state.accessibilityPreferences.assistMode,
      });
    }

    if (outcome.blockedBySafetyRule) {
      this.state.status = "waiting_user_confirmation";
      this.state.currentGuidance = {
        stepSummary: outcome.summary,
        spokenSummary: outcome.summary,
        targetLabel: pending.action.targetLabel,
        requiresUserFinalConfirmation: true,
        canProposeExecution: false,
        reasoning: "Safety rule blocked execution of final confirmation.",
      };
      await this.sync();
      return this.getState();
    }

    if (needsRecovery || outcome.invalidatedDueToChange || freshObservation.errors.length > 0) {
      const recovery = this.recoveryAgent.recover(
        this.state.goal,
        freshObservation,
        this.state.preservedFormFields,
        outcome,
        this.state.accessibilityPreferences.assistMode,
      );
      this.state.preservedFormFields = { ...recovery.preservedFields };
      this.state.currentRecovery = recovery;
      this.state.status = "recovering";
      this.state.currentGuidance = {
        stepSummary: recovery.recommendedStep,
        spokenSummary: recovery.recommendedStep,
        targetControlId: recovery.recommendedAction?.targetControlId,
        targetLabel: recovery.recommendedAction?.targetLabel,
        targetBounds: recovery.recommendedAction?.targetBounds,
        requiresUserFinalConfirmation: false,
        canProposeExecution: Boolean(
          recovery.recommendedAction &&
            this.state.accessibilityPreferences.assistMode === "do_this_step",
        ),
        proposedAction: recovery.recommendedAction,
        needsRecovery: true,
        waitingForUserPreference: recovery.needsUserPreference,
        reasoning: recovery.diagnosis,
      };

      this.trace(
        "RecoveryAgent",
        "post_action_recovery",
        outcome.mismatchReason || "state_mismatch",
        `${recovery.diagnosis} | preserved=${Object.keys(recovery.preservedFields).length} | needsUserPref=${recovery.needsUserPreference}`,
        { screenFingerprint: freshObservation.fingerprint, verified: false },
      );

      if (
        recovery.recommendedAction &&
        this.state.accessibilityPreferences.assistMode === "do_this_step"
      ) {
        const proposal = this.executionAgent.propose(
          this.state.currentGuidance,
          freshObservation,
        );
        if (proposal) {
          this.state.pendingApproval = proposal;
          this.state.status = "awaiting_approval";
        }
      }
      await this.sync();
      return this.getState();
    }

    // Otherwise loop cleanly to observe/decide next step on the fresh post-action screen!
    return this.observeAndDecide(signal);
  }

  /** Decline a proposed action: leaves target screen untouched and logs rejection. */
  async declinePending(approvalId?: string): Promise<DostSessionState> {
    const pending = this.state.pendingApproval;
    if (!pending) return this.getState();
    if (approvalId && pending.approvalId !== approvalId) return this.getState();

    pending.status = "declined";
    this.state.pendingApproval = null;
    this.state.status = "guiding";
    this.state.latestActionOutcome = {
      approvalId: pending.approvalId,
      executed: false,
      verified: true,
      invalidatedDueToChange: false,
      blockedBySafetyRule: false,
      summary: `Declined "${pending.action.targetLabel}". Nothing on the screen was changed.`,
      beforeFingerprint: pending.screenFingerprint,
      afterFingerprint: pending.screenFingerprint,
      timestamp: Date.now(),
    };
    this.state.currentGuidance = {
      stepSummary: `Okay, I did not tap "${pending.action.targetLabel}". You can tap it yourself, switch modes, or ask for another option.`,
      spokenSummary: `Okay, I did not tap ${pending.action.targetLabel}. Nothing was changed.`,
      targetControlId: pending.action.targetControlId,
      targetLabel: pending.action.targetLabel,
      targetBounds: pending.action.targetBounds,
      requiresUserFinalConfirmation: false,
      canProposeExecution: false,
      reasoning: "User declined proposed execution action.",
    };

    this.trace(
      "ExecutionAgent",
      "decline_action",
      pending.action.targetLabel,
      `User declined proposed action "${pending.action.targetLabel}". Screen state left unchanged.`,
      {
        screenFingerprint: pending.screenFingerprint,
        approvalStatus: "declined",
        verified: true,
      },
    );

    await this.sync();
    return this.getState();
  }

  /** Emergency Stop: immediately invalidates any pending approval and halts active inspection. */
  async stop(): Promise<DostSessionState> {
    const hadPending = this.state.pendingApproval;
    if (hadPending) {
      hadPending.status = "cancelled";
    }
    this.state.pendingApproval = null;
    this.state.active = false;
    this.state.status = "stopped";
    this.state.currentGuidance = {
      stepSummary: "Stopped. All pending actions were cancelled and screen inspection is paused.",
      spokenSummary: "Stopped. All pending actions were cancelled.",
      requiresUserFinalConfirmation: false,
      canProposeExecution: false,
      reasoning: "User pressed Stop safety control.",
    };

    this.trace(
      "Orchestrator",
      "stop_session",
      hadPending ? `pending=${hadPending.action.targetLabel}` : "active_session",
      "Pressed Stop: cleared pending approval and halted active screen inspection.",
      { approvalStatus: hadPending ? "cancelled" : "none" },
    );

    await this.sync();
    return this.getState();
  }

  /** Cancel current goal cleanly while keeping accessibility preferences. */
  async cancelGoal(): Promise<DostSessionState> {
    const prefs = { ...this.state.accessibilityPreferences };
    const oldTrace = this.state.developerTrace.slice(-20);
    this.state = this.createFreshState(prefs);
    this.state.developerTrace = oldTrace;
    this.stepHistory = [];
    this.trace(
      "Orchestrator",
      "cancel_goal",
      "user_cancel",
      "Cancelled current task and cleared pending approvals.",
      { approvalStatus: "cancelled" },
    );
    await this.sync();
    return this.getState();
  }

  /** Repeat current guidance step clearly without changing screen state. */
  async repeat(): Promise<DostSessionState> {
    const current =
      this.state.currentGuidance?.stepSummary ||
      "Tell Dost what you need help with, in English or Roman Urdu.";
    this.trace("Orchestrator", "repeat_step", "user_repeat", current);
    await this.sync();
    return this.getState();
  }

  /** Go back to previous guidance step or clear pending approval cleanly. */
  async back(): Promise<DostSessionState> {
    if (this.state.pendingApproval) {
      this.state.pendingApproval.status = "cancelled";
      this.state.pendingApproval = null;
    }
    if (this.stepHistory.length > 1) {
      this.stepHistory.pop();
      const prev = this.stepHistory[this.stepHistory.length - 1];
      this.state.status = "guiding";
      this.state.currentGuidance = {
        stepSummary: prev.guidanceText,
        spokenSummary: prev.guidanceText,
        targetLabel: prev.targetLabel,
        requiresUserFinalConfirmation: false,
        canProposeExecution: false,
        reasoning: "Returned to previous guidance step.",
      };
    } else {
      this.state.status = "guiding";
    }
    this.trace("Orchestrator", "go_back", "user_back", "Stepped back and cleared pending approval.");
    await this.sync();
    return this.getState();
  }

  /** Update accessibility preferences or assistMode mid-task without losing session state. */
  async updatePreferences(
    patch: Partial<AccessibilityPreferences>,
    signal?: AbortSignal,
  ): Promise<DostSessionState> {
    const prevMode = this.state.accessibilityPreferences.assistMode;
    this.state.accessibilityPreferences = {
      ...this.state.accessibilityPreferences,
      ...patch,
    };

    this.trace(
      "Orchestrator",
      "update_preferences",
      JSON.stringify(patch),
      `mode=${this.state.accessibilityPreferences.assistMode}, readAloud=${this.state.accessibilityPreferences.readAloud}, largerText=${this.state.accessibilityPreferences.largerText}, oneStep=${this.state.accessibilityPreferences.oneStepAtATime}`,
    );

    // If assist mode switched mid-task while active, re-plan cleanly without losing goal/preserved fields
    if (
      patch.assistMode &&
      patch.assistMode !== prevMode &&
      this.state.active &&
      this.state.goal?.ready
    ) {
      if (patch.assistMode !== "do_this_step" && this.state.pendingApproval) {
        this.state.pendingApproval.status = "cancelled";
        this.state.pendingApproval = null;
      }
      if (this.state.currentScreen) {
        return this.observeAndDecide(signal);
      }
    }

    await this.sync();
    return this.getState();
  }
}
