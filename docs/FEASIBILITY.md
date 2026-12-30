# What works and what doesn't

Based on reading the source of [mautrix-meta](https://github.com/mautrix/meta) (the code behind Beeper's Instagram bridge) at commit `fcd011b4`, and on building and testing Unfeed. WhatsApp uses [whatsmeow](https://github.com/tulir/whatsmeow), by the same author.

The owner uses version 4 with real accounts and reports that it works. Not every row below has been checked one by one that way. "In the bridge" means the bridge's own code does it and Unfeed calls that code.

- **In the bridge**: supported by mautrix-meta, connected in Unfeed
- **Unfeed**: works on the phone, doesn't depend on Instagram
- **Web page**: not available in the bridge, so Unfeed opens that one page of instagram.com and blocks the way to the feed
- **No**: not in Unfeed

## Instagram messages

| Feature | Status | Notes |
|---|---|---|
| Sign in | Web page | On Instagram's own page. Unfeed never sees the password |
| Direct messages and groups | In the bridge | |
| Send and receive text, photos, videos, voice | In the bridge | |
| Replies, reactions, edit, unsend | In the bridge | Instagram limits how long a message can be edited |
| Read receipts, typing | In the bridge | Can be turned off |
| Older messages | In the bridge | Loaded as you scroll up |
| Message requests, mute, unread | In the bridge | |
| Shared posts, Reels, Stories in a chat | In the bridge | Opens only that one |
| Finding people | In the bridge | |
| Searching messages and transcripts | Unfeed | Only what is already saved on the phone |
| View-once photos | No | Only shows that there is one. Open it in Instagram, so its rules are respected |
| Calls | Official app | The bridge can't carry sound or video. The call button opens the chat with that person in Instagram. Calls to you ring there too |
| Creating groups, changing members | No | Not connected yet |

## Stories, Reels, Notes, profiles

| Feature | Status | Notes |
|---|---|---|
| One Reel or post from a chat | In the bridge | Stops at the end, nothing follows it |
| Someone's Story | In the bridge | Only for people you chat with. The bridge has no list of everyone you follow. Viewing isn't reported, so you won't be in the viewer list |
| Notes | Web page | |
| Profiles and their posts | Web page | |
| Comments and likes | Web page | On the single post's page |
| Posting a Story | No | Not in the bridge. Use Instagram |
| Home feed, Explore, Reels tab, suggestions, ads | Left out on purpose | |

## WhatsApp

Unfeed joins as one of the up to four linked devices, like WhatsApp on a computer. WhatsApp stays on your main phone and has to be opened there at least every 14 days, or WhatsApp unlinks the others.

| Feature | Status | Notes |
|---|---|---|
| Linking | In the library | With a code you enter in WhatsApp. Accounts that must confirm with a passkey can't be linked |
| Chats and groups, text, photos, videos, voice, documents | In the library | End-to-end encrypted, as in WhatsApp. Sending is limited to photos, videos and voice |
| Replies, reactions, edit, delete for everyone | In the library | |
| Read receipts, typing | In the library | Can be turned off. Typing also shows you as online while Unfeed is open |
| Disappearing messages | In the library | Unfeed deletes them on time, with their transcript |
| Older messages | Limited | Only what your phone sends right after linking. WhatsApp decides how much |
| Transcribing voice messages | Unfeed | Same as for Instagram |
| Finding people | In the library | By contact name or full phone number |
| Polls, events, contacts, places | Limited | Shown as text. You can't vote |
| View-once photos | No | Only shows that there is one. Open it in WhatsApp |
| Status updates, channels | Left out on purpose | |
| Voice calls with one person | Experimental, off by default | Settings > Calls. Carried by [meowcaller](https://github.com/purpshell/meowcaller), a young unofficial library. **No real call has been made with it in Unfeed yet.** It may raise the risk of WhatsApp blocking the number. Never rely on it in an emergency. While it's off, the call button opens WhatsApp |
| Incoming calls | Experimental | Only ring in Unfeed while it's connected ("At once"). The WhatsApp app rings too |
| Video and group calls | Official app | They only ring in WhatsApp |
| Creating groups, changing members | No | Use WhatsApp |
| Archived chats | Limited | Shown with the others |

## Notifications

The push services of Instagram and WhatsApp only deliver to their own apps. The alternatives:

| Mode | How |
|---|---|
| At once | Unfeed stays connected. Android requires a small permanent notification |
| About every 15 minutes | Android decides the exact time |
| Only while open | No battery use in the background |

How reliable "At once" is over days depends on the phone brand and is **not tested**, so don't count on it for anything urgent.

## Voice messages into text

| Feature | Status | Notes |
|---|---|---|
| Transcribe on the phone | Unfeed | Whisper, no upload |
| English, French, both in one message, about 100 languages | Unfeed | Language is found separately for each stretch of up to 24 seconds |
| Automatic, copy, search | Unfeed | |
| Translation | Unfeed | Only **into English**. Whisper has no other direction. It can get details wrong: in a test, 18:00 became "8 p.m." |
| Summary | Unfeed | Picks the key sentences. It doesn't write new text |

## What has been tested

| Test | Result |
|---|---|
| Instagram engine: reading messages, links, live changes, session, log cleaning (Go tests, made-up data) | Passed |
| WhatsApp engine: message types, order, edits and deletes only by their sender, disappearing messages, first sync, log cleaning (Go tests, made-up data) | Passed |
| Storage: order, unread counts, sending, retries, deletes, disappearing messages, update from version 1 (18 tests) | Passed |
| Web page limits (4 tests) | Passed |
| Cutting audio, key sentences (5 tests) | Passed |
| Every screen with demo data, dark and light (simulated Android) | Passed |
| Transcription code with the real models: one English recording, one French computer voice | Correct with all three smaller models, except one word with "Balanced". Speed on a phone not measured |
| Update page in Chromium: version 1 to 2 | Rebuilt file identical, 11.2 MB downloaded for a 30.7 MB app, because the whole engine changed for WhatsApp. A small change took 2.6 MB |
| Release app on an emulated Android 11 phone: demo, settings, update from version 1 to 2 with its data | Works |
| Updating from inside the app there: download, cancel, install, data kept | Works. The switch that allows installs from Unfeed was set by command, since that Android has no settings app |
| Call button: the right person and app (simulated Android) | Passed. **Not tested** with the real Instagram and WhatsApp apps |
| Calls: states, ringing, missed, answered elsewhere, one at a time, the call screens (simulated Android, made-up calls) | Passed |
| Call engine: refused while off, for groups and offline; sound cutting; a recording through the call's sound format and back (Go tests) | Passed. Loudness over time 0.996 alike, 23 times faster than live on a computer |
| meowcaller's own tests | **Not run** |
| Demo call in the release app on an emulated Android 11 phone: start, sound path, background, mute, speaker, hang up | Works. Nobody listened to the sound |
| A real WhatsApp call | **Not tested** |
| WhatsApp engine in the release app there | Starts and says it can't connect, since WhatsApp is blocked in the test environment. Linking itself is **not tested** |
| Transcription in the app there | Reads the recording, loads the model and calculates, but was stopped after 25 minutes because the emulator is too slow. **No result seen inside the app yet** |
| Real Instagram and WhatsApp account, version 4 | Works, says the owner. No details per feature |
| Battery and background over days | **Not tested** |

## Left for later versions

Other messaging services, encrypted backup, a Matrix server, a written summary by a local language model.
