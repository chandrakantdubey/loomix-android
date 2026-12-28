# Security and privacy

This repository is public. Do not submit credentials, private prompts, recordings, signing keys or identifying device logs in issues or pull requests. Use synthetic examples and redact identifiers.

Report security concerns through GitHub private vulnerability reporting if enabled. Otherwise request a private contact without disclosing technical details publicly.

## Build boundaries

The unsigned release variant omits internet and microphone permissions, so it cannot reach Sarvam. The debug build is for a trusted development phone and computer. It reaches Sarvam over HTTPS. Provisioning encrypts the API key to a public key generated on that installation, and Android Keystore protects the private key. The app must recover the key in memory to make a request, so debug access or a compromised phone can expose it. Never distribute this setup with a key installed.

Keep the environment file and behavior instructions outside Git and readable only by their owner. Use **Remove key from phone** in Settings before handing off a device, and revoke any exposed key with Sarvam.

## Information sent

A text request contains the behavior instructions, the companion name, the current message and up to three prior exchanges from the current conversation. Saved notes, saved plans, unsent drafts and structured cards are not included. **Ask about this step** can add one previewed step excerpt after you confirm. The grant lasts one send and fails if the plan or connection changes.

With tools on, Sarvam 105B can request one calculation, checklist, translation or step suggestion per turn. The app validates each call before running it. Arithmetic runs on the phone. Only an exact excerpt of the current message or transcript goes to Sarvam Translate.

Voice sends each finished utterance to Saaras and reply text to Bulbul. **Hear reply → Play with Bulbul** sends the latest reply text only. Opening a panel or leaving the activity ends capture. Cancellation cannot recall data that has already reached Sarvam.

## Local storage

Room stores one encrypted profile with the companion name and confirmed plans. The AES-GCM key is held in Android Keystore. Private files, preferences and databases are excluded from cloud backup and device transfer. A lost key or cleared installation can make the profile unrecoverable. Drafts and microphone buffers are never stored.
