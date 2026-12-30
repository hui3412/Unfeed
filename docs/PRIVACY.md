# Privacy and security

Unfeed has no server, no ads, no statistics and no crash reports.

## On your phone

| What | Protection |
|---|---|
| Instagram session | Encrypted (AES-256-GCM) with a key kept by the Android Keystore |
| WhatsApp keys and the last messages, which are needed for replies and edits | In a database in the app's private storage. Not encrypted a second time |
| Messages, transcripts, media, settings | In the app's private storage, which other apps can't read. Android's own disk encryption covers it while the phone is locked after a restart. No extra password |
| Cookies of Instagram pages you open | In the app's private web storage |
| Speech models | Public files, checked by SHA-256 |

None of it goes into Android's backup or a phone-to-phone transfer. The password is typed on Instagram's page and never stored by Unfeed.

**Sign out** or **Unlink** (Settings) ends the session at the service and deletes its messages, transcripts, media, keys and cookies from the phone. Transcripts and media can also be deleted on their own (Settings > Storage), and a chat from its menu.

## What leaves the phone

| To | What |
|---|---|
| Instagram | What you send, search and open; read receipts and typing unless turned off; your internet address |
| WhatsApp | What you send, search and open; read receipts, typing and being online unless turned off; your internet address. Messages are end-to-end encrypted, so WhatsApp can't read them |
| WhatsApp's call servers | Only during a call: your voice, encrypted between you and the other person, and your internet address |
| Hugging Face | Your internet address, only when you download a speech model |
| GitHub | Your internet address, only when you open Settings > Update or the website. The app file you have is read on the phone and not uploaded |

Voice messages are never sent to a transcription service.

## Safeguards

- Instagram pages open in a closed view: other sites, the feed, Explore and Reels are blocked. Normal links open in your browser.
- Only encrypted connections (HTTPS) are allowed.
- A document from a chat is only opened when you tap it, in an app on your phone. Unfeed doesn't open app files (APK).
- The connection log leaves out phone numbers, cookies, tokens, links and message text, and is never saved.
- The microphone is only used while you record a voice message or are in a call you made or answered.
- Unfeed may ask Android to install its own updates. Nothing is downloaded or installed without a tap, and it doesn't look for updates by itself.
- Updates are checked against the published SHA-256, and Android only accepts them with the same signing key.

## Risks

- Unfeed isn't an official Instagram app, and Instagram's terms don't allow unofficial ones. Instagram can log you out, ask you to confirm it's you, or **limit or disable your account**. If your account matters a lot, try another one first.
- The same goes for WhatsApp: its terms don't allow unofficial apps, and it can **block your number for a while or for good**.
- Calls inside Unfeed are off until you turn them on. They use another unofficial library, which may raise that risk.
- When Instagram asks for a check, Unfeed stops and shows Instagram's own page. It doesn't try to get around it.
- Both can change something any day and break Unfeed until it is updated.
- Someone who can unlock your phone can read your messages in Unfeed. There is no app lock yet.
