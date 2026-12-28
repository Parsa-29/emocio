# Installation

Check [Emocio releases](https://github.com/Parsa-29/emocio/releases) for a published APK. If there is no APK attached, follow the build steps below. A source archive cannot be installed as an Android app.

## Build on a Mac

Use Android Studio, JDK 17, Android SDK 36, Build Tools 35.0.0 and NDK 27.1.12297006. Set `ANDROID_HOME` to the SDK and put platform-tools, Python 3, BSD tar, cpio, mke2fs and curl on your PATH. The first build downloads Gradle dependencies and pinned runtime archives.

```sh
git clone https://github.com/Parsa-29/emocio.git
cd emocio
./gradlew :app:assembleDebug
```

## Install on a dedicated emulator

Start the [ARM64 test profile](requirements.md). Run `adb devices` and check the emulator serial. Replace `emulator-5580` below with that serial. Keep this debug build on your test device.

```sh
adb -s emulator-5580 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5580 shell am start -n dev.emocio/.MainActivity
```

## Open Linux

On **Agent server**, choose **Start Linux terminal**. A smaller installer build shows **Set up my server** and downloads its runtime on first use. Keep it open until the shell appears. Continue with the [first project](quickstart.md).
