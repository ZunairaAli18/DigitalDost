# DigitalDost verification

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
