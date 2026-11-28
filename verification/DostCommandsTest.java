package dev.pocket.agent;

import java.util.Arrays;
import java.util.List;
import static dev.pocket.agent.DostCommands.Kind.*;

/** JVM verification checks for offline English & Roman Urdu DostCommands (ported from fb6d47c). */
public final class DostCommandsTest {
    public static void main(String[] args) {
        expect("open YouTube", OPEN_APP, "youtube");
        expect("YouTube kholo", OPEN_APP, "youtube");
        expect("mujhe whatsapp kholna hai", OPEN_APP, "whatsapp");
        expect("Dost, please open the settings app", OPEN_APP, "settings");
        expect("phone kholo", OPEN_APP, "phone");
        expect("call 0300 1234567", CALL, "0300 1234567");
        expect("Ammi ko call karo", CALL, "ammi");
        expect("mujhe abbu ko phone karna hai", CALL, "abbu");
        expect("go back", BACK, "");
        expect("wapas jao", BACK, "");
        expect("home", HOME, "");
        expect("home pe jao", HOME, "");
        expect("scroll down", SCROLL_DOWN, "");
        expect("neeche karo", SCROLL_DOWN, "");
        expect("upar scroll karo", SCROLL_UP, "");
        expect("read screen", READ_SCREEN, "");
        expect("screen parho", READ_SCREEN, "");
        expect("kya likha hai?", READ_SCREEN, "");
        expect("tap Sign in", TAP, "sign in");
        expect("Send dabao", TAP, "send");
        expect("Call dabao", TAP, "call");
        expect("call button kahan hai", SHOW, "call button");
        expect("type hello there", TYPE, "hello there");
        expect("search for cats", SEARCH, "cats");
        expect("where is the menu button", SHOW, "menu");
        expect("settings kahan hai", SHOW, "settings");
        expect("open notifications", NOTIFICATIONS, "");
        expect("recent apps", RECENTS, "");
        expect("help", HELP, "");
        expect("ruk jao", STOP, "");

        List<DostCommands.Step> chain = DostCommands.parse("YouTube kholo phir cats search karo").steps();
        check(chain.size() == 2 && chain.get(0).kind() == OPEN_APP && chain.get(1).kind() == SEARCH
            && chain.get(1).target().equals("cats"), "chained Roman Urdu plan");
        List<DostCommands.Step> merged = DostCommands.parse("open youtube and search cats and dogs").steps();
        check(merged.size() == 2 && merged.get(1).target().equals("cats and dogs"), "search text keeps 'and'");
        check(DostCommands.parse("blorf").steps().isEmpty() && !DostCommands.parse("blorf").question().isEmpty(),
            "unknown request asks instead of guessing");
        check(DostCommands.parse("tap Settings").steps().get(0).needsCurrentScreen(), "tap is bound to approved screen");
        check(!DostCommands.parse("open YouTube").steps().get(0).readOnly(), "opening an app needs approval");
        check(DostCommands.parse("read screen").steps().get(0).readOnly(), "reading runs without approval");

        List<String> apps = Arrays.asList("Camera", "Chrome", "Clock", "Phone", "Photos", "Settings", "YouTube", "YouTube Music");
        check(apps.get(DostCommands.best("youtube", apps)).equals("YouTube"), "exact app wins over longer label");
        check(apps.get(DostCommands.best("you tube", apps)).equals("YouTube"), "spacing tolerated");
        check(apps.get(DostCommands.best("gallery", apps)).equals("Photos"), "gallery alias finds Photos");
        check(apps.get(DostCommands.best("setings", apps)).equals("Settings"), "small typo tolerated");
        check(apps.get(DostCommands.best("dialer", apps)).equals("Phone"), "dialer alias finds Phone");
        check(DostCommands.best("banking", apps) == -1, "no false match");

        check(DostCommands.sensitive("Send") && DostCommands.sensitive("Pay now") && DostCommands.sensitive("Delete message")
            && DostCommands.sensitive("Confirm booking") && DostCommands.sensitive("Call"), "irreversible actions flagged");
        check(!DostCommands.sensitive("Search") && !DostCommands.sensitive("Settings") && !DostCommands.sensitive("Next"),
            "ordinary navigation not flagged");

        System.out.println("PASS: 30+ offline English & Roman Urdu commands, chaining, alias/typo matching, and safety rules.");
    }

    private static void expect(String input, DostCommands.Kind kind, String target) {
        DostCommands.Parse p = DostCommands.parse(input);
        check(p.steps().size() == 1, "one step for: " + input + " -> " + p.steps());
        DostCommands.Step s = p.steps().get(0);
        check(s.kind() == kind && s.target().equals(target), input + " -> " + s);
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
