# Loomix

Loomix is a voice-first AI companion for Android, built on Sarvam. Name it, talk to it, and it answers aloud in English or Hindi.

It uses four Sarvam services: Saaras for speech recognition, Sarvam 105B for conversation, Bulbul for spoken replies and Sarvam Translate for translation. Nothing runs on the phone except voice detection, calculations and your saved plans. A Sarvam API key is required.

The companion portrait stays in view above the conversation. Its eyes follow your finger, it leans in as you speak and it moves its jaw with the sound of its reply.

## What it does

- **Talk.** Start a voice session once. Loomix transcribes each turn after you finish speaking, replies aloud and listens again. Speak over it or tap to interrupt. You can also type.
- **Plan.** Ask for a plan and Sarvam 105B can return an interactive checklist. Edit steps, mark them done, and save one plan per conversation on the phone.
- **Ask about one step.** Select a saved step and ask for a rewrite. Only that excerpt joins the next message, and only after you confirm. A suggested rewrite shows both versions before you apply it.
- **Calculate and translate.** With tools on, arithmetic runs on the phone and translation goes to Sarvam Translate.
- **Check in.** Schedule one reminder for an unfinished step. The notification keeps the details private.

Saved plans and the companion's name are encrypted on the phone. Drafts and unsaved checklist edits last for the session.

## Build

The personal debug build is the only build that can reach Sarvam. The unsigned release build requests neither internet nor microphone access.

See [setup](docs/setup.md) for build, test and key provisioning, [SECURITY.md](SECURITY.md) for what leaves the phone, and [verification](docs/verification.md) for what has been checked and what has not.
