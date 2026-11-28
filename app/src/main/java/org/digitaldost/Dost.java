package org.digitaldost;

import java.util.*;
import static org.digitaldost.Portal.*;

final class Dost {
    interface ScreenPort {
        Screen observe();
        boolean select(long revision, String controlId);
    }

    enum Mode { SHOW, DO, TRY }
    enum Time { MORNING, AFTERNOON, ANY }
    record Goal(String workflow, String dateRange, Time time) {}
    record IntentResult(Goal goal, String question) {}
    record Step(String message, String target, boolean canSelect) {}
    record Proposal(long revision, String target, String label) {}
    record Outcome(boolean verified, String message) {}
    record RecoveryResult(String message, boolean needsPreference) {}

    static final class IntentAgent {
        IntentResult understand(String request, Goal previous) {
            String input = request.toLowerCase(Locale.ROOT);
            Time time = input.matches(".*\\b(morning|subah|sabah)\\b.*") ? Time.MORNING
                : input.matches(".*\\b(afternoon|dopahar)\\b.*") ? Time.AFTERNOON
                : input.matches(".*\\b(any|anytime|koi)\\b.*") ? Time.ANY : null;
            if (time != null) return new IntentResult(new Goal("appointment", "next week", time), "");
            if (previous != null && input.contains("next week")) return new IntentResult(previous, "");
            return new IntentResult(null, "For next week, would you prefer morning, afternoon, or any time?");
        }
    }

    static final class ScreenAgent {
        Screen observe(ScreenPort port) { return port.observe(); }
    }

    static final class GuidanceAgent {
        Step guide(Screen screen, Goal goal) {
            return switch (screen.page()) {
                case SLOTS -> {
                    if (screen.selected() != null) yield instruction(screen, "details", "Choose ");
                    Optional<Slot> match = screen.slots().stream().filter(slot ->
                        goal.time() == Time.ANY || (slot.time().getHour() < 12) == (goal.time() == Time.MORNING))
                        .findFirst();
                    if (match.isEmpty()) yield new Step("No matching times are available. Would another time work?", "", false);
                    String id = match.get().id();
                    yield new Step("Choose " + screen.label(id) + ".", id, true);
                }
                case DETAILS -> {
                    if (screen.name().trim().isEmpty()) yield instruction(screen, "name", "Enter ");
                    if (screen.phone().trim().isEmpty()) yield instruction(screen, "phone", "Enter ");
                    yield instruction(screen, "review", "Choose ");
                }
                case REVIEW -> instruction(screen, "confirm", "Check the details, then choose ");
                case CONFIRMED -> new Step("Booking confirmed. Reference " + screen.reference() + ".", "", false);
            };
        }

        private Step instruction(Screen screen, String id, String prefix) {
            return new Step(prefix + screen.label(id) + ".", id, false);
        }
    }

    static final class ExecutionAgent {
        Proposal propose(Screen screen, Step step) {
            return new Proposal(screen.revision(), step.target(), screen.label(step.target()));
        }

        Outcome execute(ScreenPort port, ScreenAgent observer, Proposal proposal) {
            Screen before = observer.observe(port);
            if (before.revision() != proposal.revision() ||
                    !before.label(proposal.target()).equals(proposal.label())) {
                return new Outcome(false, "The screen changed. Check the new step before approving.");
            }
            boolean dispatched = port.select(proposal.revision(), proposal.target());
            Screen after = observer.observe(port);
            return dispatched && after.selected() != null && after.selected().id().equals(proposal.target())
                ? new Outcome(true, "Selected " + proposal.label() + ".")
                : new Outcome(false, "The selection could not be verified.");
        }
    }

    static final class RecoveryAgent {
        RecoveryResult recover(Screen screen, Goal goal, Step step, Outcome latest) {
            if (!screen.error().isEmpty() && screen.page() == Page.SLOTS) {
                String options = String.join(" or ", screen.slots().stream().map(Slot::label).collect(java.util.stream.Collectors.toList()));
                String available = options.isEmpty() ? " No appointments are available." : " Available: " + options + ".";
                boolean decision = !step.canSelect() && screen.selected() == null && goal != null;
                return new RecoveryResult(screen.error() + available + (decision
                    ? " Would another time or date work?" : ""), decision);
            }
            if (!screen.error().isEmpty()) return new RecoveryResult(screen.error(), false);
            if (latest != null && !latest.verified()) return new RecoveryResult(latest.message(), false);
            return new RecoveryResult("", false);
        }
    }

    final ScreenPort port;
    final List<String> trace = new ArrayList<>();
    final List<String> completed = new ArrayList<>();
    final IntentAgent intent = new IntentAgent();
    final ScreenAgent observer = new ScreenAgent();
    final GuidanceAgent guidance = new GuidanceAgent();
    final ExecutionAgent executor = new ExecutionAgent();
    final RecoveryAgent recovery = new RecoveryAgent();
    Mode mode = Mode.SHOW;
    boolean active, aloud, larger, oneStep = true;
    Goal goal;
    Screen screen;
    Proposal pending;
    Outcome latest;
    Step step;
    RecoveryResult repair;
    String question = "";

    Dost(ScreenPort port) { this.port = port; update(); }

    void request(String input) {
        invalidate("new request");
        latest = null;
        active = true;
        IntentResult result = intent.understand(input, goal);
        goal = result.goal();
        question = result.question();
        log("Intent", goal == null ? "asked for time preference" : "next week, " + goal.time());
        update();
    }

    void mode(Mode mode) {
        invalidate("mode changed");
        this.mode = mode;
        if (mode == Mode.DO) active = true;
        update();
    }

    void update() {
        screen = observer.observe(port);
        log("Screen Understanding", screen.page() + ", " + screen.controls().size() + " visible controls"
            + (screen.error().isEmpty() ? "" : ", error visible"));
        if (pending != null && pending.revision() != screen.revision()) invalidate("screen changed");
        step = active && goal != null ? guidance.guide(screen, goal) : new Step(question, "", false);
        repair = active ? recovery.recover(screen, goal, step, latest) : new RecoveryResult("", false);
        if (active && goal != null) log("Guidance", step.message());
        if (!repair.message().isEmpty()) log("Recovery", repair.needsPreference() ? "requested a new preference" : "provided next step");
        if (active && mode == Mode.DO && step.canSelect() && !repair.needsPreference() && pending == null) {
            pending = executor.propose(screen, step);
            log("Execution", "awaiting approval for " + pending.label());
        }
    }

    void approve(Proposal presented) {
        if (!active || pending == null || pending != presented) return;
        pending = null;
        latest = executor.execute(port, observer, presented);
        log("Execution", "approved. Verification " + (latest.verified() ? "passed" : "failed") + ".");
        if (latest.verified()) completed.add(presented.target());
        mode = Mode.SHOW;
        update();
    }

    void decline() {
        invalidate("declined");
        mode(Mode.SHOW);
    }

    void stop() {
        invalidate("stopped");
        active = false;
        mode = Mode.SHOW;
        latest = null;
        question = "";
        update();
    }

    void invalidate(String reason) {
        if (pending != null) log("Execution", "approval cleared: " + reason);
        pending = null;
    }

    private void log(String agent, String message) {
        if (trace.size() == 80) trace.remove(0);
        trace.add(agent + " | " + message);
    }
}
