# Loomix

Loomix is a local-first AI companion for Android. Give it a name, talk through an idea, and choose what it should remember when you come back.

A cinematic holographic human companion appears above the conversation. Hologram and Illustrated show the same portrait. It blinks, looks toward the workspace, tilts while thinking, and moves its mouth while it talks. Tap it to acknowledge. Your conversation and workspace sit below the companion, so you can keep it in view while you read or edit a plan.

## Turn an idea into a plan

> “Plan a photo walk in three steps.”

With workspace tools enabled, your companion can turn that request into an interactive checklist. Edit a step, mark it done, or ask how the plan should change if it rains. You decide which edits to share in the next message.

You can also compare options, highlight a sentence for a follow-up, or ask for a calculation or translation. Move from planning a trip to rehearsing a talk with the same companion.

## Talk or type

Start a voice session once. Loomix captions each turn after you finish speaking and listens again after it replies. Tap to interrupt or switch to typing. To listen with the microphone off, choose **Hear reply**.

Choose English or Hindi for spoken replies and set how your companion pronounces its name. In **Settings**, you can also pause motion, switch between Hologram and Illustrated, or enlarge the conversation text. Both appearances show the same companion.

## Pick up where you left off

In **Memory**, give each topic its own note. For the photo walk, you might save “I have an hour before sunset and want to practise shooting reflections.” Switch topics to work on your talk. When you come back to photography, **Resume from your note** lets you review that detail before adding it to a new message.

You can correct a note, set it to expire after seven days, or forget it. Loomix encrypts your companion’s name, topics, saved notes and confirmed plans on the device. Drafts, transcripts and unsaved checklist edits last only for the current session.

Choose **Save plan on device** to preview and confirm one plan per topic. You can also create a blank plan from **Workspace**. When you return, **Resume** opens the saved plan for the active topic, including after the app restarts. You can edit, check off, or delete that plan.

For a reminder to return, schedule a **One-time check-in** in **Settings**. The notification keeps conversation details private.

## Choose where replies happen

- **On device** — Import a Qwen2.5 model for offline text replies. It uses the active topic’s note and never switches to the cloud automatically.
- **With Sarvam** — The personal debug build offers optional cloud conversation with Sarvam 105B, speech recognition with Saaras, spoken replies with Bulbul, and translation with Sarvam Translate. Voice and workspace tools require a direct connection and a personal API key.

Cloud access is off by default. **Memory → Next request** shows which recent exchanges and saved note will accompany your message. Saved notes stay out of cloud requests unless you enable sharing or include them in the message yourself.

[Android setup](docs/setup.md) · [Personal Sarvam key setup over USB](docs/setup.md#direct-connection) · [Privacy and security](SECURITY.md) · [Verification and limitations](docs/verification.md)
