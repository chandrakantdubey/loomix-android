# Verification and limitations

Unit tests need no provider key. Use the [setup instructions](setup.md). Rows below carry over from earlier Moto G85 and host checks before the Sarvam-only cleanup. They were not repeated after it unless stated.

| Path | Evidence | Limit |
|---|---|---|
| JVM tests | `:app:testDebugUnitTest`, `:app:assembleDebug` and a signed `:app:assembleRelease` pass, including tests for rehearsal history, language rules, voice language selection and pace statistics. | Tests do not measure real audio latency. |
| Bring your own key | On a Moto G85 the signed release APK (not debuggable) was installed fresh. A made-up key was rejected by Sarvam with "Sarvam denied access". A real key was accepted, survived a force-stop and returned a real chat reply. The key is absent from the APK. | One phone. Key storage cannot be inspected on a non-debuggable build, so encryption is covered by code review only. |
| Companion portrait | A Moto G85 run captured the head turning, recentering, nodding and reacting to saved steps. | Android flagged late frames during drag and idle. Live speech synchronization is unmeasured. |
| Direct chat | A live synthetic request to `sarvam-105b-conversations` produced a three-step plan. | Needs a developer key and network. |
| Direct tools | Live synthetic requests completed a calculation, a checklist and English-to-Hindi translation. | Model tool selection varies. Other language pairs are unverified. |
| Speech services | Synthetic English and Hindi text went through Bulbul and then Saaras. | Live microphone, speaker echo, headset routing and code-switching are unverified. |
| Android playback | Instrumentation tests passed with silent PCM: drain, interruption and stop. | They do not use a microphone or Bulbul, and do not measure acoustic delay. |
| Saved plans and check-ins | Moto G85 checks covered completing, undoing and resuming a plan after force-stop, and a generic reminder notification. | One phone, synthetic data. |

Not yet verified: a live spoken rehearsal on the phone, the halo and haptics during real speech, coaching quality and measured pace, voices for languages other than English and Hindi, and end-to-end voice latency.

The app does not verify links, execute generated code or act on instructions in a reply. With tools on, the model can request one allowlisted action per message. It cannot message other people.
