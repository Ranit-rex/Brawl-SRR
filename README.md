# Brawl SSR APK Builder

Native Android APK builder. The app compiles selected Android Gradle projects **on the Android phone itself**. The target project's APK is not built by GitHub Actions, Render, or a remote build server.

## On-device build flow

1. Install the local ARM64 build toolchain once from the app (roughly 300 MB initial download).
2. Choose a ZIP containing an Android Gradle project. Include `gradlew`, `gradle/wrapper/`, and the project settings/build files.
3. Tap **Build APK on this phone**.
4. Gradle runs locally with the app's private JDK and Android SDK.
5. View local build logs and history in the app. Save the generated APK to `Downloads/Brawl SSR`.

## Local toolchain

The first-run installer downloads:
- OpenJDK 17 built for Android ARM64/Bionic from MobileStudio's published release.
- Android SDK and command-line tools from AndroidIDE's published build-tools releases.
- Android ARM64 build-tools and platform-tools.
- Android API 35 via the SDK manager.

Toolchain files, Gradle caches, build logs, history and generated APKs are stored in the app's private storage. APKs can be exported to the phone's public Downloads folder. Uninstalling the app removes private history and internal APK copies.

## Requirements and limitations

- ARM64 Android device; recommended 8 GB RAM and at least 3 GB free storage for toolchain, Gradle caches and projects.
- Internet is needed for the one-time toolchain download and for Gradle/Maven dependencies on first build. Compilation itself runs on-device.
- Large Android projects may take several minutes and can be terminated by Android if the device is low on memory.
- The initial implementation targets debug APKs via `assembleDebug`.
- Only build ZIPs from sources you trust: Gradle build scripts execute code locally with the app's permissions.

## Build the Brawl SSR Builder app

Open this repository in Android Studio and build the `app` module. The optional GitHub Actions workflow builds only the Brawl SSR Builder installer APK; it does not compile user projects or create their APK artifacts.
