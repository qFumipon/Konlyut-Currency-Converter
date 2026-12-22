# Release preparation

Windows reads its version from `desktopApp/version.txt`. Android keeps its version and version code in `gradle.properties`. The Android app keeps `com.maxim.currency` and uses the same release signer for updates. Version 1.1.0 has code 9, which supersedes 1.0.0 with code 8.

## Distributions

| Platform | Release asset |
| --- | --- |
| Android | `Konlyut-Android-vVERSION.apk` |
| Windows Installer | `Konlyut-Windows-vVERSION.exe` |
| Windows Portable | `Konlyut-Windows-Portable-vVERSION.zip` |

For the Windows-only v1.1.5 release, upload the two Windows packages and `Konlyut-Windows-v1.1.5.update`. The Android download remains on [v1.1.0](https://github.com/qFumipon/Konlyut-Currency-Converter/releases/tag/v1.1.0). Use the [release notes template](RELEASE_NOTES_TEMPLATE.md) and link to the Russian page at the release tag.

The 1.1.0 Android asset was published as `Konlyut-v1.1.0.apk` so the 1.0.0 in-app updater could recognize it. The 1.1.0 updater accepts both Android naming formats.

For Android use `:app:assembleRelease` with the permanent signing key from a local secure signing environment. Gradle reads `KONLYUT_SIGNING_STORE_FILE`, `KONLYUT_SIGNING_STORE_PASSWORD`, `KONLYUT_SIGNING_KEY_ALIAS`, and `KONLYUT_SIGNING_KEY_PASSWORD`. Keep the credentials outside Git. Verify the resulting APK with `apksigner verify --print-certs` and compare the certificate to the previous official APK. Check the package ID, version name, increasing version code, and release manifest with Android SDK tools.

For Windows use a Windows x64 host, JDK 21, the Gradle dependencies, and Inno Setup. Run `scripts/build-windows-release.ps1` with `-Iscc` pointing to the compiler. The packaging script runs Gradle offline. On a fresh checkout, resolve dependencies first by running `:desktopApp:packageUberJarForCurrentOS` and `:desktopApp:windowsRuntimeLicenses` with network access. The script packages the installer and portable ZIP with bundled Java and license notices. The installer uses a current-user profile. Portable keeps data beside the executable. Starting with Windows 1.1.5 both distributions can update in place. The owner signs the payload inventories before packaging and the update manifest after packaging using the original Ed25519 key protected with Windows DPAPI CurrentUser in `%LOCALAPPDATA%/KonlyutSigning/update.dpapi`. Run the packaging script under that account with PowerShell 7 and JDK 21. The pinned public key is in `desktopApp/src/main/resources/update.pub`. Preserve the original signing identity for subsequent builds. Never commit private key material. Publish the exact matching EXE, ZIP and signed .update file together. A fork needs its own key and separate update source. Disclose unsigned Windows executables and possible SmartScreen warnings when applicable.

## Required for every Windows release

1. Use the original release key only for approved release inputs. Use an independent test key and private fixtures for trials.
2. Build the installer and portable ZIP with the signed payload inventories. Freeze both packages. The packaging script computes their sizes and SHA-256 digests, creates the release manifest and signs it with Ed25519.
3. Check the signature against the public key pinned in the previous trusted application. Independently compare both signed names, sizes and digests against the final files. Reject missing or mismatched files. Any binary change invalidates this set.
4. Stage all three assets together. Download them from the draft and repeat these checks before publication. Keep the signing key and encrypted backups offline and outside the repository. There is no automatic trust key rotation.

## Verification before publication

- Verify each asset for the platforms being released, then calculate SHA-256 for the final bytes. Keep the checksum list local and compare it with the GitHub asset digests after publication.
- Check settings and theme compatibility, installer and portable launch, and update selection by platform. Check Android upgrade eligibility when shipping an APK. Automated checks and device or OS tests cover different parts of the process.
- Confirm the release tree excludes private keys, local profiles, development diagnostics, and private working materials. Keep third-party licenses and notices with the distributions.
- Review the open Steam debugging risk before deciding which Windows builds to distribute. [Security review](../SECURITY_AUDIT.md)
