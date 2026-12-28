# Adding a messaging service

1. **Check it first.** Look for a maintained open-source client library, its licence, how it signs in, and what the service allows. Write the result into `FEASIBILITY.md`.
2. **Engine.** If the library is in Go, add a package next to `core/igcore` and list it in `core/build-android.sh`. All Go code must be in one AAR, since an app can hold only one Go runtime. A Kotlin library can be used directly.
3. **Provider.** Implement `messaging/MessagingProvider.kt` in its own package. `demo/DemoProvider.kt` is the smallest example, `instagram/InstagramProvider.kt` the real one.
   - Wait for `Listener.onEvent`, and deliver a message again if it throws.
   - Throw `ProviderException` with one of the existing codes.
   - Say what the service can't do in `Capabilities`. The screens don't check it yet, since Instagram can do all of it.
   - Put extras such as Stories in a module like `StoriesModule`, not in the shared interface.
4. **Sign-in.** Use the service's own page or method. Keep the session in `SecureStore`.
5. **Tests.** Add the provider's message formats to its tests; `RepositoryTest` covers what happens after that.

## Not ready yet

The app holds one account at a time: `App.account`, the session file and the database belong to a single provider. For several, give each account its own ID, session file and database, and merge their lists in the inbox. Messages keep their provider's ID, so nothing in the interface has to change.
