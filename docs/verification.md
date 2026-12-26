# Verification and limitations

Checked on 26 December 2026. Use the [setup instructions](../README.md) from the repository root. Unit tests require no provider key.

| Path | Evidence | Limit |
|---|---|---|
| Android | Debug and unsigned release APKs built for ARM64. The debug signature verified. Android lint passed with four warnings. | The signed release and store distribution have not been tested. |
| JVM and gateway | 28 JVM tests and 7 Python tests passed. Cases include stale output, repeated interruption, isolated history, note correction, expiry, invalid model files and gateway failures. | These tests do not measure real audio latency. |
| 3D character | An Android 16 Moto G85 5G rendered the OpenGL portrait and the alternate robot. The appearance selection survived a force-stop. | The mesh uses facial offsets and procedural movement. Particle density, orbit gestures and a sustained frame-rate benchmark have not been demonstrated. |
| Local text | Both Qwen2.5 Instruct packs were verified over USB. Each returned a correct short arithmetic result. In a separate local turn, sampled Android network counters for the app stayed unchanged. | A single counter comparison is limited evidence. The full Android file picker flow still needs a device test. |
| Memory | A temporary name, active topic and approved note survived a force-stop. Deletion and return to the default topic were checked. | One saved note per topic. No automatic history archive. |
| Direct chat | A real phone request to [Sarvam chat completions](https://docs.sarvam.ai/api/token-factory/chat-completions) with `sarvam-105b-conversations` produced a three-step plan. Marking a step and undoing it worked. | Developer credentials and network required. The USB gateway has separate offline tests. |
| Speech services | Synthetic English and Hindi text was synthesized using [Bulbul v4 Flash](https://docs.sarvam.ai/api/api-guides-tutorials/text-to-speech/overview). The resulting audio was transcribed with [Saaras v4](https://docs.sarvam.ai/api-reference/speech-to-text/transcribe). | Service tests ran on the development computer. Live microphone, speaker echo, headset routing, code-switching and interruption on a physical phone remain unverified. |
| Check-in | Unit tests exercise quiet hours and rejection of late work. | No end-to-end notification delivery test yet. |

## Reproduce without personal data

1. Install the debug APK. Name the companion using a temporary label. Create a topic, save a short fictional note, close the app and force-stop it from Android settings. Reopen and check the name and topic.
2. Install a verified local pack. Choose it, ask a small arithmetic question and switch to another topic. Review **Next request** in **Topics & memory**. The previous topic’s history should be absent.
3. For an optional billed test, provision a personal key and connect directly. Ask for a numbered three-step plan for a short talk. If the reply contains a supported list, open **Review plan**, check a step and tap **Undo**.
4. Clear the test draft and history, forget the note and remove the temporary topic. Keep recordings, keys, prompts and raw device output out of public issues.

The app does not automatically verify links, execute generated code or act on instructions contained in a reply. Its current tools work on the latest answer and require user interaction.
