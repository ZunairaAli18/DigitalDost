# Build, Run & Testing Guide — DigitalDost

## Prerequisites
- **Node.js** 22.19+
- **JDK 17** (required by Gradle 8.13)
- **Android SDK** Platform 36 & **NDK** `27.2.12479018`
- Packaged Linux runtime archives in `android/app/src/main/assets/runtime/{x86_64,arm64-v8a}.zip` and `android/app/src/main/jniLibs/` (generated via `python3 runtime/package.py` or copied from an existing PockoBots build environment).

## 1. Install, Typecheck & Run Automated 5-Agent Tests

```powershell
npm ci
npm run check
npm run test:dost
```

`npm run test:dost` verifies:
- English & Roman Urdu intent parsing (including clarifying questions when timeframe or time preference is missing)
- Run A (Happy Path) end-to-end progression and hard safety block on `Confirm Booking`
- Run B (Slot Conflict & Recovery) preserving entered patient details and branching when no morning slots remain
- Decline leaving state unchanged, Stop clearing pending approval, and Staleness Guard invalidating approval on live screen mutation
- ARTEMIS accessibility observation extraction and `/api/dost/*` Express API routes

## 2. Build the Android APK (with ARTEMIS Screen Guide)

```powershell
$env:JAVA_HOME = 'C:\tmp\pocket-runtime-research\jdk17\jdk-17.0.20.1+1'
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"

# For x86_64 Android emulator:
.\android\gradlew.bat -p android --no-daemon :app:assembleDebug -PruntimeAbi=x86_64 -PenableMobileUse

# For ARM64 physical phone:
.\android\gradlew.bat -p android --no-daemon :app:assembleDebug -PruntimeAbi=arm64-v8a -PenableMobileUse
```

Output APK: `android/app/build/outputs/apk/debug/app-debug.apk`.

## 3. Install & Launch on the Android Emulator

```powershell
# Boot Pixel_10_Pro_XL in 4 KB page mode (preserves user data):
powershell -ExecutionPolicy Bypass -File .\scripts\start-pixel-dev.ps1 -Visible

# Install & launch DigitalDost:
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb -s emulator-5554 install -r .\android\app\build\outputs\apk\debug\app-debug.apk
& $adb -s emulator-5554 shell am start --display 0 -n dev.pocket.agent/dev.pocket.agent.BotsActivity
```

## 4. Configure BYOK / BYOS & Permissions
1. Open the **Settings** tab in the bottom glass dock.
2. **BYOK:** Tap **Bring your own key**, choose OpenAI Compatible or Anthropic Compatible, enter your Base URL, API key, and model name, then tap **Save settings** and **Test API**.
3. **BYOS:** Tap **Bring your own subscription** to install and sign in to a supported vendor CLI.
4. **Permissions:** Tap **Permissions & background** to enable **Floating Dost Pill (Display over apps)** and **Screen Guide (ARTEMIS Accessibility)**.
5. **Accessibility:** Tap **Accessibility & Companion** to toggle **Read aloud**, **Larger text**, **One step at a time**, and optional **Developer trace**.

## 5. Live End-to-End Testing with the Localhost Appointment Portal

DigitalDost contains **no in-app simulated demo mode or fake portal**. To test live cross-app assistance in Chrome with the Floating Dost Pill over real web pages:

```powershell
# Terminal 1: Start the standalone localhost appointment portal (http://127.0.0.1:4173)
npm run test:portal

# Terminal 2: Forward port 4173 into the Android emulator
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -s emulator-5554 reverse tcp:4173 tcp:4173
```

Then on the emulator:
1. In **DigitalDost**, tap **Open Floating Pill** at the front of the app.
2. Open **Chrome** on the emulator and navigate to `http://127.0.0.1:4173/?scenario=a` (Run A) or `http://127.0.0.1:4173/?scenario=b` (Run B). Use the top buttons on the webpage to reset Run A or Run B anytime.
3. Expand the **Floating Dost Pill** and enter `"Mujhe next week subah ki appointment chahiye."` (or English equivalent).
4. **Run A (Happy Path):** Verify `Show me` names the exact visible morning slot label, switch to `Do this step`, tap **Approve** to select the slot and continue, fill details, review, and tap **Confirm Booking** yourself—only after confirmation + reference number appear does Dost report booking confirmed.
5. **Run B (Conflict & Recovery):** Reset Run B on the webpage, pick a morning slot, enter patient details, and tap **Review Appointment**. The portal returns to the picker with an unavailable-slot alert and saved details; Dost's Recovery Agent preserves entered details and asks whether an available afternoon slot works.
6. **Decline Test:** In `Do this step`, tap **Decline** on a proposed action and verify the webpage remains untouched and `Developer trace` logs `approval=declined`.
7. **Stop Test:** While an approval prompt is open, tap **Stop** (red button) and verify the pending approval clears immediately and screen inspection halts.
