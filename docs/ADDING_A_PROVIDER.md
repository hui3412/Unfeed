# Adding a messaging service

1. **Check it first.** Look for a maintained open-source client library, its licence, how it signs in, and what the service allows. Write the result into `FEASIBILITY.md`.
2. **Engine.** If the library is in Go, add a package next to `core/igcore` and list it in `core/build-android.sh`. All Go code must be in one AAR, since an app can hold only one Go runtime. A Kotlin library can be used directly.
3. **Provider.** Implement `messaging/MessagingProvider.kt` in its own package. `demo/DemoProvider.kt` is the smallest example, `instagram/InstagramProvider.kt` and `whatsapp/WhatsAppProvider.kt` the real ones. `messaging/GoEvents.kt` reads the events of the Go engines.
   - Wait for `Listener.onEvent`, and deliver a message again if it throws.
   - Throw `ProviderException` with one of the existing codes.
   - Say in `Capabilities` how the service differs, for example that it has no old messages to ask for.
   - Put extras such as Stories in a module like `StoriesModule`, not in the shared interface.
4. **Sign-in.** Use the service's own page or method. Keep a session in `SecureStore`, or a database of keys in `noBackupFilesDir`.
5. **Tests.** Add the provider's message formats to its tests; `RepositoryTest` covers what happens after that.

## Connecting it to the app

- `App.kt`: a `make…()` function that creates the account, what starts it, and what signing out deletes.
- `ui/People.kt` (`AddAccounts`), `ui/Welcome.kt` and a route in `ui/Root.kt` for signing in.
- `ui/Common.kt` (`ServiceBadge`): its colour and symbol.
- There is one account per service. For two of the same service, databases and routes need an account ID instead of the service's name.
