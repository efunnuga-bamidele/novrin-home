# Novrin Home for Android

**Not finished.** The app opens and shows only its name: the screens are not built yet. Behind them everything is
there: pairing, several servers, the state of each one (`model/HomeModel.kt`) and the alerts in the background (`alerts/`).
What the app will do is in `../docs/design.md`.

## Build it

You need Java 17 and the Android SDK with `platforms/android-35` and `build-tools/34.0.0`.

    export JAVA_HOME=<your Java 17>
    export ANDROID_HOME=<your Android SDK>
    ./gradlew testDebugUnitTest
    ./gradlew assembleDebug assembleRelease

Test pictures are written to `app/build/outputs/roborazzi`. The version number comes from `../VERSION`.
Gradle never downloads parts of the Android SDK here (`android.builder.sdkDownload=false`): it stops and names what is missing.

The other Novrin apps use newer build tools (Android Gradle Plugin 9.5.3), which need `build-tools/36.0.0`. With that
installed, this app can move to the same versions: see `gradle/libs.versions.toml`.

## Signing

Without these variables `assembleRelease` makes an unsigned APK, which Android does not install:
`ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`.
Never put a key or a password in this folder.
