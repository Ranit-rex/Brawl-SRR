# Brawl SSR APK Builder

A native Android app that dispatches cloud builds for public GitHub Android Gradle projects using this repository's GitHub Actions workflow.

## Current scope

- Public GitHub repositories only in this first version.
- Android Gradle projects with a Gradle wrapper at the repository root, or a root Gradle build file.
- Debug APK artifact, retained for 7 days.
- The phone app uses a GitHub fine grained personal access token to dispatch the workflow. Create a token limited to this repository with Actions: Read and write and Contents: Read. Never share the token. The current app keeps it in memory only.

## Build the Android app

Open this repository in Android Studio and build the `app` module. A GitHub Actions workflow also builds the app APK on pushes to `main` and manual runs. Download the `brawl-ssr-builder` artifact from the completed workflow.

## Build another repository

Open the app, enter a public GitHub repository URL and branch, and provide a fine grained token with Actions read and write and Contents read access for this builder repository. The app dispatches `Build APK from source repository`. Download `built-apk` from the completed run in the Actions tab.

You can also run the workflow manually: Actions → Build APK from source repository → Run workflow. Enter `owner/name` and a branch or tag.

## Safety and limitations

The workflow executes code from the selected repository on a GitHub hosted runner. Only build repositories you trust. V1 does not support private repositories, Flutter, React Native, or custom build variants. It builds `assembleDebug` only. The app currently starts a build and links to the Actions page; in app live log streaming and direct artifact download are planned for the next iteration.
