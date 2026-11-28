import type {
  StructuredGoal,
  TimeOfDayPreference,
  TimeframePreference,
} from "../types.js";

const ROMAN_URDU_MARKERS = [
  /\bmujhe\b/i,
  /\bmere\b/i,
  /\bchahiye\b/i,
  /\bchaiye\b/i,
  /\bsubah\b/i,
  /\bsubah\s*ki\b/i,
  /\bdopehar\b/i,
  /\bshaam\b/i,
  /\bsham\b/i,
  /\bagle\s*hafte\b/i,
  /\baglay\s*haftay\b/i,
  /\bis\s*hafte\b/i,
  /\bkal\b/i,
  /\baaj\b/i,
  /\bkarna\b/i,
  /\bkar\s*do\b/i,
  /\bkaro\b/i,
  /\bbook\s*kar/i,
  /\bwaqt\b/i,
  /\bkoi\s*bhi\b/i,
  /\btheek\b/i,
  /\bhaan\b/i,
];

const APPOINTMENT_PATTERNS = [
  /\bappointment\b/i,
  /\bbook(ing)?\b/i,
  /\bdoctor\b/i,
  /\bclinic\b/i,
  /\bhospital\b/i,
  /\bvisit\b/i,
  /\bslot\b/i,
  /\bcheckup\b/i,
  /\bconsultation\b/i,
];

function detectLanguage(text: string): "en" | "roman_urdu" | "mixed" {
  const urduHits = ROMAN_URDU_MARKERS.filter((r) => r.test(text)).length;
  const englishHits = (
    text.match(
      /\b(need|want|book|appointment|next|week|morning|afternoon|evening|today|tomorrow|please|help|slot|time|date|any)\b/gi,
    ) || []
  ).length;
  if (urduHits >= 2 && englishHits >= 1) return "roman_urdu";
  if (urduHits >= 1 && englishHits >= 2) return "mixed";
  if (urduHits >= 1) return "roman_urdu";
  return "en";
}

function parseTimeframe(text: string): TimeframePreference | undefined {
  if (/\b(next\s+week|agle\s+hafte|aglay\s+haftay|agla\s+hafta)\b/i.test(text)) {
    return "next_week";
  }
  if (/\b(this\s+week|is\s+hafte|iss\s+haftay)\b/i.test(text)) {
    return "this_week";
  }
  if (/\b(tomorrow|kal)\b/i.test(text)) {
    return "tomorrow";
  }
  if (/\b(today|aaj)\b/i.test(text)) {
    return "today";
  }
  if (/\b(any\s+day|any\s+date|koi\s+bhi\s+din|kisi\s+bhi\s+din)\b/i.test(text)) {
    return "any";
  }
  return undefined;
}

function parseTimePreference(text: string): TimeOfDayPreference | undefined {
  if (/\b(morning|subah|subha|am|9:00|9:30|10:00|10:30|11:00|11:30)\b/i.test(text)) {
    return "morning";
  }
  if (/\b(afternoon|dopehar|dopahar|duphar|noon|12:00|1:00|1:30|2:00|2:30|3:00|3:30|4:00)\b/i.test(text)) {
    return "afternoon";
  }
  if (/\b(evening|shaam|sham|5:00|5:30|6:00|7:00)\b/i.test(text)) {
    return "evening";
  }
  if (/\b(any\s*time|whatever\s+is\s+available|other\s+time|koi\s+bhi\s+waqt|koi\s+bhi\s+time|chale\s*ga|chalega|theek\s+hai|ok\s+with\s+any)\b/i.test(text)) {
    return "any";
  }
  return undefined;
}

function parseSpecificTime(text: string): string | undefined {
  const match = text.match(/\b(1[0-2]|0?[1-9]):([0-5]\d)\s*(am|pm)\b/i);
  return match ? match[0].toUpperCase() : undefined;
}

function parseSpecificDate(text: string): string | undefined {
  const dayMatch = text.match(
    /\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|wed|thu|fri|sat|sun)\b/i,
  );
  if (dayMatch) return dayMatch[0];
  const monthDay = text.match(
    /\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\s+\d{1,2}\b/i,
  );
  return monthDay ? monthDay[0] : undefined;
}

/**
 * Agent 1: Intent Agent.
 * Converts typed or spoken requests in English and Roman Urdu into a structured goal.
 * Merges follow-up replies cleanly into an active goal and asks one short clarifying
 * question when a required detail is missing.
 */
export class IntentAgent {
  parse(rawInput: string, previousGoal: StructuredGoal | null = null): StructuredGoal {
    const cleaned = (rawInput || "").trim();
    const language = detectLanguage(cleaned);

    const parsedTimeframe = parseTimeframe(cleaned);
    const parsedTimePreference = parseTimePreference(cleaned);
    const parsedSpecificTime = parseSpecificTime(cleaned);
    const parsedSpecificDate = parseSpecificDate(cleaned);

    const looksLikeAppointment =
      APPOINTMENT_PATTERNS.some((p) => p.test(cleaned)) ||
      (previousGoal?.intent === "book_appointment" &&
        Boolean(
          parsedTimeframe ||
            parsedTimePreference ||
            parsedSpecificTime ||
            parsedSpecificDate,
        ));

    if (!looksLikeAppointment) {
      if (!cleaned) {
        return {
          rawRequest: cleaned,
          language,
          intent: "unknown",
          missingSlots: ["request"],
          clarifyingQuestion:
            "How can I help you today? You can type or speak in English or Roman Urdu.",
          ready: false,
        };
      }
      return {
        rawRequest: cleaned,
        language,
        intent: "general_help",
        notes: cleaned,
        missingSlots: [],
        ready: true,
      };
    }

    const timeframe = parsedTimeframe ?? previousGoal?.timeframe;
    const timePreference = parsedTimePreference ?? previousGoal?.timePreference;
    const specificDate = parsedSpecificDate ?? previousGoal?.specificDate;
    const specificTime = parsedSpecificTime ?? previousGoal?.specificTime;

    const missingSlots: string[] = [];
    if (!timeframe && !specificDate) missingSlots.push("timeframe");
    if (!timePreference && !specificTime) missingSlots.push("timePreference");

    let clarifyingQuestion: string | undefined;
    if (missingSlots.length > 0) {
      const roman = language === "roman_urdu";
      if (missingSlots[0] === "timeframe") {
        clarifyingQuestion = roman
          ? "Aap ko appointment kis din ya kis hafte chahiye? (maslan next week ya kal)"
          : "Which day or week would you like your appointment? (for example, next week or tomorrow)";
      } else {
        clarifyingQuestion = roman
          ? "Aap ko subah (morning) ka time chahiye ya dopehar (afternoon) ka?"
          : "Would you prefer a morning or afternoon appointment?";
      }
    }

    return {
      rawRequest: previousGoal
        ? `${previousGoal.rawRequest} | ${cleaned}`
        : cleaned,
      language:
        previousGoal && language === "en" && previousGoal.language === "roman_urdu"
          ? "mixed"
          : language,
      intent: "book_appointment",
      timeframe,
      timePreference,
      specificDate,
      specificTime,
      missingSlots,
      clarifyingQuestion,
      ready: missingSlots.length === 0,
    };
  }
}
