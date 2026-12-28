# Loomix setup

Choose a build for Android 8.0 or newer. Both support on-device text after you import a model.

| Build | Available connections |
|---|---|
| Release | Device only. The app requests neither internet nor microphone access. |
| Personal debug | Device only, direct Sarvam access for text, voice and tools, or a USB gateway for text. |

[Build and test](#build-and-test) · [Local models](#on-device-replies) · [Direct connection](#direct-connection) · [Workspace tools](#workspace-tools) · [Voice](#voice) · [USB gateway](#usb-gateway)

## Build and test

Use JDK 17, Android SDK Platform 35, Build Tools 34.0.0, platform tools, NDK 26.1.10909125, CMake 3.22.1 and Python 3.10 or newer. Set `ANDROID_HOME` to the SDK directory and put `adb` on your path. Run these commands from the repository root. The first Gradle run downloads dependencies including the checksum-pinned llama.cpp b6100 source. Tests use synthetic inputs and need no credentials.

```sh
python3 -m unittest discover -s gateway -v
./gradlew --max-workers=2 :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

On a dedicated USB test phone, run `./gradlew --max-workers=2 :app:connectedDebugAndroidTest` to exercise Android audio playback with silent PCM and check the tool protocol. These tests require no credentials or microphone. Use a disposable debug install since instrumentation can replace the installed app and end its session.

For an unsigned, device-only release APK use `./gradlew :app:assembleRelease`. The release manifest omits internet and microphone permissions. It needs your signing configuration before distribution.

Connect a phone running Android 8.0 or newer over USB. The APKs include ARM64, ARMv7 and x86-64 libraries. Enable USB debugging and approve the computer on the phone. Check that one device is listed as `device`.

```sh
adb devices
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n app.loomix.debug/app.loomix.MainActivity
```

## On-device replies

Install either or both [Qwen 0.5B](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF) and [Qwen 1.5B](https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF) Instruct packs. These Apache 2.0 models use Q4_K_M quantization. Each copy takes about 492 MB or 1.12 GB respectively. Allow space for both the download and the private copy during phone import. Weights are separate from the APK. The larger model requires a 64-bit process. Before each request Loomix checks for low memory and leaves Android’s low-memory threshold plus 192 MiB free beyond the model size. This estimate cannot guarantee a successful allocation.

### From your phone

Download the pinned [0.5B GGUF](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/9217f5db79a29953eb74d5343926648285ec7e67/qwen2.5-0.5b-instruct-q4_k_m.gguf) or [1.5B GGUF](https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/91cad51170dc346986eccefdc2dd33a9da36ead9/qwen2.5-1.5b-instruct-q4_k_m.gguf) on your device. Tap **Cloud off → Manage model files**, choose the matching import button and select the file. Leave the panel open. Import checks available space, length and SHA-256 before installing a private copy. The original download can be removed after verification. Use the same panel to delete an installed pack. Release builds support this path and hide developer cloud controls.

### From your computer, for debug builds

```sh
python3 tools/install_model.py small
python3 tools/install_model.py large
```

The USB installer verifies each file on both devices. You can pass `--file /path/to/model.gguf` to reuse the same download. Open **Cloud off**, choose a local model and send a message. Generation runs on the phone CPU with no network fallback. Repeated requests can reuse one pack’s weights for up to two minutes after a request. Each request gets a fresh inference context. Changing packs or receiving a low-memory signal releases the weights after active inference finishes. Switching providers excludes earlier turns from future requests. Local context fits 2,048 tokens, reserving 192 tokens for the reply. If the input is too long, Loomix tries once without previous turns. Small models can repeat themselves or give inaccurate answers. Voice requires the direct cloud connection.

### Local reply speed

Open the provider menu at the top of the screen. If a pack and personal instructions are installed, select a style, then tap the model to apply it. Selecting a model starts a fresh request history.

- **Personal** keeps your full behavior instructions. This is the default.
- **Quick** replaces those instructions with a short general style for local replies. This reduces the text processed before the first token. Custom behavior can change. Your chosen name, active note and eligible recent exchanges still follow the same context rules. Sarvam settings are unchanged.

Without a personal instructions file, Loomix already omits that text. Both local models display text as it arrives. You can stop generation and edit your draft. Long prompts and larger models can still take time before the first words appear.

## Enable cloud replies

Both options use `sarvam-105b-conversations` through the [Sarvam chat API](https://docs.sarvam.ai/api/token-factory/chat-completions). Live requests can incur [usage charges](https://www.sarvam.ai/api-pricing).

### Direct connection

Launch the installed debug app once. On your computer create an environment file outside the checkout containing the single setting `SARVAM_API_KEY` and a separate UTF-8 text file describing the companion's behavior. With OpenSSL installed and one USB phone authorized, run the following with your file paths.

```sh
python3 tools/provision.py --env /path/to/.env --persona /path/to/companion.txt
```

Tap **Cloud off → Connect directly**. The app can now reach Sarvam over HTTPS without USB. Direct replies arrive incrementally through [Sarvam chat completions](https://docs.sarvam.ai/api/token-factory/chat-completions). The phone shows a preview as text arrives. A dropped text stream leaves your draft intact. The USB gateway returns whole answers. Provisioning encrypts the key with the phone's public key before transfer. The private key stays in Android Keystore. The companion instructions are copied to app-private storage and sent with each request. Use only a personal key on a trusted debug device. A debugger can access the decrypted key while the app uses it. Choose **Remove key from phone** in the cloud panel to remove the installed credential.

### Workspace tools

With a key installed, choose **Cloud off → Connect with tools** or **Sarvam → Enable tools**. This also enables tools during direct voice sessions. **Sarvam + tools** shows when they’re available. Tap it to turn off tools or disconnect. Changing this setting starts a fresh request history. Earlier exchanges remain visible.

Sarvam 105B can answer directly or request one action.

| Ask | What to look for |
|---|---|
| What is 257.25 times 13? | The phone computes the selected operation and shows the expression and result. Check the operands the model chose. |
| Plan a photo walk in three steps. | Tap a step to mark it done. **Edit checklist → Save checklist** keeps edits for this session. **Save plan on device** opens a preview. Confirm the save or replacement to store the plan locally. **Add to draft** lets you share the changes on your next send. |
| Translate into Hindi the words “The library opens at nine.” | [Sarvam Translate](https://docs.sarvam.ai/api-reference/text/translate-text) receives a matching excerpt from the latest message or transcript. The card shows both languages. |

For a numbered list, open **Review plan** and add a title before saving. Each topic holds one saved plan. Open it again from **Workspace → Open saved plan** or the home screen.

To request a change, tap the text of an existing step, choose **Ask about this step → Include this step** and ask for a rewrite. Your existing draft stays intact. **Remove** detaches the step before sending. If the model suggests one, open **Review change**. Check the original and proposed wording before choosing **Apply change** or **Decline**. **Undo change** restores the original wording while the same revision and reply are current.

Tool selection varies with the request. A suggested edit needs your approval and a successful save. An ordinary text reply can also contain arithmetic, lists or translated text. With tools enabled, the first response waits for the model’s tool decision before displaying or speaking any text. This can delay ordinary answers. Calculations and checklists go back to 105B for a streamed follow-up. The translation itself becomes the reply. Extra requests can incur [charges](https://www.sarvam.ai/api-pricing). Translation uses `sarvam-translate:v1` in formal mode with up to 1,000 characters. Only English to Hindi has been checked live. The USB gateway and on-device models do not use these tools.

### Voice

For playback without the microphone, send a message over a direct connection and choose **Hear reply → Play with Bulbul** under the latest completed reply. This sends the reply text with your pronunciation preferences for speech synthesis and uses credits. Tap **Stop playback** to interrupt. Earlier replies become ineligible after a provider change.

For a conversation, tap the microphone, choose **Connect directly** if needed, review what gets sent and choose **Start cloud voice**. Grant microphone access for this session. The phone detects speech locally, then sends each finished utterance (up to 25 seconds) to Saaras v4. The final transcription appears while the model thinks. As the reply arrives, the phone queues up to four short text segments for Bulbul v4 Flash. Speech can start before generation finishes. Recognition and synthesis still use complete audio clips. Partial microphone transcripts are unavailable.

Speak over playback or use **Tap to interrupt** beside the microphone controls. Two loud 20 ms frames lower the volume and five consecutive loud frames stop playback. Shorter bursts can lower the volume temporarily. After speech, the detector waits for 480 ms of quiet on longer turns and 600 ms on short turns. These are detector settings. Actual delays depend on the phone and room. The text received before cancellation stays visible. **Memory → Next request** shows the part included in follow-up context. Only segments that reached the end of playback count. The app omits a partially played segment, and skips that exchange if none finished. **Mute** stops capture and cancels the current voice turn. **End** or leaving the activity stops the session. The screen shows the final transcription while the reply is generated and the current speech segment during synthesis and playback. Opening a panel ends the session so the recording controls stay visible. A headset can help with speaker echo.

## USB gateway

For a key that stays on your computer, use the Python gateway.

1. Create a UTF-8 text file outside the checkout for the companion's behavior (1–4,000 characters). Describe how it should respond to the nickname in the `name` field, explain a disagreement, suggest an alternative and reconsider when given new facts. Sarvam receives this text with every request. Keep personal information and credentials out of it.
2. Replace the path below with that file's location. Start the gateway on your computer and paste the Sarvam key at the hidden terminal prompt. The gateway keeps it in memory until you stop the process. If `SARVAM_API_KEY` is already set in the gateway environment, it skips the prompt.

```bash
adb -d reverse tcp:8787 tcp:8787
python3 gateway/server.py --persona /path/to/companion.txt
```

3. Tap **Set up**, enter the 10-digit phone code printed by the gateway and tap **Enable cloud**. Only **Send** starts a request on this route. The code expires after one hour. Each gateway run allows up to 60 provider requests.
4. Try a fictional example such as “I have three minutes for a talk. Can I cover 25 slides?” Follow up with a new constraint and check whether the answer changes.

Each send includes the nickname, current message and up to three preceding exchanges from the active topic, plus the saved note when sharing is enabled. **Stop** cancels the phone request and discards late replies. An upstream request may still finish and be billed. To disable sending, tap **Sarvam** and choose **Turn off cloud**.

The gateway listens on `127.0.0.1:8787` for local development. Only the debug manifest permits network access. Stop the gateway with Ctrl+C and run `adb reverse --remove tcp:8787` when finished.

If the gateway is unreachable, check the USB connection and repeat the reverse command after reconnecting. For an expired code, restart the gateway and enter the new code. If Sarvam denies access, check the key and account permissions on the computer.
