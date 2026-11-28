package org.digitaldost;

import static org.digitaldost.Portal.Page.*;
import static org.digitaldost.Dost.Mode.*;

final class DemoChecks {
    private static final String REQUEST = "Mujhe next week subah ki appointment chahiye.";

    public static void main(String[] args) {
        run(false);
        run(true);
        staleApproval();
        System.out.println("PASS: Runs A and B, consent, stop, and stale target.");
    }

    private static void run(boolean conflict) {
        Portal portal = new Portal(conflict);
        Dost dost = new Dost(portal);
        dost.request(REQUEST);
        check(dost.goal.time() == Dost.Time.MORNING, "Roman Urdu morning parsed");
        check(dost.step.message().contains(dost.screen.label("mon-am")), "exact live slot label");

        dost.mode(DO);
        Dost.Proposal declined = dost.pending;
        long original = portal.observe().revision();
        dost.decline();
        dost.approve(declined);
        check(portal.observe().revision() == original, "declining leaves portal untouched");

        dost.mode(DO);
        Dost.Proposal stopped = dost.pending;
        dost.stop();
        dost.approve(stopped);
        check(portal.observe().revision() == original && dost.pending == null, "stop clears approval");

        dost.request(REQUEST);
        dost.mode(DO);
        dost.approve(dost.pending);
        check(dost.latest.verified() && dost.screen.selected().id().equals("mon-am"), "verified selection");
        tap(portal, dost, "details");
        portal.edit("Sam Demo", "202-555-0142");
        tap(portal, dost, "review");
        if (conflict) {
            check(dost.screen.page() == SLOTS && dost.repair.needsPreference(), "live conflict triggers preference");
            check(dost.screen.slots().stream().allMatch(slot -> slot.time().getHour() >= 12),
                "morning slots removed");
            for (Portal.Slot slot : dost.screen.slots()) {
                check(dost.repair.message().contains(slot.label()), "only live alternatives offered");
            }
            check(!dost.repair.message().contains("9:30 AM"), "removed time absent from recovery");
            tap(portal, dost, "wed-pm");
            tap(portal, dost, "details");
            check(dost.screen.name().equals("Sam Demo") && dost.screen.phone().equals("202-555-0142"),
                "details survived recovery");
            tap(portal, dost, "review");
        }
        check(dost.screen.page() == REVIEW && dost.screen.reference().isEmpty(), "review precedes success");
        dost.mode(DO);
        check(dost.pending == null, "assistant cannot approve final booking");
        tap(portal, dost, "confirm");
        check(dost.screen.page() == CONFIRMED && dost.screen.reference().startsWith("DD-"),
            "portal confirmation includes reference");
        check(dost.step.message().contains(dost.screen.reference()), "assistant reads confirmed result");
    }

    private static void staleApproval() {
        Portal portal = new Portal(false);
        Dost dost = new Dost(portal);
        dost.request("Book an appointment next week in the morning");
        dost.mode(DO);
        Dost.Proposal proposal = dost.pending;
        portal.tap("tue-am");
        dost.approve(proposal);
        check(!dost.latest.verified() && portal.observe().selected().id().equals("tue-am"),
            "stale approval cannot override manual selection");
    }

    private static void tap(Portal portal, Dost dost, String action) {
        check(portal.tap(action), action + " accepted");
        dost.latest = null;
        dost.update();
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
