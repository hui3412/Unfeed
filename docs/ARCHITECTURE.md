# Architecture

```
Compose screens (ui/)
      |
Repository + Room database (data/)      Transcriber (transcribe/) -> whisper.cpp (cpp/)
      |
MessagingProvider (messaging/)          the same for every service
      |                     |
InstagramProvider       DemoProvider
      |
unfeedcore.aar  (core/igcore, Go)
      |
mautrix-meta pkg/instameow  ->  Instagram
```

## Decisions

- **No Matrix server.** mautrix-meta contains a separate Instagram client, `instameow`, that doesn't need Matrix. It runs on the phone, so there is nothing to host, and no one else holds the messages.
- **Go to Kotlin as JSON.** `gomobile` only passes simple types. `core/igcore/model.go` and `messaging/Models.kt` hold the two sides.
- **The database is the only source for the screens.** Events are written first, then shown, so chats open without internet. A message counts as handled only after it is saved.
- **Sign-in through a web page.** The app takes the cookies Instagram sets after signing in, as mautrix-meta documents. Automatic password entry, captcha solving and pretending to be Instagram's Android app are left out on purpose.
- **Whisper is compiled in, models are downloaded.** Audio is cut at pauses into pieces of up to 24 seconds. The language is found per piece, which allows switching between English and French.

## External infrastructure

None has to be set up. The app talks to Instagram, and to Hugging Face for speech models. The update page is a set of plain files on GitHub Pages.

## Folders

| Path | |
|---|---|
| `core/` | Go engine and its build script |
| `third_party/whisper.cpp` | Git submodule |
| `app/src/main/cpp` | Bridge from Kotlin to Whisper |
| `app/src/main/java/app/unfeed/messaging` | Interface for services |
| `…/instagram`, `…/demo` | The two providers |
| `…/data` | Database, session, settings, media files |
| `…/transcribe` | Models, audio, queue |
| `…/notify` | Notifications and background connection |
| `…/web` | Which Instagram pages may open |
| `…/ui` | Screens |
| `tools/` | Release build, update page |
