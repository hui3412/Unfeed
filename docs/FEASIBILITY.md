# What works and what doesn't

Based on reading the source of [mautrix-meta](https://github.com/mautrix/meta) (the code behind Beeper's Instagram bridge) at commit `fcd011b4`, and on building and testing Unfeed.

**Nothing here has been tried with a real Instagram account yet.** "In the bridge" means the bridge's own code does it and Unfeed calls that code. The first sign-in on a real phone is the real test.

- **In the bridge**: supported by mautrix-meta, connected in Unfeed
- **Unfeed**: works on the phone, doesn't depend on Instagram
- **Web page**: not available in the bridge, so Unfeed opens that one page of instagram.com and blocks the way to the feed
- **No**: not in Unfeed

## Messages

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
| Calls | No | The bridge has no calls. Use Instagram |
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

## Notifications

Instagram's push service only delivers to Instagram's own app. The alternatives:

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
| Engine: reading messages, links, live changes, session, log cleaning (Go tests, made-up data) | Passed |
| Storage: order, unread counts, sending, retries, deletes (11 tests) | Passed |
| Web page limits (4 tests) | Passed |
| Cutting audio, key sentences (5 tests) | Passed |
| Every screen with demo data, dark and light (simulated Android) | Passed |
| Transcription code with the real models: one English recording, one French computer voice | Correct with all three smaller models, except one word with "Balanced". Speed on a phone not measured |
| Update page in Chromium: version 1 to 2 | Rebuilt file identical, 2.6 MB downloaded instead of 23.5 MB |
@EMU@
| Real Instagram account | **Not tested** |
| Real phone, battery, background | **Not tested** |

## Left for later versions

More messaging services, encrypted backup, a Matrix server, a written summary by a local language model.
