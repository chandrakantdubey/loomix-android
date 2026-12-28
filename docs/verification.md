# Verification and limitations

Unit tests need no provider key. Use the [setup instructions](setup.md). Rows below carry over from earlier Moto G85 and host checks before the Sarvam-only cleanup. They were not repeated after it unless stated.

| Path | Evidence | Limit |
|---|---|---|
| JVM tests | After the cleanup, `:app:testDebugUnitTest`, `:app:assembleDebug` and `:app:assembleRelease` pass. | Tests do not measure real audio latency. |
| Companion portrait | A Moto G85 run captured the head turning, recentering, nodding and reacting to saved steps. | Android flagged late frames during drag and idle. Live speech synchronization is unmeasured. |
| Direct chat | A live synthetic request to `sarvam-105b-conversations` produced a three-step plan. | Needs a developer key and network. |
| Direct tools | Live synthetic requests completed a calculation, a checklist and English-to-Hindi translation. | Model tool selection varies. Other language pairs are unverified. |
| Speech services | Synthetic English and Hindi text went through Bulbul and then Saaras. | Live microphone, speaker echo, headset routing and code-switching are unverified. |
| Android playback | Instrumentation tests passed with silent PCM: drain, interruption and stop. | They do not use a microphone or Bulbul, and do not measure acoustic delay. |
| Saved plans and check-ins | Moto G85 checks covered completing, undoing and resuming a plan after force-stop, and a generic reminder notification. | One phone, synthetic data. |

Not yet verified: live voice conversation on the phone, end-to-end latency, and the release build with a signing configuration.

The app does not verify links, execute generated code or act on instructions in a reply. With tools on, the model can request one allowlisted action per message. It cannot message other people.
