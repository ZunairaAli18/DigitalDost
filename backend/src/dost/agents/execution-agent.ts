import { randomUUID } from "node:crypto";
import {
  isFinalConfirmationLabel,
  type ScreenExecutor,
  type ScreenObserver,
} from "../screen-port.js";
import type {
  ActionOutcome,
  GuidanceDecision,
  PendingApproval,
  ScreenObservation,
} from "../types.js";

/**
 * Agent 4: Execution Agent.
 * Proposes a single plain-language action bound to a screen fingerprint, waits for
 * explicit user approval, verifies screen freshness before acting, executes ONLY
 * that approved action, re-observes the screen after execution, and strictly blocks
 * final booking confirmation buttons.
 */
export class ExecutionAgent {
  propose(
    guidance: GuidanceDecision,
    currentScreen: ScreenObservation,
  ): PendingApproval | null {
    const action = guidance.proposedAction;
    if (!action) return null;

    // Hard Safety Rule: never propose executable final confirmation.
    if (action.isFinalConfirmation || isFinalConfirmationLabel(action.targetLabel)) {
      return null;
    }

    return {
      approvalId: randomUUID(),
      action,
      screenFingerprint: currentScreen.fingerprint,
      screenObservationId: currentScreen.observationId,
      createdAt: Date.now(),
      status: "pending",
    };
  }

  async executeApproved(
    approval: PendingApproval,
    executor: ScreenExecutor,
    observer: ScreenObserver,
    signal?: AbortSignal,
  ): Promise<{
    outcome: ActionOutcome;
    freshObservation: ScreenObservation;
    needsRecovery: boolean;
  }> {
    if (approval.status !== "pending") {
      const obs = await observer.observe(signal);
      return {
        outcome: {
          approvalId: approval.approvalId,
          executed: false,
          verified: false,
          invalidatedDueToChange: true,
          blockedBySafetyRule: false,
          summary: `Approval "${approval.approvalId}" is no longer pending (status=${approval.status}). No action was taken.`,
          beforeFingerprint: approval.screenFingerprint,
          afterFingerprint: obs.fingerprint,
          mismatchReason: `Approval status was ${approval.status}`,
          timestamp: Date.now(),
        },
        freshObservation: obs,
        needsRecovery: false,
      };
    }

    // Hard Safety Rule enforced before calling executor as well
    if (
      approval.action.isFinalConfirmation ||
      isFinalConfirmationLabel(approval.action.targetLabel)
    ) {
      approval.status = "cancelled";
      const obs = await observer.observe(signal);
      return {
        outcome: {
          approvalId: approval.approvalId,
          executed: false,
          verified: false,
          invalidatedDueToChange: false,
          blockedBySafetyRule: true,
          summary:
            "Blocked by safety rule: DigitalDost never taps final booking confirmation. Please tap it yourself after reviewing.",
          beforeFingerprint: approval.screenFingerprint,
          afterFingerprint: obs.fingerprint,
          mismatchReason: "Final confirmation requires user action",
          timestamp: Date.now(),
        },
        freshObservation: obs,
        needsRecovery: false,
      };
    }

    const raw = await executor.execute(
      approval.action,
      approval.screenFingerprint,
      signal,
    );

    if (raw.blockedBySafetyRule) {
      approval.status = "cancelled";
      return {
        outcome: {
          approvalId: approval.approvalId,
          executed: false,
          verified: false,
          invalidatedDueToChange: false,
          blockedBySafetyRule: true,
          summary:
            raw.reason ||
            "Blocked by safety rule: final confirmation must be performed by the user.",
          beforeFingerprint: approval.screenFingerprint,
          afterFingerprint: raw.beforeObservation.fingerprint,
          mismatchReason: raw.reason,
          timestamp: Date.now(),
        },
        freshObservation: raw.beforeObservation,
        needsRecovery: false,
      };
    }

    if (raw.invalidatedDueToChange || !raw.executed) {
      approval.status = "invalidated";
      return {
        outcome: {
          approvalId: approval.approvalId,
          executed: false,
          verified: false,
          invalidatedDueToChange: true,
          blockedBySafetyRule: false,
          summary:
            raw.reason ||
            "The screen changed before execution, so your approval was invalidated. Dost is reading the updated screen.",
          beforeFingerprint: approval.screenFingerprint,
          afterFingerprint: raw.beforeObservation.fingerprint,
          mismatchReason: raw.reason || "Screen fingerprint changed before execution",
          timestamp: Date.now(),
        },
        freshObservation: raw.beforeObservation,
        needsRecovery: true,
      };
    }

    approval.status = "approved";
    const freshAfter = raw.afterObservation || (await observer.observe(signal));

    // Verify post-action state: check for unexpected errors or unchanged screen
    if (freshAfter.errors.length > 0) {
      return {
        outcome: {
          approvalId: approval.approvalId,
          executed: true,
          verified: false,
          invalidatedDueToChange: false,
          blockedBySafetyRule: false,
          summary: `Executed "${approval.action.targetLabel}", but the screen now shows an issue: ${freshAfter.errors.join(". ")}`,
          beforeFingerprint: raw.beforeObservation.fingerprint,
          afterFingerprint: freshAfter.fingerprint,
          mismatchReason: freshAfter.errors.join(". "),
          timestamp: Date.now(),
        },
        freshObservation: freshAfter,
        needsRecovery: true,
      };
    }

    const screenChanged = freshAfter.fingerprint !== raw.beforeObservation.fingerprint;
    const targetNowSelected = freshAfter.controls.some(
      (c) =>
        (c.id === approval.action.targetControlId ||
          c.label === approval.action.targetLabel) &&
        c.selected,
    );

    const verified = screenChanged || targetNowSelected;
    return {
      outcome: {
        approvalId: approval.approvalId,
        executed: true,
        verified,
        invalidatedDueToChange: false,
        blockedBySafetyRule: false,
        summary: verified
          ? `Done and verified: "${approval.action.targetLabel}".`
          : `Tapped "${approval.action.targetLabel}", but the screen did not visibly update as expected.`,
        beforeFingerprint: raw.beforeObservation.fingerprint,
        afterFingerprint: freshAfter.fingerprint,
        mismatchReason: verified ? undefined : "Screen did not change after action",
        timestamp: Date.now(),
      },
      freshObservation: freshAfter,
      needsRecovery: !verified,
    };
  }
}
