# Building a new version

Needs Linux, JDK 21, Go 1.27, and the Android SDK in `ANDROID_HOME` with `platforms;android-37.1`, `build-tools;36.0.0`, `ndk;29.0.14206865` and `cmake;3.31.6`.

```bash
git clone --recurse-submodules https://github.com/hui3412/Unfeed.git && cd Unfeed
(cd core && go test ./igcore)
core/build-android.sh                  # app/libs/unfeedcore.aar, about a minute
./gradlew :app:testDebugUnitTest       # tests and screenshots in app/build/screens

export UNFEED_KEYSTORE=/path/unfeed.p12 UNFEED_KEYSTORE_PASS_FILE=/path/signing.pass
tools/build.sh 2                       # build/Unfeed-2.apk
tools/publish.sh build/Unfeed-2.apk    # update page
```

The version is a whole number and has to go up each time.

If Maven Central refuses downloads, copy `tools/mirror.init.gradle.kts` to `~/.gradle/init.d/`. For the emulator, build with `core/build-android.sh android/amd64` and `-Pemulator`.

## Signing key

Never commit it. Android accepts an update only with the same key, so a lost key means uninstalling the app and starting over. `publish.sh` refuses an APK signed with a different one.

## Update page

`tools/updater/make_update.py` cuts the APK into pieces named by their SHA-256. The page (`tools/updater/web`) finds the pieces the old APK already has, downloads the rest and checks the result. The app does the same in `update/Updater.kt`, with its own installed file. So the address in `UPDATE_PAGE` and the format of `manifest.json` have to stay readable for older versions.

The page lives on the `gh-pages` branch, always as a single commit.

GitHub Pages must be on: repository Settings > Pages > Deploy from a branch > `gh-pages`, `/ (root)`. For a private repository this needs a paid GitHub plan.

## Updating mautrix-meta

When Instagram changes something, the fix usually arrives there first.

```bash
cd core && go get go.mau.fi/mautrix-meta@main && go mod tidy && go test ./igcore && ./build-android.sh
```
