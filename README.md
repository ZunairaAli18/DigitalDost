# DigitalDost

An Android companion for practicing appointment booking. Demo Mode uses a simulated portal with no real appointments, accounts, or cross-app screen access.

## Build and run

Use JDK 17 and Android SDK Platform 36 with Build Tools 35.0.0. Set JAVA_HOME and ANDROID_HOME, or open this folder in Android Studio and configure its SDK and Gradle JDK. The Gradle wrapper downloads Gradle 8.13.

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
adb devices -l
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n org.digitaldost/.MainActivity
```

On Windows, the verified SDK-only build is also available with `pwsh -File build-apk.ps1`. It writes `build/direct-apk/DigitalDost-debug.apk` and uses the JDK tools on PATH.

For macOS or Linux, run `sh gradlew` in place of `.\gradlew.bat`. Once installed, booking and typed assistance work offline. Voice input delegates to Android's available recognizer and requests offline recognition. Read aloud uses an installed offline English voice if one is available.

## Repeat the demo

1. Open **Demo settings > Reset demo** and choose **Run A**. Open **Ask Dost** and enter **Mujhe next week subah ki appointment chahiye.** or use the example request.
2. Choose **Show me** to see the live slot label. Choose **Do this step > Decline** and check that the picker has no selected slot. Try again, choose **Stop**, and check that the proposal disappears and the picker remains unchanged.
3. Ask the same request again. Choose **Do this step > Approve selection**. Check that the portal shows the selected slot and Dost reports its verified selection. Choose **Continue to details > Use sample details > Review appointment**. Review the displayed details and press **Confirm booking** yourself. The portal shows a demo reference.
4. Reset and choose **Run B**. Use the same request and repeat through **Review appointment**. The portal returns to the picker with a slot error and saved details. Dost lists the available afternoon slots and asks whether another time or date works.
5. Select an available afternoon slot yourself, or reply **afternoon** and approve the proposed selection. Choose **Continue to details** and verify the sample entries remain populated. Review and confirm the appointment yourself.

Use **Demo settings** to toggle speech, text size, step length, mascot visibility, or the developer trace. **Open help** remains available when the mascot is hidden. **Let me try** suppresses next-step coaching while leaving portal errors visible. **Close help** returns to the portal and clears any open approval.

## Architecture

| Agent | Input | Output |
| --- | --- | --- |
| Intent | Typed or transcribed English or Roman Urdu text and previous goal | Appointment goal for the demo's next-week date range or a time preference question |
| Screen Understanding | Active portal adapter | Revision, page, current controls and labels, options, field values, error and reference |
| Guidance | Goal and current observation | One instruction, a target ID for highlighting and whether selection can be delegated |
| Execution | Proposed control ID, exact label, revision and user approval | One guarded slot selection and an outcome verified against a fresh observation |
| Recovery | Current observation, goal, guidance result and last execution outcome | Live alternatives, an explanation or a preference question |

The Activity handles input and presents the shared `Dost` session. `Dost` runs the agents synchronously and reads the portal after navigation and before and after delegated execution. A proposal is single-use and bound to a screen revision. Only the Android portal button invokes confirmation. The demo trace includes simulated control labels, agent decisions and approval status. It omits form values and raw requests. Form values live in process memory.

The baseline references are [PockoBots](https://github.com/AliSharjeell/PockoBots) and [Google ARTEMIS](https://github.com/google/artemis). PockoBots' `MobileOverlayService` supplies its floating UI. Its TypeScript bridge in `backend/src/artemis.ts` observes a screen and dispatches screen-scoped actions through the vendored ARTEMIS accessibility helper. DigitalDost reuses PockoBots' Gradle wrapper files and follows the bridge's observation and screen-scoped action pattern through `Dost.ScreenPort`. The demo adapter reads only the in-app portal and supports only slot selection for delegated execution. The upstream runtime and accessibility helper are not packaged. ARTEMIS' desktop device workflow uses an authorized ADB target. License copies are in `notices/`.

The interface uses a warm paper background, dark green controls, Android system typography, and an original amber speech-bubble mascot. Controls are stacked vertically and scaled with system text settings.
