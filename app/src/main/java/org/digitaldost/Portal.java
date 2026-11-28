package org.digitaldost;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

final class Portal implements Dost.ScreenPort {
    enum Page { SLOTS, DETAILS, REVIEW, CONFIRMED }
    record Slot(String id, LocalDate date, LocalTime time) {
        String label() {
            return date.format(DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.ENGLISH))
                + " at " + time.format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH));
        }
    }
    record Control(String id, String label) {}
    record Screen(long revision, Page page, List<Control> controls, List<Slot> slots,
                  Slot selected, String name, String phone, String error, String reference) {
        String label(String id) {
            return controls.stream().filter(c -> c.id().equals(id)).map(Control::label)
                .findFirst().orElse("");
        }
    }

    private final List<Slot> slots = new ArrayList<>();
    private boolean conflict;
    private long revision;
    private Page page;
    private Slot selected;
    private String name, phone, error, reference;

    Portal(boolean conflict) { reset(conflict); }

    void reset(boolean conflict) {
        this.conflict = conflict;
        LocalDate monday = LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        slots.clear();
        slots.add(new Slot("mon-am", monday, LocalTime.of(9, 30)));
        slots.add(new Slot("tue-am", monday.plusDays(1), LocalTime.of(11, 0)));
        slots.add(new Slot("wed-pm", monday.plusDays(2), LocalTime.of(14, 0)));
        slots.add(new Slot("thu-pm", monday.plusDays(3), LocalTime.of(15, 30)));
        page = Page.SLOTS;
        selected = null;
        name = phone = error = reference = "";
        revision++;
    }

    @Override public Screen observe() {
        List<Control> controls = new ArrayList<>();
        switch (page) {
            case SLOTS -> {
                for (Slot slot : slots) controls.add(new Control(slot.id(), slot.label()));
                if (selected != null) controls.add(new Control("details", "Continue to details"));
            }
            case DETAILS -> {
                controls.add(new Control("name", "Name"));
                controls.add(new Control("phone", "Phone"));
                controls.add(new Control("sample", "Use sample details"));
                controls.add(new Control("review", "Review appointment"));
            }
            case REVIEW -> controls.add(new Control("confirm", "Confirm booking"));
            case CONFIRMED -> { }
        }
        if (page == Page.DETAILS || page == Page.REVIEW) controls.add(new Control("back", "Back"));
        return new Screen(revision, page, Collections.unmodifiableList(controls), Collections.unmodifiableList(new ArrayList<>(slots)),
            selected, name, phone, error, reference);
    }

    void edit(String name, String phone) {
        this.name = name;
        this.phone = phone;
        revision++;
    }

    @Override public boolean select(long revision, String id) {
        return this.revision == revision && page == Page.SLOTS && tap(id);
    }

    boolean tap(String id) {
        if (observe().label(id).isEmpty() || id.equals("name") || id.equals("phone")) return false;
        error = "";
        switch (id) {
            case "details" -> page = Page.DETAILS;
            case "sample" -> edit("Sam Demo", "202-555-0142");
            case "review" -> {
                if (name.trim().isEmpty() || phone.trim().isEmpty()) {
                    error = "Enter a name and phone number to continue.";
                } else if (conflict) {
                    conflict = false;
                    slots.removeIf(slot -> slot.time().getHour() < 12 || slot.equals(selected));
                    selected = null;
                    page = Page.SLOTS;
                    error = "That appointment is no longer available. Your details were kept.";
                } else {
                    page = Page.REVIEW;
                }
            }
            case "confirm" -> {
                reference = "DD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
                page = Page.CONFIRMED;
            }
            case "back" -> page = page == Page.REVIEW ? Page.DETAILS : Page.SLOTS;
            default -> selected = slots.stream().filter(slot -> slot.id().equals(id)).findFirst().get();
        }
        revision++;
        return true;
    }
}
