# Unfeed: notes for the next session

- The owner uses a phone or tablet, not a terminal. Give links and buttons, short answers. Say plainly what wasn't tested.
- Read `docs/ARCHITECTURE.md` and `docs/BUILDING.md`. Limits and test status are in `docs/FEASIBILITY.md`; keep it truthful.
- The app stays free of feeds, suggestions and tracking, and never gets around the security checks of Instagram or WhatsApp.
- **Signing key:** never commit it. The owner has it as `unfeed-signing-key-PRIVATE.zip`; ask for it before a release.
- Release: `tools/build.sh N`, then `tools/publish.sh build/Unfeed-N.apk`. N goes up by one.
- Instagram and WhatsApp are blocked in the cloud container, so a real sign-in can only be tested on the owner's phone. Ask for Settings > Connection log when something fails.
- Maven Central answers 429 in the container: copy `tools/mirror.init.gradle.kts` to `~/.gradle/init.d/`.
