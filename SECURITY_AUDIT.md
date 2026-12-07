# Konlyut 1.1.0 security review

[Русская версия](SECURITY_AUDIT_RU.md)

This public summary covers the Android app, the Windows distributions, and optional Windows Steam integration. It is based on source review and automated checks, including isolated fixtures for Steam and release downloads. It does not establish how every Steam client or Windows configuration behaves.

## High-severity finding remains open in Steam debugging

The integration is off by default and requires consent. It uses Steam's Chromium debugging interface to read prices from eligible store pages and add converted labels. Konlyut checks the loopback listener, its owner and executable signatures, and the allowed page and frame before using this interface. The app can limit its own access. Other local programs that reach the listener may have broader access to the Steam session, which can put the account at risk.

Konlyut can request a normal shutdown of a verified debugging session it launched when Konlyut exits. Externally started sessions require a separate confirmation before shutdown. Detected activity blocks shutdown. The available checks cannot identify all Steam activity. Debugging may remain active after a crash, an aborted or unsuccessful shutdown, or an exit that leaves Steam running. Fully exit Steam and launch it normally to end debugging. Turning off converted labels, disabling integration, or suppressing the exit reminder does not close Steam's listener by itself. Automatic shutdown reduces the time the listener is available. The risk remains while debugging is active.

This is an unofficial integration. The implementation overlays prices in the store and does not modify game files, game memory, or anti-cheat systems. Valve may still enforce its terms on third-party interactions with Steam. [Steam Subscriber Agreement](https://store.steampowered.com/subscriber_agreement/#4) · [Steamworks anti-cheat documentation](https://partner.steamgames.com/doc/features/anticheat/vac_integration)

## Local data and network access

- App settings, themes, remembered currency choices, and cached rates are local. Android uses app-private storage. Windows Installer uses the Konlyut user profile and Portable uses the `data` folder next to the executable. Theme export shares the theme name and colors when requested.
- Rate requests use HTTPS for ExchangeRate.fun, ExchangeRate-API, and Currency API via jsDelivr. Update requests use HTTPS and public GitHub Releases. Selected text and Steam store prices are processed locally. Diagnostics can include a bounded sample of displayed prices when users explicitly request it.
- Android requests network access and uses the system package installer for user-initiated updates. The app declares installation permission for that feature. It has no silent installation flow. The application does not include advertising or analytics SDKs.

## Release integrity

The updater uses stable release metadata and selects the file for the installed platform. It checks the download location, file size, and SHA-256. Android also checks the package ID, version, and signing certificate against the installed app before handing off to the system installer. Windows saves the verified file for the user to install or extract. The Windows 1.1.0 executables are unsigned, so SmartScreen may show a warning. A GitHub digest verifies the bytes against the release metadata and does not independently establish the identity of the publisher. [GitHub release asset documentation](https://docs.github.com/en/rest/releases/assets)

The Windows build bundles Eclipse Temurin and its license notices. A review of known advisories covered the resolved Java libraries available at the time. Steam's own CEF build and operating-system components fall outside that dependency inventory. [Third-party notices](THIRD_PARTY_NOTICES.md)
