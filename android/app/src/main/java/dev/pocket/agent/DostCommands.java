package dev.pocket.agent;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Offline Intent Agent and label matching for system-wide Dost (ported from DigitalDost fb6d47c).
 * Pure Java (no Android imports) so it runs offline with zero latency and can be verified on the JVM.
 */
public final class DostCommands {
    public enum Kind {
        OPEN_APP, CALL, BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, SCROLL_DOWN, SCROLL_UP,
        READ_SCREEN, TAP, TYPE, SEARCH, SHOW, HELP, STOP
    }

    public static final class Step {
        private final Kind kind;
        private final String target;

        public Step(Kind kind, String target) {
            this.kind = kind;
            this.target = target == null ? "" : target;
        }

        public Kind kind() { return kind; }
        public String target() { return target; }

        /** Steps that only look at the screen run without approval. */
        public boolean readOnly() {
            return kind == Kind.READ_SCREEN || kind == Kind.SHOW || kind == Kind.HELP || kind == Kind.STOP;
        }

        /** Steps whose target depends on the screen the user approved. */
        public boolean needsCurrentScreen() {
            return kind == Kind.TAP || kind == Kind.TYPE || kind == Kind.SEARCH
                || kind == Kind.SCROLL_DOWN || kind == Kind.SCROLL_UP;
        }

        public String describe() {
            switch (kind) {
                case OPEN_APP: return "Open " + target;
                case CALL: return "Open the dialer for " + target + " (you press Call)";
                case BACK: return "Go back";
                case HOME: return "Go to the home screen";
                case RECENTS: return "Show recent apps";
                case NOTIFICATIONS: return "Open notifications";
                case QUICK_SETTINGS: return "Open quick settings";
                case SCROLL_DOWN: return "Scroll down";
                case SCROLL_UP: return "Scroll up";
                case READ_SCREEN: return "Read the screen";
                case TAP: return "Tap \"" + target + "\"";
                case TYPE: return "Type \"" + target + "\"";
                case SEARCH: return "Search for \"" + target + "\"";
                case SHOW: return "Show where \"" + target + "\" is";
                case HELP: return "Explain what I can do";
                case STOP: return "Stop";
                default: return target;
            }
        }

        @Override public String toString() { return kind + "(" + target + ")"; }
    }

    public static final class Parse {
        private final List<Step> steps;
        private final String question;

        public Parse(List<Step> steps, String question) {
            this.steps = steps;
            this.question = question == null ? "" : question;
        }

        public List<Step> steps() { return steps; }
        public String question() { return question; }
    }

    public static final String HELP_TEXT = "Offline Dost can open an app (\"open YouTube\" or \"YouTube kholo\"), call someone "
        + "(\"call Ammi\" or \"Ammi ko call karo\"), go back or home, scroll up or down, read the screen, show where a button is, "
        + "tap a safe button, type text, or search. Join steps with \"and\" or \"phir\". "
        + "Dost always leaves sending, paying, deleting, calling, and confirming to you.";

    private static final class Rule {
        final Pattern pattern;
        final Kind kind;
        final int group;
        Rule(Pattern pattern, Kind kind, int group) { this.pattern = pattern; this.kind = kind; this.group = group; }
    }

    private static Rule rule(String regex, Kind kind, int group) {
        return new Rule(Pattern.compile("^(?:" + regex + ")$"), kind, group);
    }

    private static final List<Rule> RULES = Arrays.asList(
        rule("stop|ruk jao|ruko|bas|bas karo|cancel", Kind.STOP, 0),
        rule("help|madad|madad karo|what can you do|kya kar sakte ho|commands", Kind.HELP, 0),
        rule("(?:go )?back|back jao|wapas(?: jao| chalo)?|peeche(?: jao| chalo)?|previous screen", Kind.BACK, 0),
        rule("(?:go )?home(?: screen)?|(?:go to|open) (?:the )?home screen|home(?: screen)? (?:par|pe|per) (?:jao|chalo)", Kind.HOME, 0),
        rule("(?:show |open )?recents?(?: apps?)?(?: dikhao| kholo)?", Kind.RECENTS, 0),
        rule("(?:show |open )?notifications?(?: dikhao| kholo)?", Kind.NOTIFICATIONS, 0),
        rule("(?:show |open )?quick settings(?: dikhao| kholo)?", Kind.QUICK_SETTINGS, 0),
        rule("scroll(?: down)?|swipe up|next page|aage(?: karo)?|(?:scroll )?(?:neeche|niche)(?: scroll)?(?: karo| jao)?", Kind.SCROLL_DOWN, 0),
        rule("scroll up|swipe down|(?:scroll )?(?:upar|oopar|ooper)(?: scroll)?(?: karo| jao)?", Kind.SCROLL_UP, 0),
        rule("read(?: (?:the|this|my))?(?: screen| page| it| this)?|what(?:s| is) on (?:the |my )?screen"
            + "|screen (?:parho|padho|parh ke sunao|padh ke sunao)|kya likha hai|(?:parh|padh) ke sunao", Kind.READ_SCREEN, 0),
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

    private DostCommands() {}

    public static String normalize(String input) {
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

    public static Parse parse(String input) {
        String text = normalize(input == null ? "" : input);
        if (text.isEmpty()) return new Parse(Collections.emptyList(), "What would you like to do?");
        List<Step> steps = new ArrayList<>();
        for (String clause : SPLIT.split(text)) {
            if (clause.trim().isEmpty()) continue;
            Step step = clause(clause.trim());
            if (step != null) {
                steps.add(step);
            } else if (!steps.isEmpty() && (last(steps).kind() == Kind.SEARCH || last(steps).kind() == Kind.TYPE)) {
                Step previous = steps.remove(steps.size() - 1);
                steps.add(new Step(previous.kind(), previous.target() + " and " + clause.trim()));
            } else {
                return new Parse(Collections.emptyList(), "Sorry, I didn't understand \"" + clause.trim() + "\". Try: open YouTube, "
                    + "call 0300 1234567, go back, scroll down, read screen, or tap Settings.");
            }
        }
        return new Parse(Collections.unmodifiableList(steps), "");
    }

    private static Step last(List<Step> steps) { return steps.get(steps.size() - 1); }

    private static Step clause(String clause) {
        for (Rule rule : RULES) {
            Matcher m = rule.pattern.matcher(clause);
            if (!m.matches()) continue;
            String target = rule.group == 0 ? "" : m.group(rule.group).replaceAll("^the ", "").trim();
            if (rule.group != 0 && target.isEmpty()) continue;
            return new Step(rule.kind, target);
        }
        return null;
    }

    // ---- Label matching shared by Guidance and Execution ----

    private static final Map<String, List<String>> ALIASES = buildAliases();

    private static Map<String, List<String>> buildAliases() {
        Map<String, List<String>> m = new HashMap<>();
        m.put("phone", Arrays.asList("phone", "dialer", "call"));
        m.put("dialer", Arrays.asList("phone", "dialer"));
        m.put("messages", Arrays.asList("messages", "messaging", "sms"));
        m.put("message", Arrays.asList("messages", "messaging", "sms"));
        m.put("sms", Arrays.asList("messages", "messaging", "sms"));
        m.put("gallery", Arrays.asList("gallery", "photos"));
        m.put("photos", Arrays.asList("photos", "gallery"));
        m.put("tasveer", Arrays.asList("photos", "gallery"));
        m.put("tasveerein", Arrays.asList("photos", "gallery"));
        m.put("setting", Collections.singletonList("settings"));
        m.put("alarm", Arrays.asList("clock", "alarm"));
        m.put("ghari", Collections.singletonList("clock"));
        m.put("calc", Collections.singletonList("calculator"));
        m.put("people", Arrays.asList("contacts", "people"));
        m.put("internet", Arrays.asList("chrome", "browser", "internet"));
        m.put("browser", Arrays.asList("chrome", "browser", "internet"));
        m.put("whats app", Collections.singletonList("whatsapp"));
        m.put("playstore", Collections.singletonList("play store"));
        m.put("map", Collections.singletonList("maps"));
        m.put("you tube", Collections.singletonList("youtube"));
        m.put("email", Arrays.asList("gmail", "email", "mail"));
        m.put("mail", Arrays.asList("gmail", "email", "mail"));
        return Collections.unmodifiableMap(m);
    }

    public static String clean(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    public static List<String> alternatives(String wanted) {
        String key = clean(wanted);
        List<String> out = new ArrayList<>();
        out.add(key);
        List<String> extra = ALIASES.get(key);
        if (extra != null) for (String alias : extra) if (!out.contains(alias)) out.add(alias);
        return out;
    }

    public static int score(String wanted, String label) {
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
        int dist = distance(wc, lc);
        return wc.length() >= 3 && dist <= Math.max(1, wc.length() / 4) ? 40 - dist : 0;
    }

    /** Index of the best matching label, or -1. Ties prefer the shorter label. */
    public static int best(String wanted, List<String> labels) {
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

    public static List<String> suggestions(String wanted, Collection<String> labels, int limit) {
        String w = clean(wanted).replace(" ", "");
        List<String> unique = new ArrayList<>();
        for (String l : labels) {
            if (l != null && !clean(l).isEmpty() && l.length() <= 40 && !unique.contains(l)) unique.add(l);
        }
        unique.sort(Comparator.comparingInt(l -> distance(w, clean(l).replace(" ", ""))));
        return unique.size() > limit ? unique.subList(0, limit) : unique;
    }

    private static final Pattern SENSITIVE = Pattern.compile("\\b(?:send|bhejo|bhej|pay|payment|buy|purchase|order|"
        + "checkout|confirm|delete|remove|uninstall|erase|reset|transfer|submit|book|subscribe|call|dial|share|post|"
        + "publish|sign out|log out|logout|accept|agree|allow|install|format|factory)\\b");

    /** Buttons Dost highlights but never presses: the user stays in charge of irreversible actions. */
    public static boolean sensitive(String label) {
        return SENSITIVE.matcher(clean(label)).find();
    }

    public static int distance(String a, String b) {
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
