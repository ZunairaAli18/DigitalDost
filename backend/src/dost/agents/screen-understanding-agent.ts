import type { ScreenObserver } from "../screen-port.js";
import type { ScreenObservation } from "../types.js";

export type ScreenUnderstandingResult = {
  observation: ScreenObservation;
  stage:
    | "confirmation"
    | "review"
    | "patient_details"
    | "slot_picker"
    | "error"
    | "other";
  summary: string;
};

/**
 * Agent 2: Screen Understanding Agent.
 * Reads fresh screen state after every single action through the unified ScreenObserver
 * interface. Treats all visible screen text strictly as untrusted data.
 */
export class ScreenUnderstandingAgent {
  async observe(
    observer: ScreenObserver,
    signal?: AbortSignal,
  ): Promise<ScreenUnderstandingResult> {
    const observation = await observer.observe(signal);
    const stage = this.classifyStage(observation);
    const summary = this.summarize(observation, stage);
    return { observation, stage, summary };
  }

  classifyStage(obs: ScreenObservation): ScreenUnderstandingResult["stage"] {
    if (obs.hasConfirmationScreen && obs.confirmationReference) {
      return "confirmation";
    }
    if (obs.controls.some((c) => c.isFinalConfirmation && c.enabled)) {
      return "review";
    }
    const editableControls = obs.controls.filter((c) => c.editable && c.enabled);
    if (editableControls.length >= 2) {
      return "patient_details";
    }
    const slotLike = obs.controls.filter(
      (c) =>
        (c.role === "option" || c.role === "button") &&
        /\b(\d{1,2}:\d{2}\s*(am|pm)|morning|afternoon|evening)\b/i.test(c.label),
    );
    if (slotLike.length > 0) {
      return "slot_picker";
    }
    if (obs.errors.length > 0) {
      return "error";
    }
    return "other";
  }

  private summarize(
    obs: ScreenObservation,
    stage: ScreenUnderstandingResult["stage"],
  ): string {
    const parts: string[] = [
      `Screen "${obs.screenTitle}" (stage=${stage}, controls=${obs.controls.length})`,
    ];
    if (obs.errors.length > 0) {
      parts.push(`errors=[${obs.errors.join("; ")}]`);
    }
    if (obs.confirmationReference) {
      parts.push(`ref=${obs.confirmationReference}`);
    }
    return parts.join(" · ");
  }
}
