# Security and privacy

This repository is public. Do not submit credentials, private prompts, recordings, signing keys or identifying device logs in issues or pull requests. Use synthetic examples and redact identifiers.

Report security concerns through GitHub private vulnerability reporting if enabled. Otherwise request a private contact without disclosing technical details publicly.

## Your key

Loomix has no backend. You paste your own Sarvam API key and every request goes from your phone straight to `api.sarvam.ai` over HTTPS. The key is checked with Sarvam, then encrypted with an AES-GCM key held in Android Keystore. The app must decrypt it in memory to make a request, so a rooted or compromised phone can expose it. Use **Remove my key from this phone** in Settings before handing off a device, and revoke the key in the Sarvam dashboard if you suspect misuse. No key ships in the APK or this repository.

The app requests internet, microphone, notification and audio-routing permissions. Cleartext traffic is disabled.

## Information sent

A text request contains the companion name, a built-in behavior prompt, the current message and up to three prior exchanges from the current conversation (up to twelve during a rehearsal). Saved notes, saved plans, unsent drafts and structured cards are not included. **Ask about this step** can add one previewed step excerpt after you confirm. That grant lasts one send and fails if the plan or connection changes.

With tools on, Sarvam 105B can request one calculation, checklist, translation or step suggestion per turn. The app validates each call before running it. Arithmetic runs on the phone. Only an exact excerpt of the current message or transcript goes to Sarvam Translate.

Voice sends each finished utterance to Saaras and reply text to Bulbul. During a rehearsal, speech recognition also returns word timestamps, and only the resulting pace and filler counts join the coaching request. **Hear reply → Play with Bulbul** sends the latest reply text only. Leaving the activity ends capture. Cancellation cannot recall data that has already reached Sarvam. Sarvam's own retention settings apply to data you send it.

## Local storage

Room stores one encrypted profile with the companion name and confirmed plans. The AES-GCM key is held in Android Keystore. Private files, preferences and databases are excluded from cloud backup and device transfer. A lost key or cleared installation can make the profile unrecoverable. Drafts and microphone buffers are never stored.
