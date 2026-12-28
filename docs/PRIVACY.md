# Privacy and security

Unfeed has no server, no ads, no statistics and no crash reports.

## On your phone

| What | Protection |
|---|---|
| Instagram session | Encrypted (AES-256-GCM) with a key kept by the Android Keystore |
| Messages, transcripts, media, settings | In the app's private storage, which other apps can't read. Android's own disk encryption covers it while the phone is locked after a restart. No extra password |
| Cookies of Instagram pages you open | In the app's private web storage |
| Speech models | Public files, checked by SHA-256 |

None of it goes into Android's backup or a phone-to-phone transfer. The password is typed on Instagram's page and never stored by Unfeed.

**Sign out** (Settings) ends the session at Instagram and deletes messages, transcripts, media and cookies. Transcripts and media can also be deleted on their own (Settings > Storage), and a chat from its menu.

## What leaves the phone

| To | What |
|---|---|
| Instagram | What you send, search and open; read receipts and typing unless turned off; your internet address |
| Hugging Face | Your internet address, only when you download a speech model |
| GitHub | Your internet address, only when you open the update page. The old app file is read inside the browser and not uploaded |

Voice messages are never sent to a transcription service.

## Safeguards

- Instagram pages open in a closed view: other sites, the feed, Explore and Reels are blocked. Normal links open in your browser.
- Only encrypted connections (HTTPS) are allowed.
- The connection log leaves out cookies, tokens, links and message text, and is never saved.
- Updates are checked against the published SHA-256, and Android only accepts them with the same signing key.

## Risks

- Unfeed isn't an official Instagram app, and Instagram's terms don't allow unofficial ones. Instagram can log you out, ask you to confirm it's you, or **limit or disable your account**. If your account matters a lot, try another one first.
- When Instagram asks for a check, Unfeed stops and shows Instagram's own page. It doesn't try to get around it.
- Instagram can change something any day and break Unfeed until it is updated.
- Someone who can unlock your phone can read your messages in Unfeed. There is no app lock yet.
