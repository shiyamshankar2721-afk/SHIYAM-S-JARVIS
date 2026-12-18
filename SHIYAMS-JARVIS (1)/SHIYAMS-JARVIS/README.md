# SHIYAM'S JARVIS

Kotlin Android voice assistant. Say **“Jarvis”**, wait for “Yes, I'm listening”, then speak a command.

- **Wake word:** offline, using [Vosk](https://alphacephei.com/vosk/) (no Picovoice/Porcupine account needed). The small English model (~40 MB) downloads once on first activation.
- **Commands:** Android `SpeechRecognizer` converts speech to text; replies are spoken with Android TextToSpeech.
- **Phone control:** flashlight on/off, media volume, battery level, time/date, alarms, YouTube search, WhatsApp composer, navigation, camera, Settings, Calendar (open / new event), Clock.
- **AI:** anything that is not a phone command is answered by Gemini 2.5 Flash.
- **Live UI:** the app shows the current status, what you said and what JARVIS answered.

## 1. Upload to GitHub

1. Create a new repository on GitHub (empty, no README).
2. Unzip this project and push **the contents of the `SHIYAMS-JARVIS` folder** (so `settings.gradle.kts` is at the repo root):
   ```bash
   git init
   git add .
   git commit -m "SHIYAM'S JARVIS"
   git branch -M main
   git remote add origin https://github.com/<you>/<repo>.git
   git push -u origin main
   ```
3. (Optional, for AI answers) In the repo go to **Settings → Secrets and variables → Actions → New repository secret**, name it `JARVIS_GEMINI_API_KEY` and paste your Gemini key from <https://aistudio.google.com/apikey>.
4. Open the **Actions** tab → *Build JARVIS debug APK*. When it finishes, download `shiyams-jarvis-debug-apk` and install the APK on your phone.

If you add the secret after the first build, re-run the workflow — the key is baked in at build time.

## 2. Build locally (optional)

Open the folder in Android Studio (JDK 17, Android SDK 35). To enable Gemini, add to `~/.gradle/gradle.properties`:

```properties
JARVIS_GEMINI_API_KEY=YOUR_GEMINI_API_KEY
```

Then run `:app:assembleDebug`. (No Gradle wrapper jar is included; Android Studio uses the version in `gradle/wrapper/gradle-wrapper.properties`, or run `gradle wrapper` once if you want `./gradlew`.)

## 3. First use on the phone

1. Open the app, tap **ACTIVATE**, grant microphone (and notification) permission.
2. Keep internet on until the status leaves “DOWNLOADING VOICE MODEL” (first run only).
3. When it says **LISTENING FOR ‘JARVIS’**, say “Jarvis …” and give a command, e.g. “set alarm for 6:30 AM”, “flashlight on”, “play lo-fi music on YouTube”, “what is the capital of France”.
4. Say “go to sleep”, press **STOP**, or use the notification's Stop button to end it.

### Opening apps from the background

Android blocks apps from opening other apps while they are in the background.

- **Android 10–14:** tap **ALLOW PHONE CONTROL (DISPLAY OVER APPS)** in the app once and enable it; JARVIS can then open apps/screens by voice.
- **Android 15+ (and if you skip the permission):** JARVIS shows a notification (“Tap to continue”) for actions that open another app. Actions that need no screen — flashlight, volume, battery, time/date, and Gemini answers — always work hands-free.
- If the app is on screen, everything opens directly.

## Control other apps by voice

JARVIS keeps listening while other apps are open. To let it act inside them, tap **ENABLE APP CONTROL (ACCESSIBILITY)** in the app and switch on *SHIYAM'S JARVIS*. On Android 13+ you may first need: phone **Settings → Apps → SHIYAM'S JARVIS → ⋮ (top right) → Allow restricted settings**.

Examples: “Jarvis, open Instagram” · “go back” · “go home” · “scroll down” · “tap Search” · “type hello” · “recent apps” · “take a screenshot” · “lock the screen”.
For safety JARVIS refuses to tap items such as pay, buy, transfer or delete. Some apps (banking, password screens) block accessibility control on purpose.

## Animated home screen

The static wallpaper is replaced by `HoloSuitView`: an original blue holographic armor built from 20 pieces that fly in along glowing beams, lock together, then power up. The sound effects (whooshes, metal snaps, power-up sweep, boom) are synthesized in `SuitSound.kt`, so no audio or video files are needed. It plays each time the app opens. **Tap** the screen to replay it, **long-press** to mute or unmute. Put `HoloSuitView.kt` and `SuitSound.kt` next to the other Kotlin files; the old `shiyams_jarvis_wallpaper` drawable is no longer used and can stay or be deleted.

## Notes and limitations

- Phones from some brands (Xiaomi, Oppo, Vivo, Samsung, OnePlus…) kill background services aggressively. Set the app's battery usage to **Unrestricted/No restrictions** for reliable always-listening.
- The microphone is only active while the foreground-service notification is visible. Android 14+ requires starting it from the visible app.
- WhatsApp opens the composer; you pick the contact and press Send. Calendar events open the system form for you to save.
- The command-recognition step uses the phone's speech service and may need internet.
- The Gemini key is compiled into the APK, so do not publish or share the APK if the key is private. Use a key restricted to the Generative Language API and rotate it if exposed.
- Debug builds only. The project was reviewed statically but not compiled or device-tested in the environment where it was prepared — run the GitHub Action once and test on your phone.
