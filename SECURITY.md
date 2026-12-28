# Security and privacy

This repository is public. Do not submit credentials, private prompts, user memories, recordings, signing keys or identifying device logs in issues or pull requests. Use synthetic examples and redact identifiers.

Report security concerns through GitHub private vulnerability reporting if enabled. Otherwise request a private contact without disclosing technical details publicly.

## Build boundaries

The unsigned release variant omits internet and microphone permissions. It supports local models imported through the system picker. If you choose an online file provider or open a link, the external app may use the network. Verify links yourself before opening them.

The debug build is for a trusted development phone and computer. The USB gateway permits cleartext only to the loopback address 127.0.0.1. It keeps the provider key on the computer. Direct connections use HTTPS. Personal provisioning encrypts the key to a public key generated on that installation. Android Keystore protects the private key. The app must recover the provider key in memory to make a direct request. Debug access or a compromised phone can expose it. Never distribute this setup with a shared credential.

Keep the environment file and behavior instructions outside Git and readable only by their owner. Remove the key in Reply settings before handing off a device. This removes the local encrypted key file. Revoke any exposed key at the provider too. Clearing app storage removes installed model packs, settings and the local profile. It does not revoke remote credentials or delete separately downloaded files.

## Information sent

Cloud text requests contain behavior instructions, the companion name, the current message, any selected reply style, up to three eligible prior exchanges and the active note when sharing is enabled. **Memory → Next request** lists those user fields and why other context was omitted. The inspector does not show credentials or private behavior instructions. Local-only replies refuse to construct a cloud request. Anything copied to the draft goes with the message. Switching providers resets eligible turn history. A user-entered message can contain sensitive information. There is no automatic personal-data redaction.

**Continue from here** lets you review an exchange outside the current history window. The selected excerpt replaces normal history for the next request, including any follow-up tool call in that turn. The preview shows up to 320 characters from the question and 640 from the answer, limited to the played portion for speech. The selection stays in memory and clears on use, removal, backgrounding, or a topic or provider change. The resulting exchange is excluded from later model context. Older archive records lack markers for past step sharing. Review the text before approving an excerpt.

**Connect with tools** allows direct Sarvam chat to request one calculation, checklist, translation or step suggestion per turn. The app validates the streamed call and its arguments before dispatch. Arithmetic runs on the phone. Only an exact excerpt from the current message or transcript can go to the translation endpoint. Translation returns directly as the answer. For arithmetic and checklists the follow-up chat request includes the previous request, the tool call and its result. It cannot request another action. These calls may incur charges. The model cannot use these tools to execute code, access files, open URLs or write saved notes.

Cards and checklist edits stay in session memory unless you confirm **Save plan on device** or create a plan from Workspace. Saving writes the title, steps and completion state to the encrypted topic profile without a network request. The app does not automatically include saved plans in prompts. **Ask about this step** can add one previewed excerpt after you confirm. That grant lasts for one send and fails if the topic, plan revision, or provider changes. Loomix excludes the whole exchange from subsequent request history to prevent a reply from repeating the approved excerpt. The app excludes the structured cards from later history. Edits you add to a draft go with that message. The edit tool accepts replacement text for the selected saved step. Topic and step identifiers stay on the phone. Applying the change requires explicit confirmation and a matching plan revision. Deleting a plan leaves the topic note and cancels any unused step grant.

**Hear reply → Play with Bulbul** sends the latest eligible direct reply for speech synthesis with the chosen pronunciation. This action does not request microphone access or send audio.

Opted-in direct voice additionally transmits speech segments for transcription and reply text for synthesis. Pronunciation can replace the name in that text. Opening a panel or leaving the activity ends capture. Cancellation cannot recall data that has already reached a provider. Use device-only text for material you want to keep on the phone.

## Local storage

Room stores a single encrypted profile including names, topic labels, approved notes and saved plans. A separate encrypted archive can hold conversations you choose to keep. The AES-GCM key is held in Android Keystore. The app excludes its private files, preferences and databases from cloud backup and device transfer. A lost key or cleared installation can make the profile unrecoverable. Appearance and speech settings, scheduling metadata (including topic, plan and step IDs for linked reminders) and model files are separate from the encrypted record.

Drafts and microphone buffers are never archived. Conversation storage is opt-in across topics. Turning it off stops new writes and leaves existing archives on the phone. Choose **Delete kept conversation** to remove the active topic’s archive. Private turns are not written to the archive. Heard boundaries are stored separately from generated text. Opening a kept thread does not grant permission to send it. Forgetting a note removes it from future retrieval. It does not erase earlier visible text, content copied into a draft or an already delivered request. Clear the conversation and draft separately, or delete the kept conversation. Expiry prevents retrieval and expired records are cleaned on profile load. No forensic erasure guarantee is made.
