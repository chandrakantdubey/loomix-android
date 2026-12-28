# Loomix

Loomix is an AI companion for Android. Give it a name, talk through an idea, and choose what it should remember when you come back.

Your companion stays in view above the conversation. Drag across the portrait and its eyes follow your finger before its head turns. Tap for a nod. It leans in as you speak, moves its jaw with the sound of its reply and glances down at the workspace. When you finish the last step of a saved plan, watch for a double nod.

## Turn an idea into a plan

> “Plan a photo walk in three steps.”

With workspace tools enabled, your companion can turn that request into an interactive checklist. Edit a step, mark it done, or ask how the plan should change if it rains. You decide which edits to share in the next message.

You can also compare options, highlight a sentence for a follow-up, or ask for a calculation or translation. Move from planning a trip to rehearsing a talk with the same companion.

On a saved or draft plan, **Ask about this step** previews the selected step and progress count. Only that excerpt can join the next message, and only after you confirm. Editing the plan, switching topics, stopping, or changing providers cancels the grant.

For example, select “Practise my opening” and ask “Can you turn this into one thing I can do in five minutes?” With Sarvam tools enabled, a saved step can receive a suggested rewrite. **Review change** shows both versions. Apply it, decline it or undo the saved change from the same review.

## Talk or type

Start a voice session once. Loomix captions each turn after you finish speaking and listens again after it replies. Tap to interrupt or switch to typing. To listen with the microphone off, choose **Hear reply**.

Choose English or Hindi for spoken replies and set how your companion pronounces its name. In **Settings**, you can also pause motion, switch between Hologram and Illustrated, or enlarge the conversation text. Both appearances show the same companion.

## Pick up where you left off

In **Memory**, give each topic its own note. For the photo walk, you might save “I have an hour before sunset and want to practise shooting reflections.” Switch topics to work on your talk. When you come back to photography, **Resume from your note** lets you review that detail before adding it to a new message.

Choose **Memory → Reply style** to ask for brief answers, concrete examples or encouragement in just this topic. Review the instruction before saving it. Your selected provider receives it with each message in the topic. Choose **Default** and **Remove style** to clear it.

You can correct a note, set it to expire after seven days, or forget it. Loomix encrypts your companion’s name, topics, saved notes and confirmed plans on the device. Drafts and unsaved checklist edits last only for the current session.

Choose **Save plan on device** to keep one plan per topic. You can also start from **Workspace → Write my own plan**. When you return, the home screen shows the next unfinished step. Tap **Done** to check it off. **Undo** stays available for five seconds.

Tap the plan title to open the checklist. Tap a step’s number to change its completion status or its text to select it for a question or reminder. **Edit plan** lets you change the wording, add steps or delete the plan. You can remove a selected step from your next message without losing your draft.

Conversation history lasts for the session by default. **Save conversations across topics** keeps the current conversation and future turns in an encrypted archive on this phone. Opening a saved conversation does not share it with a provider. Choose **Keep next turn out of history** before speaking or typing to exclude that exchange from the archive, exports and follow-up requests. Your selected provider still receives that request.

To pick up an earlier conversation, choose a reply provider and tap **Continue from here** under an eligible exchange in **History** or the latest reply. Review the excerpt and choose **Use for next question**. Ask your follow-up by text or, with direct voice enabled, by speaking. **Remove** clears the selection and keeps your draft.

To return to an unfinished step, open a saved plan, select the step and choose **Remind me about this step**. Review the text, timing and quiet hours, then tap **Schedule check-in**. The notification keeps the details private. Opening it after unlocking takes you back to the selected step.

Loomix holds one check-in at a time. You can change or cancel it in **Settings**. Completing or removing the step cancels its reminder. Android may delay delivery. Loomix skips reminders during enabled quiet hours or when they are at least 30 minutes late.

## Choose where replies happen

- **On device** — Import a Qwen2.5 model for offline text replies. It uses the active topic’s note and never switches to the cloud automatically.
- **With Sarvam** — The personal debug build offers optional cloud conversation with Sarvam 105B, speech recognition with Saaras, spoken replies with Bulbul, and translation with Sarvam Translate. Voice and workspace tools require a direct connection and a personal API key.

Cloud access is off by default. **Memory → Next request** shows the same user fields the next send will use, including why a note, earlier turn, or saved plan was left out. Saved notes stay out of cloud requests unless you enable sharing or include them in the message yourself. Saved plans are never included unless you approve one step.

[Android setup](docs/setup.md) · [Personal Sarvam key setup over USB](docs/setup.md#direct-connection) · [Privacy and security](SECURITY.md) · [Verification and limitations](docs/verification.md)
