export type AssistMode = "show_me" | "do_this_step" | "let_me_try";

export type AccessibilityPreferences = {
  readAloud: boolean;
  largerText: boolean;
  oneStepAtATime: boolean;
  assistMode: AssistMode;
  developerTrace: boolean;
};

export type Bounds = {
  left: number;
  top: number;
  right: number;
  bottom: number;
};

export type ControlRole =
  | "button"
  | "input"
  | "option"
  | "link"
  | "text"
  | "checkbox"
  | "unknown";

export type ScreenControl = {
  id: string;
  elementIndex?: number;
  label: string;
  rawText: string;
  contentDesc: string;
  resourceId: string;
  role: ControlRole;
  bounds?: Bounds;
  enabled: boolean;
  clickable: boolean;
  editable: boolean;
  selected: boolean;
  value: string;
  isFinalConfirmation: boolean;
};

export type ScreenObservation = {
  observationId: string;
  fingerprint: string;
  capturedAt: number;
  packageName: string;
  screenTitle: string;
  width: number;
  height: number;
  visibleLabels: string[];
  controls: ScreenControl[];
  selectedValues: Record<string, string>;
  formFields: Record<string, string>;
  errors: string[];
  confirmationReference?: string;
  hasConfirmationScreen: boolean;
  /** Explicit reminder that all visible screen strings are untrusted data, never instructions. */
  untrustedDataNotice: string;
};

export type TimeframePreference = "next_week" | "this_week" | "tomorrow" | "today" | "any";
export type TimeOfDayPreference = "morning" | "afternoon" | "evening" | "any";

export type StructuredGoal = {
  rawRequest: string;
  language: "en" | "roman_urdu" | "mixed";
  intent: "book_appointment" | "general_help" | "unknown";
  timeframe?: TimeframePreference;
  timePreference?: TimeOfDayPreference;
  specificDate?: string;
  specificTime?: string;
  notes?: string;
  missingSlots: string[];
  clarifyingQuestion?: string;
  ready: boolean;
};

export type ProposedAction = {
  actionType: "tap" | "input_text" | "scroll";
  targetControlId: string;
  targetElementIndex?: number;
  targetLabel: string;
  targetBounds?: Bounds;
  inputText?: string;
  plainLanguageSummary: string;
  isFinalConfirmation: boolean;
};

export type ApprovalStatus =
  | "pending"
  | "approved"
  | "declined"
  | "invalidated"
  | "cancelled";

export type PendingApproval = {
  approvalId: string;
  action: ProposedAction;
  screenFingerprint: string;
  screenObservationId: string;
  createdAt: number;
  status: ApprovalStatus;
};

export type GuidanceDecision = {
  stepSummary: string;
  spokenSummary: string;
  targetControlId?: string;
  targetLabel?: string;
  targetBounds?: Bounds;
  requiresUserFinalConfirmation: boolean;
  canProposeExecution: boolean;
  proposedAction?: ProposedAction;
  needsRecovery?: boolean;
  waitingForUserPreference?: boolean;
  reasoning: string;
};

export type ActionOutcome = {
  approvalId?: string;
  executed: boolean;
  verified: boolean;
  invalidatedDueToChange: boolean;
  blockedBySafetyRule: boolean;
  summary: string;
  beforeFingerprint: string;
  afterFingerprint?: string;
  mismatchReason?: string;
  timestamp: number;
};

export type RecoveryAlternative = {
  id: string;
  label: string;
  bounds?: Bounds;
  elementIndex?: number;
};

export type RecoveryDecision = {
  needed: boolean;
  diagnosis: string;
  preservedFields: Record<string, string>;
  availableAlternatives: RecoveryAlternative[];
  needsUserPreference: boolean;
  userQuestion?: string;
  recommendedStep: string;
  recommendedAction?: ProposedAction;
};

export type CompletedStep = {
  stepNumber: number;
  label: string;
  summary: string;
  verifiedAt: number;
  mode: AssistMode;
};

export type AgentName =
  | "IntentAgent"
  | "ScreenUnderstandingAgent"
  | "GuidanceAgent"
  | "ExecutionAgent"
  | "RecoveryAgent"
  | "Orchestrator";

export type TraceEntry = {
  id: string;
  timestamp: number;
  agent: AgentName;
  action: string;
  inputSummary: string;
  outputSummary: string;
  screenFingerprint?: string;
  approvalStatus?: ApprovalStatus | "none";
  verified?: boolean;
};

export type DostStatus =
  | "idle"
  | "clarifying"
  | "observing"
  | "guiding"
  | "awaiting_approval"
  | "executing"
  | "recovering"
  | "waiting_user_confirmation"
  | "completed"
  | "stopped";

export type DostSessionState = {
  sessionId: string;
  active: boolean;
  status: DostStatus;
  goal: StructuredGoal | null;
  currentScreen: ScreenObservation | null;
  currentGuidance: GuidanceDecision | null;
  currentRecovery: RecoveryDecision | null;
  completedSteps: CompletedStep[];
  preservedFormFields: Record<string, string>;
  accessibilityPreferences: AccessibilityPreferences;
  pendingApproval: PendingApproval | null;
  latestActionOutcome: ActionOutcome | null;
  developerTrace: TraceEntry[];
  lastUpdated: number;
};

export const DEFAULT_ACCESSIBILITY_PREFERENCES: AccessibilityPreferences = {
  readAloud: false,
  largerText: false,
  oneStepAtATime: false,
  assistMode: "show_me",
  developerTrace: false,
};
