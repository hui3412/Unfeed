# meowcaller in Unfeed

Copy of https://github.com/purpshell/meowcaller at commit `c1b157f253b1b185f6e4e8a0f1ddfeeebb2c610f` (MIT, see `LICENSE`).

Changed here:

- It uses `go.mau.fi/whatsmeow`, the original library, instead of the fork `github.com/polymorfa/hypermeow`. So one library handles the account.
- Tests, examples, documents and the diagnostics server are left out. Its own tests have not been run against this combination.

To update: copy a newer commit the same way, then turn calls on in the app. If `HookError()` fails there, whatsmeow changed the part that calls hook into.
