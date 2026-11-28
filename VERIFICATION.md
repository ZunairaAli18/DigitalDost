# DigitalDost verification

## System-wide Dost (November 28, 2026)

- The JVM checks pass: `CommandChecks` covers 30 English and Roman Urdu phrases, chaining, app matching with aliases and typos, and the list of buttons Dost will not press. `DemoChecks` still passes. Run them with:

```powershell
javac --release 17 -d build/checks app/src/main/java/org/digitaldost/Commands.java app/src/main/java/org/digitaldost/Portal.java app/src/main/java/org/digitaldost/Dost.java verification/CommandChecks.java verification/DemoChecks.java
java -cp build/checks org.digitaldost.CommandChecks
```

- Gradle `:app:assembleDebug :app:lintDebug` succeeds with JDK 17, with no lint errors. The build used JDK 17 because Android Studio's bundled JDK 25 cannot run Gradle 8.13. On this Windows host, Java also needed `-Djdk.net.unixdomain.tmpdir` pointed at a short folder.
- Emulator results (API 37 Medium Phone, typed requests driven through the panel with adb):
  - The service bound (`Service | connected`) and the mascot drew over the launcher, YouTube and the dialer.
  - `YouTube kholo phir cats search karo` produced a two-step plan. After one approval, Dost opened YouTube, found its Search button, typed "cats" and submitted it. Each step passed verification against the live screen.
  - On a first launch, YouTube's "Allow notifications?" dialog blocked the app. Dost reported the question and halted for the user to answer instead of claiming success.
  - `screen parho` read the YouTube screen with nested duplicates removed. `accessibility player kahan hai` outlined the label in the right place and reported "near the top on the left".
  - Back, through a plan, returned to the previous YouTube screen. The verified result came from a fresh screen reading.
  - `call 0300 1234567` opened the dialer with the number filled in. `Call dabao` outlined the green Call button, moved the panel to the top so the button stayed reachable, and asked the user to press it. No call was started.
  - Stop cleared a pending "go home" plan, and the dialer stayed in front.
- Bugs found during the emulator run, now fixed:
  - Dost read its own panel when an app window's contents were unavailable.
  - Picture-in-picture players were taken for the foreground app.
  - The panel kept input focus, so Back went to Dost instead of the app, and global actions were not checked against the screen.
  - "Call dabao" parsed as calling someone named "dabao".
  - A hardware Enter submitted the request twice.
  - Long screen readings pushed the panel's buttons out of view.
- Not yet verified on a device:
  - typing into a third-party text box (only typing into YouTube search was exercised)
  - dialing by contact name
  - voice input (the emulator has no working microphone; the recognizer returned an error)
  - TalkBack navigation of the overlay
  - the largest system font size
  - restricted-settings prompts for sideloaded installs on Android 13+

## Simulated booking and consent

The JVM verification compiled the portal, agents and checks with `javac --release 17 -Xlint:all` and passed using the installed JDK. It exercised both runs using the same Roman Urdu request, verified the proposed label against the visible slot, and confirmed that the result appeared only after the user-side confirmation action. It also checked preserved details and live alternatives during recovery, decline, Stop, and stale approval.

```powershell
New-Item -ItemType Directory -Force build/demo-checks | Out-Null
javac --release 17 -Xlint:all -d build/demo-checks app/src/main/java/org/digitaldost/Portal.java app/src/main/java/org/digitaldost/Dost.java verification/DemoChecks.java
java -cp build/demo-checks org.digitaldost.DemoChecks
```

## PockoBots baseline

The reviewed PockoBots revision was `aee24d0ac1f57a1b532f7790dac2d6fa9e0e83a1`. The reviewed ARTEMIS revision was `351ca8422f7b5b54e80a9c1ce03a222e02415b6b`.

The upstream Gradle wrapper downloaded Gradle 8.13. The build stopped at Gradle script loading with `Unsupported class file major version 69` under the host JDK 25. The source build documents JDK 17, Android SDK 36, NDK 27.2.12479018 and an ABI-specific packaged Linux runtime. The fresh checkout lacked that runtime. A second attempt with JDK 17 and SDK 36 in offline mode stopped because PockoBots uses Android Gradle Plugin 8.13.0 and it was absent from the local cache. The baseline was never launched.

## Android build and device availability

Gradle completed `:app:assembleDebug :app:lintDebug` with JDK 17 and Android SDK 36. Android lint reported zero errors and four warnings. The Gradle APK passed v2 signature and alignment checks.

The SDK-only build compiled the Android Activity against Platform 36, generated DEX, packaged the manifest, aligned the APK and signed it with a debug key. Android Build Tools 35.0.0 verified the v2 and v3 signatures. APK metadata identifies `org.digitaldost.MainActivity` as its launcher. ADB started and returned an empty device list on both checks. ARTEMIS device execution was therefore unavailable.

## Checks pending on Android

Run both booking scenarios on an authorized phone or emulator with TalkBack enabled. Navigate by swiping through controls, use exact text labels to find each target, and check that successive screens and the error have meaningful reading order. Repeat at the largest system font size. Check that approval buttons, Stop, Back, form fields and final confirmation remain reachable and that text wraps. Test voice input and Read aloud with suitable Android services installed.
