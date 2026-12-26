# Verification and limitations

Checked on 26 December 2026. Use the [setup instructions](../README.md) from the repository root. Unit tests require no provider key.

| Path | Evidence | Limit |
|---|---|---|
| Android | Debug and unsigned release APKs built for ARM64, ARMv7 and x86-64. Both passed the 16 KB ZIP alignment check. Android lint passed with two warnings. | Physical checks used ARM64 only. Signed release distribution and a phone using 16 KB pages remain untested. |
| JVM and gateway | 51 JVM tests and 7 Python tests passed. Cases include stale output, repeated interruption, exclusion of unfinished speech from context, isolated history, note correction, expiry, invalid model files and gateway failures. | These tests do not measure real audio latency. |
| 3D character | An Android 16 Moto G85 5G rendered the humanoid at all three densities and in Smooth mode. Dragging changed the viewing angle. Mesa linked the base shaders under ES 2 and both programs under ES 3. | Pinch bounds, interruption and reduced motion have JVM tests. Physical ES 2 devices, sustained performance, battery drain and speech synchronization still need testing. |
| Local text | Both Qwen2.5 Instruct packs were verified over USB. Each returned a correct short arithmetic result. In a separate local turn, sampled Android network counters for the app stayed unchanged. | A single counter comparison is limited evidence. The full Android file picker flow still needs a device test. |
| Memory | A temporary name, active topic and approved note survived a force-stop. Deletion and return to the default topic were checked. | One saved note per topic. No automatic history archive. |
| Direct chat | A real phone request to [Sarvam chat completions](https://docs.sarvam.ai/api/token-factory/chat-completions) with `sarvam-105b-conversations` produced a three-step plan. Marking a step and undoing it worked. A synthetic host request through the Kotlin client received six text deltas with English and Devanagari. | Developer credentials and network required. The USB gateway has separate offline tests. |
| Speech services | Synthetic English and Hindi text was synthesized using [Bulbul v4 Flash](https://docs.sarvam.ai/api/api-guides-tutorials/text-to-speech/overview). The resulting audio was transcribed with [Saaras v4](https://docs.sarvam.ai/api-reference/speech-to-text/transcribe). | Host tests also used synthetic English questions with streamed chat and Hindi synthesis. One answer contained a factual error. Live microphone, speaker echo, headset routing and code-switching remain unverified. |
| Android playback | Two instrumentation tests passed on the Moto G85 5G. A 60 ms silent clip drained and two successive interruptions cleared captions and excluded incomplete speech from follow-up history. | Synthetic PCM and manual interruption through the session API. These checks do not measure acoustic delay or test live speech detection. |
| Check-in | Unit tests exercise quiet hours and rejection of late work. | No end-to-end notification delivery test yet. |

Short SurfaceFlinger samples on the Moto during development averaged 29.9 fps at Medium and 30.0 fps at High. Both covered 125 presentation intervals with a 95th percentile of about 44 ms. These samples cover roughly four seconds each and exclude deliberate idle throttling. They do not establish sustained frame rate.

## Reproduce without personal data

1. Install the debug APK. Drag the character, double-tap to reset and compare Smooth and Low under **Settings**. Restore Auto. Name the companion using a temporary label. Create a topic, save a short fictional note, close the app and force-stop it from Android settings. Reopen and check the name and topic.
2. Install a verified local pack. Choose it, ask a small arithmetic question and switch to another topic. Review **Next request** in **Memory**. The previous topic’s history should be absent.
3. For an optional billed test, provision a personal key and connect directly. Ask for a numbered three-step plan for a short talk. If the reply contains a supported list, open **Review plan**, check a step and tap **Undo**.
4. Clear the test draft and history, forget the note and remove the temporary topic. Keep recordings, keys, prompts and raw device output out of public issues.

The app does not automatically verify links, execute generated code or act on instructions contained in a reply. Its current tools work on the latest answer and require user interaction.
