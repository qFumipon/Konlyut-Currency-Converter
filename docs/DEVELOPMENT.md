# Development

Konlyut uses Kotlin. `shared` contains conversion, recognition, rate sources, and the theme format. `app` is the Android app and `desktopApp` is the Windows app. `coreTest` is a development-only Android harness with a separate application ID.

Use JDK 21. For Android, install the SDK platform and build tools required by Gradle. Set `ANDROID_HOME` or write `sdk.dir` to an ignored `local.properties`. Use the included Gradle Wrapper from the project root.

```powershell
.\gradlew.bat :shared:test :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :desktopApp:test
.\gradlew.bat :desktopApp:run
```

Android's test APK is separate from the signed release. Instrumented tests need a separate device or emulator and remain distinct from JVM tests. Windows platform integrations require Windows to exercise their native behavior.

The Android updater reads the public repository address from `gradle.properties`. The Windows updater uses the project's public GitHub Releases. Test responses use synthetic metadata to cover the platform-specific filenames, version checks, and invalid downloads. Keep signing keys and credentials outside the checkout. [Release guide](RELEASING.md)
