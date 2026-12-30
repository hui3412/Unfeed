# Architecture

```
Compose screens (ui/)
      |
Repository + Room database (data/)      Transcriber (transcribe/) -> whisper.cpp (cpp/)
      |
MessagingProvider (messaging/)          the same for every service
      |                        |                    |
InstagramProvider       WhatsAppProvider       DemoProvider
      |                        |
unfeedcore.aar (Go):  core/igcore    core/wacore
                           |               |
              mautrix-meta instameow   whatsmeow
                           |               |
                       Instagram       WhatsApp
```

## Decisions

- **No Matrix server.** mautrix-meta contains a separate Instagram client, `instameow`, that doesn't need Matrix. It runs on the phone, so there is nothing to host, and no one else holds the messages.
- **Go to Kotlin as JSON.** `gomobile` only passes simple types. `core/igcore/model.go` and `messaging/Models.kt` hold the two sides.
- **The database is the only source for the screens.** Events are written first, then shown, so chats open without internet. A message counts as handled only after it is saved.
- **One account per service.** Each `Account` in `App.kt` has its own provider, repository and database. The screens merge the lists, and everything they open carries the service's name.
- **WhatsApp has no history to ask for.** Messages only arrive as events, so nothing is acknowledged before it is saved. `wacore` keeps the original messages, because replies, edits and downloads need them.
- **Sign-in through a web page.** The app takes the cookies Instagram sets after signing in, as mautrix-meta documents. Automatic password entry, captcha solving and pretending to be Instagram's Android app are left out on purpose.
- **Whisper is compiled in, models are downloaded.** Audio is cut at pauses into pieces of up to 24 seconds. The language is found per piece, which allows switching between English and French.

- **Calls are a separate part that is off by default.** `core/wacore/calls.go` connects `core/meowcaller` to the WhatsApp connection only if the setting is on. Kotlin's `call/` folder holds the state, the sound and the call screen. Sound crosses as 16-bit mono at 16 kHz.

## External infrastructure

None has to be set up. The app talks to Instagram and WhatsApp, and to Hugging Face for speech models. The update page is a set of plain files on GitHub Pages.

## Folders

| Path | |
|---|---|
| `core/` | Go engine and its build script |
| `core/meowcaller` | Adapted copy of the call library |
| `third_party/whisper.cpp` | Git submodule |
| `app/src/main/cpp` | Bridge from Kotlin to Whisper |
| `app/src/main/java/app/unfeed/messaging` | Interface for services |
| `…/instagram`, `…/whatsapp`, `…/demo` | The providers |
| `…/data` | Database, session, settings, media files |
| `…/call` | The one current call: state, sound, screen, background service |
| `…/transcribe` | Models, audio, queue |
| `…/notify` | Notifications and background connection |
| `…/web` | Which Instagram pages may open |
| `…/update` | Builds the new app file from the installed one and the changed parts |
| `…/ui` | Screens |
| `tools/` | Release build, update page |
