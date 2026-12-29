# Loomix

Loomix is a voice-first AI companion for Android, built on [Sarvam](https://www.sarvam.ai). Name it, talk to it, and rehearse the conversations that matter. It listens and answers aloud in 11 Indian languages and English.

**Bring your own key.** Loomix has no server and no shared key. You paste your own Sarvam API key into the app, and usage is billed to your Sarvam account. Get a key at the [Sarvam dashboard](https://indus.sarvam.ai/key-management).

## Download

Get the signed APK from the [latest release](https://github.com/chandrakantdubey/loomix-android/releases/latest). Android 8.0 or newer. Open the app, tap **Add your Sarvam key**, paste the key and tap **Save and connect**.

## What it does

- **Rehearse.** Choose Interview, Pitch, Hard conversation or Speak a language. Your companion plays the other side by voice, remembers the whole rehearsal, and when you tap **End** it coaches you aloud. Coaching includes your speaking pace and filler words, measured from Saaras word timestamps.
- **Talk.** Start a voice session once. Loomix transcribes each turn, replies aloud and listens again. Speak over it to interrupt.
- **Speak your language.** Replies follow the language you speak, or you can pick one in Settings: English, Hindi, Bengali, Gujarati, Kannada, Malayalam, Marathi, Odia, Punjabi, Tamil or Telugu.
- **Ask anything current.** Weather, news, a quick fact from Wikipedia, currency rates, the time in another city and web search with sources, all by voice. Web search is live with an optional free Tavily key.
- **Keep what matters.** Say "save this plan", "note that down", "save our chat" or "remember my interview is Friday". Everything lands in the **Library**: saved items, recent chats, what Loomix remembers about you and your rehearsals. Search it, share it, continue a chat or delete it.
- **Bring your own material.** Add a CV, job description or any PDF or photo of a page. Sarvam Vision reads it and your rehearsal gets specific to it. Share text or a link from any app to Loomix to summarise it.
- **Your voice, your pronunciation.** Hear and pick a Bulbul voice for each language, and have your companion's name said correctly with Sarvam's Pronunciation Dictionary.
- **Get things done.** Reminders and timers in your own words, a prefilled calendar event, directions in Maps, and sharing a note to any app. Anything that sends, opens or deletes waits for your tap.
- **Plan.** Ask for a plan and get an interactive checklist. Save one plan per conversation on the phone, ask about a single step, and set one private reminder.
- **Calculate and translate.** Arithmetic and unit conversion run on the phone, and transliteration (for example romanised Hindi into Devanagari) uses Sarvam. Translation uses Sarvam Translate.

The companion portrait follows your finger, leans in as you speak, moves its jaw with its voice and shows a halo that ripples while it listens, sweeps while it thinks and swells while it speaks.

## Sarvam services used

| Service | Model | Used for |
|---|---|---|
| Speech to text | `saaras:v4` | Your spoken turns, detected language, word timestamps |
| Chat | `sarvam-105b-conversations` | Conversation, role play, coaching, tools |
| Text to speech | `bulbul:v4-flash` | Spoken replies in 11 languages |
| Translate | Sarvam Translate | Translation tool |
| Language identification | `text-lid` | Checking that a pasted key works |

See [setup](docs/setup.md) to build from source, [SECURITY.md](SECURITY.md) for what leaves the phone, and [verification](docs/verification.md) for what has been tested.
