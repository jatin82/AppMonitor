# AppMonitor

A native Kotlin app for personal Android phones (Android 10 or newer). Choose launchable apps and give each a daily allowance in minutes. Time adds up across visits **only while monitoring is on, the screen is on, and the phone is unlocked**. Allowances reset at local midnight.

## Run

Open the project in Android Studio with JDK 17 and Android SDK Platform 36. To build and run the unit tests on Windows:

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```

Install the debug build on a connected test device with `.\gradlew.bat :app:installDebug`. Since `MainActivity` omits the launcher intent filter, open it via ADB or another app:

```powershell
adb -s 192.168.137.4:34783 shell am start -n dev.appmonitor/.MainActivity
```

(Replace the device serial or omit `-s <serial>` if only one device is connected.)

Enter the configured admin password to open AppMonitor. The controls lock again when you leave the app, including to visit system Settings. Rotating the screen does not end an unlocked session. The app verifies the password locally against a fixed salted hash; the plaintext password is not bundled. Locking does not stop monitoring.

While monitoring is active, expand the notification and tap **Stop monitoring** to open the password screen. After unlocking, tap **Stop monitoring** in the app to confirm. Opening or dismissing the prompt does not stop the service, and tapping the notification body does not open the app.

1. In AppMonitor, enable **Usage access**, **Display over other apps**, and **Notifications**, including the **App monitoring** channel.
2. **Settings** and **Play Store** are locked by default under **Locked apps** once monitoring starts. Toggle either switch off inside AppMonitor to unlock it (even while monitoring is running).
3. Monitoring is enabled by default and starts when you return to AppMonitor with all required access granted. To set daily allowances, stop monitoring, tap **No limit** beside an app, enter its allowance and save, then tap **Start monitoring**.
4. Use a limited app until time runs out, or open a locked app. The blocking screen offers **Go Home**. Other apps are unaffected; returning to a blocked app shows the screen again.
5. **Stop monitoring** in AppMonitor removes the screen and pauses accounting until you tap **Start monitoring** or restart the phone. Every phone restart re-enables monitoring, even if you stopped it previously; the foreground service starts after the first device unlock. Required access and at least one locked app or daily limit are still needed. Open AppMonitor at least once after installation so Android can deliver boot broadcasts. Stop before editing daily allowances.

AppMonitor syncs control flags (`monitor`, `settings`, `playStore`) and per-app `apps` entries (`used` and `threshold` in minutes, keyed by app display name) to `am_<ModelName>.json` under `parent=device`: it POSTs updates whenever you change controls or limits in the app and periodically every 1 hour while the foreground service is running, and polls GET on app open and every 30 seconds while the foreground service is running. AppMonitor does not request Accessibility access, device ownership, or broad package visibility. Home, phone handlers, and AppMonitor itself are excluded from locking and limits; Settings is excluded from daily limits and controlled via **Locked apps**.

## Enforcement limits

This is a user-controlled screen-time aid, not OS-level suspension. Android can delay usage events, and apps such as banking apps can hide third-party overlays. Ambiguous multi-window use is not charged or blocked. Monitoring restarts after reboot, but not automatically after process termination. Force-stopping the app or manufacturer background/autostart restrictions can prevent reboot startup; reopen AppMonitor and allow autostart in device settings if needed. Explicit Stop saves current usage; an abrupt process kill can lose the last checkpoint (normally a few seconds).

On Android 14+ the app declares a `specialUse` foreground service. Google Play distribution requires review of that use case.
