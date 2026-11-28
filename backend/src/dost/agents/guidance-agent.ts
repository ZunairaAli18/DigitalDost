import type {
  AssistMode,
  GuidanceDecision,
  ProposedAction,
  ScreenControl,
  ScreenObservation,
  StructuredGoal,
} from "../types.js";
import type { ScreenUnderstandingResult } from "./screen-understanding-agent.js";

const SLOT_TIME_PATTERN = /\b(\d{1,2}):(\d{2})\s*(am|pm)\b/i;

export function classifySlotPeriod(label: string): "morning" | "afternoon" | "evening" | "unknown" {
  const lower = label.toLowerCase();
  if (lower.includes("morning") || lower.includes("subah")) return "morning";
  if (lower.includes("afternoon") || lower.includes("dopehar")) return "afternoon";
  if (lower.includes("evening") || lower.includes("shaam")) return "evening";

  const match = label.match(SLOT_TIME_PATTERN);
  if (!match) return "unknown";
  let hour = Number(match[1]);
  const meridiem = match[3].toLowerCase();
  if (meridiem === "am") {
    if (hour === 12) hour = 0;
  } else if (meridiem === "pm" && hour !== 12) {
    hour += 12;
  }
  if (hour >= 5 && hour < 12) return "morning";
  if (hour >= 12 && hour < 17) return "afternoon";
  if (hour >= 17 && hour <= 22) return "evening";
  return "unknown";
}

export function isSlotControl(control: ScreenControl): boolean {
  if (!control.enabled) return false;
  if (control.isFinalConfirmation || control.editable) return false;
  return (
    SLOT_TIME_PATTERN.test(control.label) ||
    /\b(morning|afternoon|evening)\b/i.test(control.label)
  );
}

function isNextOrContinueButton(control: ScreenControl): boolean {
  if (!control.enabled || control.editable || control.isFinalConfirmation) return false;
  if (isSlotControl(control)) return false;
  return /\b(continue|next\s+step|^next$|proceed|review|save\s*&\s*continue|go\s+to)\b/i.test(
    control.label.trim(),
  );
}

function findMatchingSlots(
  obs: ScreenObservation,
  goal: StructuredGoal,
): { matching: ScreenControl[]; allEnabled: ScreenControl[] } {
  const allEnabled = obs.controls.filter(isSlotControl);
  if (allEnabled.length === 0) return { matching: [], allEnabled: [] };

  const matching = allEnabled.filter((control) => {
    const labelLower = control.label.toLowerCase();
    if (goal.specificTime && !labelLower.includes(goal.specificTime.toLowerCase())) {
      return false;
    }
    if (goal.specificDate && !labelLower.includes(goal.specificDate.toLowerCase())) {
      return false;
    }
    if (goal.timePreference && goal.timePreference !== "any") {
      return classifySlotPeriod(control.label) === goal.timePreference;
    }
    return true;
  });

  return { matching, allEnabled };
}

function makeTapProposal(control: ScreenControl, summary: string): ProposedAction {
  return {
    actionType: "tap",
    targetControlId: control.id,
    targetElementIndex: control.elementIndex,
    targetLabel: control.label,
    targetBounds: control.bounds,
    plainLanguageSummary: summary,
    isFinalConfirmation: control.isFinalConfirmation,
  };
}

/**
 * Agent 3: Guidance Agent.
 * Combines structured goal + latest live ScreenObservation into one clear next step.
 * Always references the exact visible control label on screen and never relies on
 * visual-only cues (like color or left/right location).
 */
export class GuidanceAgent {
  decide(
    goal: StructuredGoal,
    understanding: ScreenUnderstandingResult,
    mode: AssistMode,
    preservedFormFields: Record<string, string>,
  ): GuidanceDecision {
    const obs = understanding.observation;

    // 1. Verified Booking Confirmation Screen (ONLY place success is reported)
    if (understanding.stage === "confirmation" && obs.confirmationReference) {
      const msg = `Your booking is confirmed! Your reference number is ${obs.confirmationReference}.`;
      return {
        stepSummary: msg,
        spokenSummary: msg,
        requiresUserFinalConfirmation: false,
        canProposeExecution: false,
        reasoning: `Verified confirmation screen with visible reference ${obs.confirmationReference}.`,
      };
    }

    // 2. Visible error banner on screen -> delegate to Recovery Agent
    if (obs.errors.length > 0) {
      const errorText = obs.errors.join(". ");
      return {
        stepSummary: `Something changed on the screen: ${errorText}`,
        spokenSummary: `Something changed on the screen. ${errorText}`,
        requiresUserFinalConfirmation: false,
        canProposeExecution: false,
        needsRecovery: true,
        reasoning: `Detected live error banner(s): ${errorText}`,
      };
    }

    // 3. Review Screen with Final Confirmation Button -> HARD SAFETY HANDOFF TO USER
    const finalButton = obs.controls.find((c) => c.isFinalConfirmation && c.enabled);
    if (understanding.stage === "review" || finalButton) {
      const buttonLabel = finalButton?.label || "Confirm Booking";
      const summaryItems = obs.visibleLabels
        .filter((l) => l !== buttonLabel && l.length > 2 && l.length < 120)
        .slice(0, 6);
      const summaryPreview = summaryItems.length > 0 ? ` Summary visible: ${summaryItems.join(" · ")}.` : "";
      const instruction = `Please review your appointment details on screen.${summaryPreview} When you are ready, tap "${buttonLabel}" yourself to complete the booking. Dost never presses final confirmation for you.`;
      return {
        stepSummary: instruction,
        spokenSummary: instruction,
        targetControlId: finalButton?.id,
        targetLabel: buttonLabel,
        targetBounds: finalButton?.bounds,
        requiresUserFinalConfirmation: true,
        canProposeExecution: false,
        reasoning: `Final confirmation button "${buttonLabel}" detected; enforcing user-only final confirmation rule.`,
      };
    }

    // 4. Slot Picker Screen -> dynamically match live available slots to user's goal
    if (understanding.stage === "slot_picker") {
      const { matching, allEnabled } = findMatchingSlots(obs, goal);
      const alreadySelected = allEnabled.find((c) => c.selected);
      const continueBtn = obs.controls.find(isNextOrContinueButton);

      if (alreadySelected) {
        const matchesPreference =
          !goal.timePreference ||
          goal.timePreference === "any" ||
          classifySlotPeriod(alreadySelected.label) === goal.timePreference;

        if (matchesPreference && continueBtn) {
          const step = `Slot "${alreadySelected.label}" is selected. Next, select "${continueBtn.label}" to move to the next step.`;
          return {
            stepSummary: step,
            spokenSummary: step,
            targetControlId: continueBtn.id,
            targetLabel: continueBtn.label,
            targetBounds: continueBtn.bounds,
            requiresUserFinalConfirmation: false,
            canProposeExecution: mode === "do_this_step",
            proposedAction: makeTapProposal(
              continueBtn,
              `Tap "${continueBtn.label}" to continue with "${alreadySelected.label}".`,
            ),
            reasoning: `Matching slot "${alreadySelected.label}" is already selected; next control is "${continueBtn.label}".`,
          };
        }
      }

      if (matching.length > 0) {
        const chosen = matching[0];
        const step = `Select "${chosen.label}" to choose an available ${goal.timePreference || "matching"} appointment slot.`;
        return {
          stepSummary: step,
          spokenSummary: step,
          targetControlId: chosen.id,
          targetLabel: chosen.label,
          targetBounds: chosen.bounds,
          requiresUserFinalConfirmation: false,
          canProposeExecution: mode === "do_this_step",
          proposedAction: makeTapProposal(
            chosen,
            `Select the appointment slot labeled "${chosen.label}".`,
          ),
          reasoning: `Found ${matching.length} live slot(s) matching goal preference (${goal.timePreference || "any"}); selected "${chosen.label}".`,
        };
      }

      // No matching slots available on live screen -> trigger Recovery Agent
      return {
        stepSummary: `No ${goal.timePreference || "matching"} slots are currently available on this screen.`,
        spokenSummary: `No ${goal.timePreference || "matching"} slots are currently available on this screen.`,
        requiresUserFinalConfirmation: false,
        canProposeExecution: false,
        needsRecovery: true,
        waitingForUserPreference: true,
        reasoning: `Zero live slots match preference "${goal.timePreference}"; ${allEnabled.length} alternative slot(s) exist.`,
      };
    }

    // 5. Patient Details Form Screen
    if (understanding.stage === "patient_details") {
      const inputs = obs.controls.filter((c) => c.editable && c.enabled);
      const emptyInput = inputs.find((c) => !c.value.trim());
      if (emptyInput) {
        const preservedVal =
          preservedFormFields[emptyInput.label] ||
          preservedFormFields[emptyInput.resourceId] ||
          "";
        if (preservedVal) {
          const step = `Enter your saved detail into "${emptyInput.label}".`;
          return {
            stepSummary: step,
            spokenSummary: step,
            targetControlId: emptyInput.id,
            targetLabel: emptyInput.label,
            targetBounds: emptyInput.bounds,
            requiresUserFinalConfirmation: false,
            canProposeExecution: mode === "do_this_step",
            proposedAction: {
              actionType: "input_text",
              targetControlId: emptyInput.id,
              targetElementIndex: emptyInput.elementIndex,
              targetLabel: emptyInput.label,
              targetBounds: emptyInput.bounds,
              inputText: preservedVal,
              plainLanguageSummary: `Restore your saved entry into "${emptyInput.label}".`,
              isFinalConfirmation: false,
            },
            reasoning: `Form field "${emptyInput.label}" is empty and matches preserved user detail.`,
          };
        }
        const step = `Please fill in the field labeled "${emptyInput.label}". When finished, let me know or continue.`;
        return {
          stepSummary: step,
          spokenSummary: step,
          targetControlId: emptyInput.id,
          targetLabel: emptyInput.label,
          targetBounds: emptyInput.bounds,
          requiresUserFinalConfirmation: false,
          canProposeExecution: false,
          reasoning: `Form field "${emptyInput.label}" requires user input.`,
        };
      }

      const continueBtn = obs.controls.find(isNextOrContinueButton);
      if (continueBtn) {
        const step = `Your details are filled in. Select "${continueBtn.label}" to review your appointment before confirming.`;
        return {
          stepSummary: step,
          spokenSummary: step,
          targetControlId: continueBtn.id,
          targetLabel: continueBtn.label,
          targetBounds: continueBtn.bounds,
          requiresUserFinalConfirmation: false,
          canProposeExecution: mode === "do_this_step",
          proposedAction: makeTapProposal(
            continueBtn,
            `Tap "${continueBtn.label}" to proceed to the review screen.`,
          ),
          reasoning: `All visible form inputs are filled; guiding to "${continueBtn.label}".`,
        };
      }
    }

    // 6. General / Any Live App Screen
    const actionable = obs.controls.filter(
      (c) => c.enabled && c.clickable && !c.isFinalConfirmation && c.label.length > 0,
    );
    const goalTokens = (goal.rawRequest || "")
      .toLowerCase()
      .split(/\W+/)
      .filter((w) => w.length >= 3);

    const bestMatch = actionable.find((c) =>
      goalTokens.some((tok) => c.label.toLowerCase().includes(tok)),
    ) || obs.controls.find(isNextOrContinueButton) || actionable[0];

    if (bestMatch) {
      const step = `On "${obs.screenTitle}", the next available option is "${bestMatch.label}".`;
      return {
        stepSummary: step,
        spokenSummary: step,
        targetControlId: bestMatch.id,
        targetLabel: bestMatch.label,
        targetBounds: bestMatch.bounds,
        requiresUserFinalConfirmation: false,
        canProposeExecution: mode === "do_this_step",
        proposedAction: makeTapProposal(bestMatch, `Tap "${bestMatch.label}".`),
        reasoning: `Matched live control "${bestMatch.label}" on "${obs.screenTitle}".`,
      };
    }

    const fallback = `I see "${obs.screenTitle}", with no selectable button matching your goal yet. Open the page you want help with and tap Refresh or Let me try.`;
    return {
      stepSummary: fallback,
      spokenSummary: fallback,
      requiresUserFinalConfirmation: false,
      canProposeExecution: false,
      reasoning: `No actionable matching controls found on "${obs.screenTitle}".`,
    };
  }
}
