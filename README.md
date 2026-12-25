# Loomix

Loomix is an Android companion you name yourself. This development build supports text conversations through Sarvam 105B.

> “Forget the client. Keep the speaking practice.”

That sentence captures the problem behind Loomix. You might want to remember how to open a presentation, leave a particular meeting behind, and change the subject halfway through a conversation.

## What works in this build

You can name the character, change its name and draft a message with cloud access off. Enabling cloud replies lets you send a message and stop waiting for a response. An interrupted or failed turn leaves the draft available for editing.

The character tilts its head while waiting for a reply. Its greeting and text replies have a short, silent facial animation. Tap the character to replay the expression without sending a message.

Use **Make a plan** or **Compare options** to add details to your draft. The panels work with cloud replies off. After a reply, tap **Minimize** to keep the latest answer in view and bring the panels back. Tap **Conversation** to read the full exchange.

The name and conversation live in memory for the current session. A synthetic question on a Moto G85 5G running Android 16 received a direct Sarvam 105B text reply.

## Build and test

Use JDK 17, Android SDK Platform 35, Build Tools 34.0.0, platform tools and Python 3.10 or newer. Set `ANDROID_HOME` to the SDK directory and put `adb` on your path. Run these commands from the repository root. The first Gradle run downloads dependencies. Tests use synthetic inputs and need no credentials.

```sh
python3 -m unittest discover -s gateway -v
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

Connect a phone running Android 8.0 or newer over USB. Enable USB debugging and approve the computer on the phone. Check that one device is listed as `device`.

```sh
adb devices
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n app.loomix.debug/app.loomix.MainActivity
```

## Enable live replies

Both options use the [Sarvam chat API](https://docs.sarvam.ai/api/token-factory/chat-completions). Live requests can incur [usage charges](https://www.sarvam.ai/api-pricing).

### Personal phone

Launch the installed debug app once. On your computer create an environment file outside the checkout containing the single setting `SARVAM_API_KEY` and a separate UTF-8 text file describing the companion's behavior. With OpenSSL installed and one USB phone authorized, run the following with your file paths.

```sh
python3 tools/provision.py --env /path/to/.env --persona /path/to/companion.txt
```

Tap **Cloud off → Connect directly**. The app can now reach Sarvam over HTTPS without USB. Provisioning encrypts the key with the phone's public key before transfer. The private key stays in Android Keystore. The companion instructions are copied to app-private storage and sent with each request. Use only a personal key on a trusted debug device. A debugger can access the decrypted key while the app uses it. Choose **Remove key from phone** in the cloud panel to remove the installed credential.

### USB gateway

For a key that stays on your computer, use the Python gateway.

1. Create a UTF-8 text file outside the checkout for the companion's behavior (1–4,000 characters). Describe how it should respond to the nickname in the `name` field, explain a disagreement, suggest an alternative and reconsider when given new facts. Sarvam receives this text with every request. Keep personal information and credentials out of it.
2. Replace the path below with that file's location. Start the gateway on your computer and paste the Sarvam key at the hidden terminal prompt. The gateway keeps it in memory until you stop the process. If `SARVAM_API_KEY` is already set in the gateway environment, it skips the prompt.

```bash
adb -d reverse tcp:8787 tcp:8787
python3 gateway/server.py --persona /path/to/companion.txt
```

3. Tap **Set up**, enter the 10-digit phone code printed by the gateway and tap **Enable cloud**. Only **Send** starts a request. The code expires after one hour. Each gateway run allows up to 60 provider requests.
4. Try a fictional example such as “I have three minutes for a talk. Can I cover 25 slides?” Follow up with a new constraint and check whether the answer changes.

Each send includes the nickname, current message and up to three preceding exchanges. **Stop** cancels the phone request and discards late replies. An upstream request may still finish and be billed. To disable sending, tap **Cloud · Sarvam 105B** and choose **Turn off cloud**.

The gateway listens on `127.0.0.1:8787` for local development. Only the debug manifest permits network access. Stop the gateway with Ctrl+C and run `adb reverse --remove tcp:8787` when finished.

If the gateway is unreachable, check the USB connection and repeat the reverse command after reconnecting. For an expired code, restart the gateway and enter the new code. If Sarvam denies access, check the key and account permissions on the computer.

## Feedback

Which detail would you want an assistant to remember, and which would you want it to forget? Use a fictional example in public issues. Please leave out personal recordings, API keys and private conversations.
