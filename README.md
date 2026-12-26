# Loomix

Loomix is a local-first Android companion. Choose a name, keep a note for something you’re working on and return to it later. The same companion can help you rehearse a talk, compare options or work through a problem.

| Build | Available today |
|---|---|
| Personal debug | On-device Qwen text, optional Sarvam text over HTTPS or a USB gateway, and opt-in direct Sarvam speech and workspace tools |
| Unsigned release | On-device Qwen text after model import, naming, local notes and offline drafting. Internet and microphone permissions are absent. |

The companion assembles from luminous cells on a near-black background. Its curved glass visor, neck and shoulders move independently. Voice uses complete utterances and short playback segments. Raw conversations do not survive process death. See [verification and limitations](docs/verification.md) and [privacy and security](SECURITY.md).

## What works in this build

Tap **Name your companion** or the top-left name to name or rename the companion. **Skip for now** dismisses the invitation. You can draft a message with cloud access off. Enabling cloud replies lets you send a message and stop waiting for a response. An interrupted or failed turn leaves the draft available for editing.

The name panel also accepts a pronunciation in personal builds. It replaces whole occurrences of the name in text sent to Bulbul for speech. The displayed transcript keeps the original spelling.

Open **Settings** to choose **Hologram** or **Illustrated**, adjust surface detail, pause movement, enlarge conversation text or adjust cloud speech speed and playback language. These preferences persist on this phone. The illustrated robot is also the fallback if the OpenGL ES renderer cannot load.

Tap the hologram to direct its gaze. Drag to rotate the view, pinch to zoom and double-tap to reset. The companion looks toward open panels and tilts its head when thinking. The visor lights respond to the amplitude and brightness of the last 20 ms of played audio. They return to a resting arc when playback stops.

**Surface detail** defaults to Auto. On OpenGL ES 3 it starts with 12,288 cells and reduces detail on slow frames. Low, Medium and High request 4,096, 12,288 and 24,576 cells respectively. Low-memory devices, battery saver, elevated thermal status and local generation can limit detail to Low. Smooth keeps the visor and articulation without the cells. This is also the OpenGL ES 2 path. To regenerate the original shell geometry and cell attachments, run `python3 tools/bake_cells.py`.

Open **Workspace** and choose **Make a plan** or **Compare options** to add details to your draft. The panels work with cloud replies off. The companion stays above the latest exchange while you scroll the answer below. After two exchanges, tap **History** for the thread and **Latest** to return.

A numbered or bulleted list with 2–12 short items can open as **Review plan**. Check off steps, edit wording or undo the last change. Highlight a sentence and add it to your draft for a follow-up. These edits remain temporary until you add them to the draft. Opening a reply panel ends active voice. Links in model output are unverified and open in the browser only when you choose.

Open **Memory** to create a topic, switch back, save or correct one note per topic, or forget it. Choose seven-day expiry or keep it until deletion. This build stores your companion’s name, topic titles, current topic and approved notes in an encrypted profile in Room. Android Keystore holds its key. Drafts and transcripts stay in memory for this session. Switching topics parks the draft and conversation and ends voice. Deleting a topic drops that topic’s draft and conversation.

After a restart, **Resume from your note** previews the active note before adding it to your draft. You can start a note from the latest question or answer, edit up to 400 characters and review it before saving. Adding a note to a draft includes it in the message you choose to send.

Local models use the active note. Automatic inclusion with cloud requests requires **Include saved note with cloud requests**. Text you put in a draft is part of that message regardless of the sharing switch. Review **Next request** before sending. Turning off sharing, saving a correction or forgetting a note excludes earlier turns from subsequent requests. Use **Clear conversation and draft** to remove visible history as well. Cloud access starts disabled on every cold launch.

A synthetic question on a Moto G85 5G running Android 16 received a direct Sarvam 105B text reply.

**Settings → One-time check-in** schedules one general notification. Choose a delay and set quiet hours before scheduling. The notification contains no conversation details. Quiet hours default to 10 pm–8 am local time. Delivery depends on Android background scheduling. A check-in that falls in quiet hours or arrives at least 30 minutes late is skipped. You can cancel it from Settings.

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

The USB installer verifies each file on both devices. You can pass `--file /path/to/model.gguf` to reuse the same download. Open **Cloud off**, choose a local model and send a message. Generation runs on the phone CPU with no network fallback. Switching providers excludes earlier turns from future requests. Local context fits 2,048 tokens, reserving 192 tokens for the reply. If the input is too long, Loomix tries once without previous turns. Small models can repeat themselves or give inaccurate answers. Voice requires the direct cloud connection.

On a Moto G85 5G with Android 16, a single short arithmetic test per model produced a correct result. The 0.5B model followed the requested one-digit format. The 1.5B model spelled out the number. UI polling observed completion by roughly 9 and 19 seconds respectively after tapping Send. These initial observations include polling overhead. Long answers can take considerably longer.

## Enable cloud replies

Both options use `sarvam-105b-conversations` through the [Sarvam chat API](https://docs.sarvam.ai/api/token-factory/chat-completions). Live requests can incur [usage charges](https://www.sarvam.ai/api-pricing).

### Personal phone

Launch the installed debug app once. On your computer create an environment file outside the checkout containing the single setting `SARVAM_API_KEY` and a separate UTF-8 text file describing the companion's behavior. With OpenSSL installed and one USB phone authorized, run the following with your file paths.

```sh
python3 tools/provision.py --env /path/to/.env --persona /path/to/companion.txt
```

Tap **Cloud off → Connect directly**. The app can now reach Sarvam over HTTPS without USB. Direct replies arrive incrementally through [Sarvam chat completions](https://docs.sarvam.ai/api/token-factory/chat-completions). The phone shows a preview as text arrives. A dropped text stream leaves your draft intact. The USB gateway and local models return whole answers. Provisioning encrypts the key with the phone's public key before transfer. The private key stays in Android Keystore. The companion instructions are copied to app-private storage and sent with each request. Use only a personal key on a trusted debug device. A debugger can access the decrypted key while the app uses it. Choose **Remove key from phone** in the cloud panel to remove the installed credential.

### Workspace tools on a personal phone

With a key installed, choose **Cloud off → Connect with tools** or **Sarvam → Enable tools**. This also enables tools during direct voice sessions. **Sarvam + tools** shows when they’re available. Tap it to turn off tools or disconnect. Changing this setting starts a fresh request history. Earlier exchanges remain visible.

Sarvam 105B can answer directly or request one of three actions. Try these with synthetic data.

| Ask | What to look for |
|---|---|
| What is 257.25 times 13? | The phone computes the selected operation and shows the expression and result. Check the operands the model chose. |
| Plan a photo walk in three steps. | Tap a step to mark it done. **Edit checklist → Save checklist** keeps edits for this session. **Add to draft** lets you share the changes on your next send. |
| Translate into Hindi the words “The library opens at nine.” | [Sarvam Translate](https://docs.sarvam.ai/api-reference/text/translate-text) receives a matching excerpt from the latest message or transcript. The card shows both languages. |

Tool selection varies with the request. A card indicates a completed action. An ordinary text reply can also contain arithmetic, lists or translated text. With tools enabled, the first response waits for the model’s tool decision before displaying or speaking any text. This can delay ordinary answers. Calculations and checklists go back to 105B for a streamed follow-up. The translation itself becomes the reply. Extra requests can incur [charges](https://www.sarvam.ai/api-pricing). Translation uses `sarvam-translate:v1` in formal mode with up to 1,000 characters. Only English to Hindi has been checked live. The USB gateway and on-device models do not use these tools.

### Voice on a personal phone

For playback without the microphone, send a message over a direct connection and choose **Hear reply → Play with Bulbul** under the latest completed reply. This sends the reply text with your pronunciation preferences for speech synthesis and uses credits. Tap **Stop playback** to interrupt. Earlier replies become ineligible after a provider change.

For a conversation, tap the microphone, choose **Connect directly** if needed, review what gets sent and choose **Start cloud voice**. Grant microphone access for this session. The phone detects speech locally, then sends each finished utterance (up to 25 seconds) to Saaras v4. The final transcription appears while the model thinks. As the reply arrives, the phone queues up to four short text segments for Bulbul v4 Flash. Speech can start before generation finishes. Recognition and synthesis still use complete audio clips. Partial microphone transcripts are unavailable.

Speak over playback or use **Tap to interrupt** beside the microphone controls. Two loud 20 ms frames lower the volume and five consecutive loud frames stop playback. Shorter bursts can lower the volume temporarily. After speech, the detector waits for 480 ms of quiet on longer turns and 600 ms on short turns. These are detector settings. Actual delays depend on the phone and room. The text received before cancellation stays visible. **Memory → Next request** shows the part included in follow-up context. Only segments that reached the end of playback count. The app omits a partially played segment, and skips that exchange if none finished. **Mute** stops capture and cancels the current voice turn. **End** or leaving the activity stops the session. The screen shows the final transcription while the reply is generated and the current speech segment during synthesis and playback. Opening a panel ends the session so the recording controls stay visible. A headset can help with speaker echo. The audio path has been checked with synthetic English and Hindi clips. The Moto passed silent playback interruption tests. Voice detection during real speaker or headset playback and echo behavior still need verification.

### USB gateway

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

## Feedback

Which detail would you want an assistant to remember, and which would you want it to forget? Use a fictional example in public issues. Please leave out personal recordings, API keys and private conversations.
