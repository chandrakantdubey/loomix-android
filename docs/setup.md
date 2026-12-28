# Loomix setup

Loomix needs Android 8.0 or newer and a Sarvam API key. Live requests can incur [usage charges](https://www.sarvam.ai/api-pricing).

| Build | Connections |
|---|---|
| Release | None. The app requests neither internet nor microphone access. |
| Personal debug | Direct HTTPS to Sarvam for text, voice and tools. |

## Build and test

Use JDK 17, Android SDK Platform 35, Build Tools 34.0.0, platform tools and Python 3.10 or newer. Set `ANDROID_HOME` to the SDK directory and put `adb` on your path. Run these from the repository root. Tests use synthetic inputs and need no credentials.

```sh
./gradlew --max-workers=2 :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

On a dedicated USB test phone, `./gradlew --max-workers=2 :app:connectedDebugAndroidTest` exercises audio playback with silent PCM and the tool protocol. It can replace the installed app and end its session, so use a disposable install.

`./gradlew :app:assembleRelease` builds an unsigned release APK. It needs your signing configuration before distribution.

```sh
adb devices
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n app.loomix.debug/app.loomix.MainActivity
```

## Connect Sarvam

Launch the debug app once. On your computer, create an environment file outside the checkout that contains `SARVAM_API_KEY`, and a UTF-8 text file (1 to 4,000 characters) describing the companion's behavior. With OpenSSL installed and one authorized USB phone, run:

```sh
python3 tools/provision.py --env /path/to/.env --persona /path/to/companion.txt
```

Provisioning encrypts the key to a public key generated on the phone. The app connects automatically at launch when a key is present. Conversation uses `sarvam-105b-conversations` through the [Sarvam chat API](https://docs.sarvam.ai/api/token-factory/chat-completions).

## Tools

Choose **Sarvam → Enable tools**. Sarvam 105B can then answer directly or request one action per turn: a calculation, a checklist or a translation through [Sarvam Translate](https://docs.sarvam.ai/api-reference/text/translate-text). With tools on, the first reply waits for the model's tool decision, which can delay ordinary answers.

To change a saved step, tap its text, choose **Ask about this step → Include this step** and ask for a rewrite. If the model suggests one, **Review change** shows both versions. **Apply change** or **Decline**. **Undo change** restores the original.

## Voice

Tap the microphone and choose **Start talking**. Grant microphone access for the session. The phone detects speech locally and sends each finished utterance (up to 25 seconds) to Saaras. The reply streams from 105B and is spoken in short segments through Bulbul.

Speak over playback or tap **Tap to interrupt**. Voice ends when you leave Loomix. **Hear reply → Play with Bulbul** speaks the latest reply without using the microphone. Playback language and speed apply to the next spoken reply.
