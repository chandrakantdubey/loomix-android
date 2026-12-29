# Loomix setup

Loomix needs Android 8.0 or newer and your own Sarvam API key. Live requests can incur [usage charges](https://www.sarvam.ai/api-pricing).

## Use the app

1. Install the APK from the [releases page](https://github.com/chandrakantdubey/loomix-android/releases/latest).
2. Open Loomix and tap **Add your Sarvam key**. Paste the key and tap **Save and connect**. Loomix checks it with Sarvam, then encrypts it with an Android Keystore key. Replace or remove it any time in **Settings**.
3. Tap the microphone and talk, or choose a rehearsal on the home screen. Tap **End** to get spoken coaching.

An invalid key shows "Sarvam denied access". An empty balance shows a credits message.

## Build from source

Use JDK 17, Android SDK Platform 35, Build Tools 34.0.0 and platform tools. Set `ANDROID_HOME`. Run from the repository root. Tests use synthetic inputs and need no credentials.

```sh
./gradlew --max-workers=2 :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The debug build installs as `app.loomix.debug` beside a release install. `./gradlew :app:assembleRelease` builds a release APK. It is signed when these environment variables point to your own keystore, and unsigned otherwise:

```sh
export LOOMIX_KEYSTORE=/path/to/keystore.jks LOOMIX_STORE_PASSWORD=... LOOMIX_KEY_ALIAS=... LOOMIX_KEY_PASSWORD=...
```

`./gradlew :app:connectedDebugAndroidTest` runs audio playback checks with silent PCM on a USB test phone. It can replace the installed debug app, so use a disposable install.

## Tools

In **Settings**, choose **Enable tools** so Sarvam 105B can request one action per turn: a calculation, a checklist or a translation through [Sarvam Translate](https://docs.sarvam.ai/api-reference/text/translate-text). With tools on, the first reply waits for the model's tool decision. To change a saved step, tap its text, choose **Ask about this step → Include this step**, and ask for a rewrite. **Review change** shows both versions.

## Lookups, search and the Library

Weather, news, facts, currency and time need no key. For live web search, add a free Tavily key in **Settings → Add search key** (https://app.tavily.com). Without it, search uses Wikipedia, encyclopedia answers and recent headlines and says so. Set your home city in Settings for "weather" and "what time is it" without naming a place, and turn the internet off there to disable every lookup.

Say "save this plan", "note that down", "save our chat" or "remember that…" and the item appears in the **Library** (the menu icon next to Settings). Recent chats are kept automatically, last 30, and can be switched off. Open any item to read it, share it, continue a chat or delete it. Coming back after more than two minutes shows the home screen again, and your last chat waits under "Pick up where you left off".

## Documents, voices and shortcuts

- **Add a document** (home screen, next to the rehearsal buttons) reads a PDF or photo with Sarvam Vision. The text is used in the current chat only. **New chat** or **Remove** drops it.
- **Settings → Voice** lists conversational Bulbul voices for each of the 11 languages with a **Hear** button. When you give your companion a spoken form of its name, Loomix keeps a Sarvam Pronunciation Dictionary up to date for it.
- Long-press the app icon for **Talk** and **Interview**. Share text or a link from any app and choose Loomix to summarise it.
- First launch shows a short welcome. Say "convert 5 miles to km", "what is 15 percent of 2400 plus 120" or "write this in Devanagari" for on-phone maths and Sarvam transliteration.

## Voice

The phone detects speech locally and sends each finished utterance (up to 25 seconds) to Saaras. The reply streams from 105B and is spoken in short segments through Bulbul. Speak over playback or tap **Tap to interrupt**. Voice ends when you leave Loomix. In Settings, **Language** picks Auto or one of 11 languages, and **Voice speed** adjusts pace.
