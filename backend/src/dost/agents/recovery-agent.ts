import type {
  ActionOutcome,
  AssistMode,
  RecoveryAlternative,
  RecoveryDecision,
  ScreenObservation,
  StructuredGoal,
} from "../types.js";
import { classifySlotPeriod, isSlotControl } from "./guidance-agent.js";

/**
 * Agent 5: Recovery Agent.
 * Triggered whenever post-action observation differs from the expected state
 * (error banner, slot became unavailable, screen changed before execution, or
 * no slots match the user's original preference).
 * Preserves all user-entered information and grounds every alternative strictly
 * in live available controls on screen.
 */
export class RecoveryAgent {
  recover(
    goal: StructuredGoal | null,
    currentScreen: ScreenObservation,
    preservedFormFields: Record<string, string>,
    latestOutcome: ActionOutcome | null,
    mode: AssistMode,
  ): RecoveryDecision {
    // Merge any live non-empty form fields so entered details are never lost.
    const preserved: Record<string, string> = { ...preservedFormFields };
    for (const [key, value] of Object.entries(currentScreen.formFields)) {
      if (value && value.trim()) preserved[key] = value.trim();
    }

    const preservedCount = Object.keys(preserved).length;
    const preservedNote =
      preservedCount > 0
        ? " Your entered details have been kept — you will not need to re-type them."
        : "";

    const errorDiagnosis =
      currentScreen.errors.length > 0
        ? currentScreen.errors.join(". ")
        : latestOutcome?.mismatchReason ||
          "The screen state differed from what was expected.";

    const enabledSlots = currentScreen.controls.filter(isSlotControl);
    const alternatives: RecoveryAlternative[] = enabledSlots.map((c) => ({
      id: c.id,
      label: c.label,
      bounds: c.bounds,
      elementIndex: c.elementIndex,
    }));

    // Check if any currently available slot still satisfies the user's preferred time of day
    const preferredPeriod = goal?.timePreference;
    const matchingPreferred =
      preferredPeriod && preferredPeriod !== "any"
        ? enabledSlots.filter((c) => classifySlotPeriod(c.label) === preferredPeriod)
        : enabledSlots;

    if (matchingPreferred.length > 0) {
      const best = matchingPreferred[0];
      const recommendedStep = `${errorDiagnosis}.${preservedNote} Another matching option is available right now: "${best.label}".`;
      return {
        needed: true,
        diagnosis: errorDiagnosis,
        preservedFields: preserved,
        availableAlternatives: alternatives,
        needsUserPreference: false,
        recommendedStep,
        recommendedAction:
          mode === "do_this_step"
            ? {
                actionType: "tap",
                targetControlId: best.id,
                targetElementIndex: best.elementIndex,
                targetLabel: best.label,
                targetBounds: best.bounds,
                plainLanguageSummary: `Select the available alternative "${best.label}".`,
                isFinalConfirmation: false,
              }
            : undefined,
      };
    }

    // No slots remain for user's original preference -> ask user directly with ONLY real live options
    if (alternatives.length > 0) {
      const optionLabels = alternatives.map((a) => `"${a.label}"`).join(", ");
      const preferredLabel = preferredPeriod || "requested";
      const roman = goal?.language === "roman_urdu";
      const userQuestion = roman
        ? `${errorDiagnosis}. Is waqt koi ${preferredLabel} slot baqi nahi hai.${preservedNote} Yeh slots available hain: ${optionLabels}. Kya in mein se koi time ya koi aur din theek rahega?`
        : `${errorDiagnosis}. No ${preferredLabel} slots are currently left.${preservedNote} Available options right now are: ${optionLabels}. Would one of these times or another date work for you?`;

      return {
        needed: true,
        diagnosis: errorDiagnosis,
        preservedFields: preserved,
        availableAlternatives: alternatives,
        needsUserPreference: true,
        userQuestion,
        recommendedStep: userQuestion,
      };
    }

    // Non-slot error / unexpected navigation recovery grounded in live controls
    const nextActionable = currentScreen.controls.find(
      (c) => c.enabled && c.clickable && !c.isFinalConfirmation,
    );
    const step = nextActionable
      ? `${errorDiagnosis}.${preservedNote} You can select "${nextActionable.label}" to continue.`
      : `${errorDiagnosis}.${preservedNote} Please check the screen and tell Dost how you would like to continue.`;

    return {
      needed: true,
      diagnosis: errorDiagnosis,
      preservedFields: preserved,
      availableAlternatives: nextActionable
        ? [
            {
              id: nextActionable.id,
              label: nextActionable.label,
              bounds: nextActionable.bounds,
              elementIndex: nextActionable.elementIndex,
            },
          ]
        : [],
      needsUserPreference: !nextActionable,
      userQuestion: nextActionable ? undefined : step,
      recommendedStep: step,
      recommendedAction:
        nextActionable && mode === "do_this_step"
          ? {
              actionType: "tap",
              targetControlId: nextActionable.id,
              targetElementIndex: nextActionable.elementIndex,
              targetLabel: nextActionable.label,
              targetBounds: nextActionable.bounds,
              plainLanguageSummary: `Tap "${nextActionable.label}".`,
              isFinalConfirmation: false,
            }
          : undefined,
    };
  }
}
