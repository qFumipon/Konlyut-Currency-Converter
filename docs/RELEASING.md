# Release preparation

`gradle.properties` defines the product version and Android version code. The Android app keeps `com.maxim.currency` and uses the same release signer for updates. Version 1.1.0 has code 9, which supersedes 1.0.0 with code 8.

## Distributions

| Platform | Release asset |
| --- | --- |
| Android | `Konlyut-Android-vVERSION.apk` |
| Windows Installer | `Konlyut-Windows-vVERSION.exe` |
| Windows Portable | `Konlyut-Windows-Portable-vVERSION.zip` |

For 1.1.0, publish the Android asset as `Konlyut-v1.1.0.apk` so the 1.0.0 in-app updater can recognize it. The 1.1.0 updater accepts both Android naming formats.

For Android use `:app:assembleRelease` with the permanent signing key from a local secure signing environment. Gradle reads `KONLYUT_SIGNING_STORE_FILE`, `KONLYUT_SIGNING_STORE_PASSWORD`, `KONLYUT_SIGNING_KEY_ALIAS`, and `KONLYUT_SIGNING_KEY_PASSWORD`. Keep the credentials outside Git. Verify the resulting APK with `apksigner verify --print-certs` and compare the certificate to the previous official APK. Check the package ID, version name, increasing version code, and release manifest with Android SDK tools.

For Windows use a Windows x64 host, JDK 21, the Gradle dependencies, and Inno Setup. Run `scripts/build-windows-release.ps1` with `-Iscc` pointing to the compiler. The packaging script runs Gradle offline. On a fresh checkout, resolve dependencies first by running `:desktopApp:packageUberJarForCurrentOS` and `:desktopApp:windowsRuntimeLicenses` with network access. The script packages the installer and portable ZIP with bundled Java and license notices. The installer uses a current-user profile. Portable keeps data beside the executable and updates by manual extraction and transfer of `data`. Disclose unsigned Windows executables and possible SmartScreen warnings when applicable.

## Verification before publication

- Verify the signed APK and both Windows assets, then calculate SHA-256 for the final bytes. Keep the checksum list local and compare it with the GitHub asset digests after publication.
- Check settings and theme compatibility, Android upgrade eligibility, installer and portable launch, and update selection by platform. Automated checks and device or OS tests cover different parts of the process.
- Confirm the release tree excludes keys, local profiles, development diagnostics, and private working materials. Keep third-party licenses and notices with the distributions.
- Review the open Steam debugging risk before deciding which Windows builds to distribute. [Security review](../SECURITY_AUDIT.md)
