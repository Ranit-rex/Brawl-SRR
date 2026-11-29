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

## Features (v1.3.0)

- **GitHub integration**: sign in with a personal access token (stored encrypted), browse your repositories (private included), pick a branch or an exact commit, and import projects to build on-device.
- **Brawl AI coding assistant**: chat with an OpenAI-compatible AI provider from a repository's AI tab, request code generation/explanations/debugging, and optionally provide source code or build logs as context. Provider API keys are encrypted with Android Keystore; only user-supplied context and chat messages are sent. AI suggestions are not applied or committed automatically.
- **Cloud Builds**: install a one-time GitHub Actions workflow into a repository's default branch, then trigger Debug APK, Release APK or Release AAB builds on a selected branch and download the artifacts from the Actions tab. Public repos also work by URL without a token.
- **Automatic push builds**: optionally install a separate workflow that builds a Debug APK after relevant Android project/code files are pushed to a branch containing the workflow; documentation-only changes are ignored. The workflow can be disabled from the Actions tab and does not overwrite the manual Cloud Build workflow.
- **Build targets**: Debug APK, Release APK, Release AAB.
- **Signing manager** (Tools tab): create a PKCS12 key with the on-device keytool, or import `.jks`/`.p12`. Passwords are encrypted with the Android Keystore; export the keystore to Downloads so it survives an uninstall. Release builds are signed through a Gradle init script that receives credentials via environment variables only.
- **Package conflict detection**: before installing, the APK's signing key and version are compared with any installed copy of the same package.
- **Build reliability**: `local.properties` is pinned to this phone's SDK, heap size adapts to device RAM, corrupt toolchain downloads are discarded, and failed builds end with a plain-language **diagnosis** (dependencies, SDK platform, memory, JDK, signing).
- **APK analyzer** (History → Details): package, version, SDK levels, permissions, signature type.
- **Backup & restore**: history, logs and APK/AAB files to a ZIP in `Downloads/Brawl SSR`.
- **Build notifications** when a build finishes.
- **Projects tab**: import a ZIP/GitHub download as an editable project, browse files, edit text files (including `AndroidManifest.xml`), bump `versionCode`/`versionName` automatically, and build the project in place. Optional `clean` before the build.\n- **Local terminal**: run shell commands inside the selected project or app-private storage, inspect output, copy logs, and stop commands after a two-minute timeout. Commands run as the app user (not root); interactive TTY programs are not supported.
- **Icon & splash generator**: pick one image and the Projects tab writes launcher icons (legacy, round, adaptive) for all densities and Android 12 splash assets into the project's `res` folder. The splash theme items must still be added to your theme by hand.

## Not implemented yet

Play Store publishing and subscriptions. These need publishing credentials, account integration and payment/backend work and remain roadmap items.

## Requirements and limitations

- ARM64 Android device; recommended 8 GB RAM and at least 3 GB free storage for toolchain, Gradle caches and projects.
- Internet is needed for the one-time toolchain download and for Gradle/Maven dependencies on first build. Compilation itself runs on-device. Cloud Builds require a GitHub token with repository write and Actions workflow permissions, plus GitHub Actions enabled for the target repository.
- Large Android projects may take several minutes and can be terminated by Android if the device is low on memory.
- Build targets: Debug APK (`assembleDebug`), Release APK (`assembleRelease`) and Release AAB (`bundleRelease`).
- Only build ZIPs from sources you trust: Gradle build scripts execute code locally with the app's permissions.

## Build the Brawl SSR Builder app

Open this repository in Android Studio and build the `app` module. The optional GitHub Actions workflow builds only the Brawl SSR Builder installer APK; it does not compile user projects or create their APK artifacts.
