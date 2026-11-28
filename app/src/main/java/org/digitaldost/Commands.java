package org.digitaldost;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Offline Intent Agent and label matching for system-wide Dost.
 * Pure Java (no Android imports) so it can be checked on the JVM and later swapped for a model-backed brain.
 */
final class Commands {
    enum Kind {
        OPEN_APP, CALL, BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, SCROLL_DOWN, SCROLL_UP,
        READ_SCREEN, TAP, TYPE, SEARCH, SHOW, HELP, STOP
    }

    record Step(Kind kind, String target) {
        /** Steps that only look at the screen run without approval. */
        boolean readOnly() {
            return kind == Kind.READ_SCREEN || kind == Kind.SHOW || kind == Kind.HELP || kind == Kind.STOP;
        }

        /** Steps whose target depends on the screen the user approved. */
        boolean needsCurrentScreen() {
            return kind == Kind.TAP || kind == Kind.TYPE || kind == Kind.SEARCH
                || kind == Kind.SCROLL_DOWN || kind == Kind.SCROLL_UP;
        }

        String describe() {
            return switch (kind) {
                case OPEN_APP -> "Open " + target;
                case CALL -> "Open the dialer for " + target + " (you press Call)";
                case BACK -> "Go back";
                case HOME -> "Go to the home screen";
                case RECENTS -> "Show recent apps";
                case NOTIFICATIONS -> "Open notifications";
                case QUICK_SETTINGS -> "Open quick settings";
                case SCROLL_DOWN -> "Scroll down";
                case SCROLL_UP -> "Scroll up";
                case READ_SCREEN -> "Read the screen";
                case TAP -> "Tap \"" + target + "\"";
                case TYPE -> "Type \"" + target + "\"";
                case SEARCH -> "Search for \"" + target + "\"";
                case SHOW -> "Show where \"" + target + "\" is";
                case HELP -> "Explain what I can do";
                case STOP -> "Stop";
            };
        }
    }

    record Parse(List<Step> steps, String question) {}

    static final String HELP_TEXT = "I can open an app (\"open YouTube\" or \"YouTube kholo\"), call someone "
        + "(\"call Ammi\"), go back or home, scroll up or down, read the screen, show where a button is, "
        + "tap a button, type text, or search. Join steps with \"and\" or \"phir\". "
        + "I always leave sending, paying, deleting, calling and confirming to you.";

    private record Rule(Pattern pattern, Kind kind, int group) {}

    private static Rule rule(String regex, Kind kind, int group) {
        return new Rule(Pattern.compile("^(?:" + regex + ")$"), kind, group);
    }

    private static final List<Rule> RULES = List.of(
        rule("stop|ruk jao|ruko|bas|bas karo|cancel", Kind.STOP, 0),
        rule("help|madad|madad karo|what can you do|kya kar sakte ho|commands", Kind.HELP, 0),
        rule("(?:go )?back|back jao|wapas(?: jao| chalo)?|peeche(?: jao| chalo)?|previous screen", Kind.BACK, 0),
        rule("(?:go )?home(?: screen)?|(?:go to|open) (?:the )?home screen|home(?: screen)? (?:par|pe|per) (?:jao|chalo)",
            Kind.HOME, 0),
        rule("(?:show |open )?recents?(?: apps?)?(?: dikhao| kholo)?", Kind.RECENTS, 0),
        rule("(?:show |open )?notifications?(?: dikhao| kholo)?", Kind.NOTIFICATIONS, 0),
        rule("(?:show |open )?quick settings(?: dikhao| kholo)?", Kind.QUICK_SETTINGS, 0),
        rule("scroll(?: down)?|swipe up|next page|aage(?: karo)?|(?:scroll )?(?:neeche|niche)(?: scroll)?(?: karo| jao)?",
            Kind.SCROLL_DOWN, 0),
        rule("scroll up|swipe down|(?:scroll )?(?:upar|oopar|ooper)(?: scroll)?(?: karo| jao)?", Kind.SCROLL_UP, 0),
        rule("read(?: (?:the|this|my))?(?: screen| page| it| this)?|what(?:s| is) on (?:the |my )?screen"
            + "|screen (?:parho|padho|parh ke sunao|padh ke sunao)|kya likha hai|(?:parh|padh) ke sunao",
            Kind.READ_SCREEN, 0),
        // Roman Urdu puts the verb last, so "Call dabao" means tap the Call button, not call someone.
        rule("(.+?) (?:dabao|(?:pe|par|per) (?:click|tap) karo|select karo)", Kind.TAP, 1),
        rule("(.+?) kahan hai", Kind.SHOW, 1),
        rule("(?:call|dial|ring) (.+)", Kind.CALL, 1),
        rule("phone (?!(?:kholo|open karo|chalao)$)(.+)", Kind.CALL, 1),
        rule("(.+?) ko (?:call|phone|fone) (?:karo|milao)", Kind.CALL, 1),
        rule("search(?: for)? (.+)", Kind.SEARCH, 1),
        rule("(.+?) (?:search karo|dhoondo|talash karo)", Kind.SEARCH, 1),
        rule("dhoondo (.+)", Kind.SEARCH, 1),
        rule("(?:where is|wheres|show me|find|locate) (?:the )?(.+?)(?: button)?", Kind.SHOW, 1),
        rule("(?:type|write|enter) (.+)", Kind.TYPE, 1),
        rule("likho (.+)", Kind.TYPE, 1),
        rule("(.+?) likho", Kind.TYPE, 1),
        rule("(?:tap|press|click|select|choose|hit)(?: on)?(?: the)? (.+?)(?: button)?", Kind.TAP, 1),
        rule("(?:open|launch|start|run|go to)(?: the)? (.+?)(?: app)?", Kind.OPEN_APP, 1),
        rule("(.+?)(?: app)? (?:kholo|open karo|chalao|start karo|launch karo|(?:par|pe) jao)", Kind.OPEN_APP, 1)
    );

    private static final Pattern SPLIT = Pattern.compile(
        "\\s*(?:,|;|\\band then\\b|\\bthen\\b|\\buske baad\\b|\\bphir\\b|\\baur\\b|\\band\\b)\\s*");

    private Commands() {}

    static String normalize(String input) {
        String t = input.toLowerCase(Locale.ROOT)
            .replaceAll("[\"\u201c\u201d\u2018\u2019'`]", "")
            .replaceAll("[.?!]+", " ")
            .replaceAll("\\s+", " ").trim();
        t = t.replaceAll("^(?:hey |hi |ok |okay )?dost\\b[, ]*", "");
        t = t.replaceAll("\\b(?:please|plz|pls|zara|jaldi|mere liye|meherbani se)\\b", " ");
        t = t.replaceAll("\\s+", " ").trim();
        t = t.replaceAll("^(?:can you|could you|would you|i want you to|i want to|i need to|mujhe|main|mai|hum)\\s+", "");
        t = t.replaceAll("\\b(?:karna hai|karni hai|kar do|kar dein|kar dijiye|kardo|karein|kijiye)\\b", "karo");
        t = t.replaceAll("\\b(?:kholna hai|kholni hai|khol do|khol dein|kholiye|khol)\\b", "kholo");
        t = t.replaceAll("\\b(?:dabana hai|daba do|dabaiye|dabaen)\\b", "dabao");
        t = t.replaceAll("\\b(?:likhna hai|likh do|likhiye|likh)\\b", "likho");
        t = t.replaceAll("\\b(?:chalana hai|chala do|chalaiye)\\b", "chalao");
        t = t.replaceAll("\\b(?:dhoondna hai|dhoond do|dhundo|dhundho|dhoondho)\\b", "dhoondo");
        return t.replaceAll("\\s+", " ").trim();
    }

    static Parse parse(String input) {
        String text = normalize(input == null ? "" : input);
        if (text.isEmpty()) return new Parse(List.of(), "What would you like to do?");
        List<Step> steps = new ArrayList<>();
        for (String clause : SPLIT.split(text)) {
            if (clause.isBlank()) continue;
            Step step = clause(clause.trim());
            if (step != null) {
                steps.add(step);
            } else if (!steps.isEmpty() && (last(steps).kind() == Kind.SEARCH || last(steps).kind() == Kind.TYPE)) {
                Step previous = steps.remove(steps.size() - 1);
                steps.add(new Step(previous.kind(), previous.target() + " and " + clause.trim()));
            } else {
                return new Parse(List.of(), "Sorry, I didn't understand \"" + clause.trim() + "\". Try: open YouTube, "
                    + "call 0300 1234567, go back, scroll down, read screen, or tap Settings.");
            }
        }
        return new Parse(List.copyOf(steps), "");
    }

    private static Step last(List<Step> steps) { return steps.get(steps.size() - 1); }

    private static Step clause(String clause) {
        for (Rule rule : RULES) {
            Matcher m = rule.pattern().matcher(clause);
            if (!m.matches()) continue;
            String target = rule.group() == 0 ? "" : m.group(rule.group()).replaceAll("^the ", "").trim();
            if (rule.group() != 0 && target.isEmpty()) continue;
            return new Step(rule.kind(), target);
        }
        return null;
    }

    // ---- Label matching shared by the Guidance and Execution agents ----

    private static final Map<String, List<String>> ALIASES = Map.ofEntries(
        Map.entry("phone", List.of("phone", "dialer", "call")),
        Map.entry("dialer", List.of("phone", "dialer")),
        Map.entry("messages", List.of("messages", "messaging", "sms")),
        Map.entry("message", List.of("messages", "messaging", "sms")),
        Map.entry("sms", List.of("messages", "messaging", "sms")),
        Map.entry("gallery", List.of("gallery", "photos")),
        Map.entry("photos", List.of("photos", "gallery")),
        Map.entry("tasveer", List.of("photos", "gallery")),
        Map.entry("tasveerein", List.of("photos", "gallery")),
        Map.entry("setting", List.of("settings")),
        Map.entry("alarm", List.of("clock", "alarm")),
        Map.entry("ghari", List.of("clock")),
        Map.entry("calc", List.of("calculator")),
        Map.entry("people", List.of("contacts", "people")),
        Map.entry("internet", List.of("chrome", "browser", "internet")),
        Map.entry("browser", List.of("chrome", "browser", "internet")),
        Map.entry("whats app", List.of("whatsapp")),
        Map.entry("playstore", List.of("play store")),
        Map.entry("map", List.of("maps")),
        Map.entry("you tube", List.of("youtube")),
        Map.entry("email", List.of("gmail", "email", "mail")),
        Map.entry("mail", List.of("gmail", "email", "mail"))
    );

    static String clean(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    static List<String> alternatives(String wanted) {
        String key = clean(wanted);
        List<String> out = new ArrayList<>();
        out.add(key);
        for (String alias : ALIASES.getOrDefault(key, List.of())) if (!out.contains(alias)) out.add(alias);
        return out;
    }

    static int score(String wanted, String label) {
        String w = clean(wanted), l = clean(label);
        if (w.isEmpty() || l.isEmpty()) return 0;
        if (l.equals(w)) return 100;
        String wc = w.replace(" ", ""), lc = l.replace(" ", "");
        if (lc.equals(wc)) return 95;
        if (l.startsWith(w + " ")) return 85;
        if ((" " + l + " ").contains(" " + w + " ")) return 75;
        if (lc.startsWith(wc) && wc.length() >= 3) return 70;
        if (lc.contains(wc) && wc.length() >= 3) return 60;
        if (wc.contains(lc) && lc.length() >= 4) return 50;
        int distance = distance(wc, lc);
        return wc.length() >= 3 && distance <= Math.max(1, wc.length() / 4) ? 40 - distance : 0;
    }

    /** Index of the best matching label, or -1. Ties prefer the shorter label. */
    static int best(String wanted, List<String> labels) {
        int bestIndex = -1, bestScore = 0;
        List<String> options = alternatives(wanted);
        for (int i = 0; i < labels.size(); i++) {
            int s = 0;
            for (String option : options) s = Math.max(s, score(option, labels.get(i)));
            if (s > bestScore || (s == bestScore && s > 0 && labels.get(i).length() < labels.get(bestIndex).length())) {
                bestScore = s;
                bestIndex = i;
            }
        }
        return bestIndex;
    }

    static List<String> suggestions(String wanted, Collection<String> labels, int limit) {
        String w = clean(wanted).replace(" ", "");
        return labels.stream().filter(l -> !clean(l).isEmpty() && l.length() <= 40).distinct()
            .sorted(Comparator.comparingInt(l -> distance(w, clean(l).replace(" ", ""))))
            .limit(limit).collect(java.util.stream.Collectors.toList());
    }

    private static final Pattern SENSITIVE = Pattern.compile("\\b(?:send|bhejo|bhej|pay|payment|buy|purchase|order|"
        + "checkout|confirm|delete|remove|uninstall|erase|reset|transfer|submit|book|subscribe|call|dial|share|post|"
        + "publish|sign out|log out|logout|accept|agree|allow|install|format|factory)\\b");

    /** Buttons Dost highlights but never presses: the user stays in charge of irreversible actions. */
    static boolean sensitive(String label) {
        return SENSITIVE.matcher(clean(label)).find();
    }

    static int distance(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] swap = prev; prev = cur; cur = swap;
        }
        return prev[b.length()];
    }
}
