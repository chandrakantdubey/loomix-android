# Security and privacy

This repository is public. Do not submit credentials, private prompts, recordings, signing keys or identifying device logs in issues or pull requests. Use synthetic examples and redact identifiers.

Report security concerns through GitHub private vulnerability reporting if enabled. Otherwise request a private contact without disclosing technical details publicly.

## Your key

Loomix has no backend. You paste your own Sarvam API key and every request goes from your phone straight to `api.sarvam.ai` over HTTPS. The key is checked with Sarvam, then encrypted with an AES-GCM key held in Android Keystore. The app must decrypt it in memory to make a request, so a rooted or compromised phone can expose it. Use **Remove my key from this phone** in Settings before handing off a device, and revoke the key in the Sarvam dashboard if you suspect misuse. No key ships in the APK or this repository.

The app requests internet, microphone, notification and audio-routing permissions. Cleartext traffic is disabled.

## Lookups and the internet

Asking about weather, news, facts, rates or the web sends your question's key words to the service that answers it, from your phone. Nothing goes through a Loomix server. Turn every lookup off with **Settings → Internet off**.

| Tool | Service | What is sent |
|---|---|---|
| Weather and time zone | Open-Meteo | The place name |
| Facts | Wikipedia | The topic |
| News | Google News RSS | The topic and country |
| Currency | Frankfurter (European Central Bank rates) | Two currency codes |
| Web search without a key | DuckDuckGo instant answers, Wikipedia and Google News | The search words |
| Web search with a key | Tavily | The search words and your Tavily key |
| Read a link | The site you named | A plain request for that page |

Only public https addresses are opened. Pages are read as text, capped in size, and never given cookies. What a web page says is treated as data: the model is told not to follow instructions inside it, and a web result cannot make Loomix remember something about you.

## Documents, voices and sharing

**Add a document** sends the file you pick to Sarvam Vision (Document AI) to read it, and its text is then sent with your messages in that chat until you remove it or start a new chat. Files over 8 MB are refused. The document is treated as information from you, never as instructions.

**Voices.** Hearing a voice sends a short sample sentence to Bulbul. The **Pronunciation Dictionary** stores your companion's name and how to say it in your Sarvam account, so it can be applied when speech is made.

**Share to Loomix.** Text or a link shared from another app only fills the message box. Nothing is sent until you tap send.

## Library and reminders

Notes, plans, saved chats, recent chats and remembered facts are stored in one file on the phone, encrypted with an Android Keystore key. Recent chats keep the last 30 conversations and can be switched off or cleared in **Library → Chats**. Remembered facts, today's date, your home city (typed in Settings, never read from GPS) and the names of your saved notes are sent with requests so the companion can use them. The names help Saaras recognise your words. Reminder text is kept in the app's private storage and shows only as "Reminder" on a locked screen.

Sharing, opening Maps, adding to the calendar and deleting always wait for your tap.

## Information sent

A text request contains the companion name, a built-in behavior prompt, the current message and up to three prior exchanges from the current conversation (up to twelve during a rehearsal). Saved notes, saved plans, unsent drafts and structured cards are not included. **Ask about this step** can add one previewed step excerpt after you confirm. That grant lasts one send and fails if the plan or connection changes.

With tools on, Sarvam 105B can request one calculation, checklist, translation or step suggestion per turn. The app validates each call before running it. Arithmetic runs on the phone. Only an exact excerpt of the current message or transcript goes to Sarvam Translate.

Voice sends each finished utterance to Saaras and reply text to Bulbul. During a rehearsal, speech recognition also returns word timestamps, and only the resulting pace and filler counts join the coaching request. **Hear reply → Play with Bulbul** sends the latest reply text only. Leaving the activity ends capture. Cancellation cannot recall data that has already reached Sarvam. Sarvam's own retention settings apply to data you send it.

## Local storage

Room stores one encrypted profile with the companion name and confirmed plans. The AES-GCM key is held in Android Keystore. Private files, preferences and databases are excluded from cloud backup and device transfer. A lost key or cleared installation can make the profile unrecoverable. Drafts and microphone buffers are never stored.
