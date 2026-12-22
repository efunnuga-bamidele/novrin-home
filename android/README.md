# Novrin Home for Android

Shows on an Android phone or tablet how your home server is doing: its disks, temperatures, apps and services, VPN
devices, backups, alerts and the last 24 hours. It needs Android 10 or newer and always looks dark.
How the server and its apps talk to each other is in `../docs/design.md`.

- **Pair**: run `novrin-home-server pair` on the server, then scan the QR code, open the link, or type the address and
  the code. A link is always asked about first. The app keeps to the certificate it paired with.
- **Several servers**: each with its own state. Numbers that are not from now are grey, with the time they are from.
- **Settings**: pair again, forget a server, see and remove the apps that are paired with it, and turn notifications on.
- The phone must reach the server: at home, or through your VPN.

## Build it

You need Java 17 and the Android SDK with `platforms/android-35` and `build-tools/34.0.0`.

    export JAVA_HOME=<your Java 17>
    export ANDROID_HOME=<your Android SDK>
    ./gradlew testDebugUnitTest
    ./gradlew assembleDebug lintDebug assembleRelease

Test pictures are written to `app/build/outputs/roborazzi`. The version number comes from `../VERSION`.
Gradle never downloads parts of the Android SDK here (`android.builder.sdkDownload=false`): it stops and names what is missing.

The other Novrin apps use newer build tools (Android Gradle Plugin 9.5.3), which need `build-tools/36.0.0`. With that
installed, this app can move to the same versions: see `gradle/libs.versions.toml`.

## Install it by hand

`assembleDebug` writes `app/build/outputs/apk/debug/app-debug.apk`. Copy it to the phone, open it there with the Files
app, and allow that app to install unknown apps when Android asks. Or, with USB debugging turned on:

    adb install -r app/build/outputs/apk/debug/app-debug.apk

A debug APK is signed with a key of the computer that built it. Android refuses an update signed with another key: remove
the app first, then pair again, because removing it also removes its servers.

## Alerts while the app is closed

Turn on "Notifications" in Settings. Android asks for permission once; after two refusals it no longer asks, and the way
is through the settings of Android. The phone then asks each server for new alerts about every 15 minutes. Nothing is sent
through a service on the internet, so an alert can come later than that:

- Android waits longer when the phone lies still for a long time, saves battery, or when the app is seldom opened.
- Some makers stop apps in the background. Allow this app to use the battery without limits if alerts stay away.
- Without a network the phone does not ask, and away from home it reaches the server only through the VPN.
- After "Force stop" in the settings of Android nothing is asked until the app is opened again.

A server that cannot be reached is not an alert: the app says so when it is opened.

## Not tested yet

The tests run on a computer, with Android 15 imitated by Robolectric. Nobody has tried these on a real phone or tablet:

- installing and updating the APK, and Android 10 to 14 and 16
- scanning a QR code with a real camera, and opening a pairing link from another app
- keys in the hardware of the phone (the tests use keys in memory)
- pairing with a real server over Wi-Fi and through the VPN
- background alerts over hours and days, and after a restart
- TalkBack, and touch in general

## Signing

Without these variables `assembleRelease` makes an unsigned APK, which Android does not install:
`ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`.
Never put a key or a password in this folder.
