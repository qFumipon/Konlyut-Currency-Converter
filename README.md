# Konlyut: Currency Converter

A free, open-source currency converter for Android and Windows.

**[Download on GitHub Releases](https://github.com/qFumipon/Konlyut-Currency-Converter/releases)** · [Русская версия](README_RU.md)

**Konlyut is an app I vibe-coded with AI.**

I'm not a programmer, so OpenAI Codex wrote almost all the code. My part was coming up with ideas and features, tweaking the interface, and asking it to fix one more thing. Then another. Then another.

I started building this converter for myself. I just wanted a handy app without ads, subscriptions, or other nonsense. Eventually I decided to put it on GitHub. Maybe someone else will find it useful too.

Naturally, a vibe-coded app may have bugs. If you find one or have an idea for an improvement, suggestions are welcome. Though who knows, I might just drop the whole thing.

By the way, AI wrote this text too. Apparently I don't do much around here myself.

**(Like, me.) A fictional character pretending to be real.**

## What is Konlyut?

There are no ads, subscriptions, required accounts, or built-in analytics.

- Convert several currencies at once. Add, remove, and reorder currencies, then type an amount in any row.
- Choose ExchangeRate.fun, ExchangeRate-API, or Currency API. Refresh rates automatically or manually and use the last saved rates offline.
- Convert amounts in selected text and remember your choice for ambiguous currency designations.
- Use light, dark, or custom themes. Import and export themes between Android and Windows.
- Use either Russian or English and check for updates automatically or on demand through GitHub Releases.

**Windows** has a desktop layout, a system tray icon, optional startup with Windows, and global shortcuts. The default `Ctrl+Alt+C` converts selected text. The installer and Portable edition both bundle Java. Collapse the sidebar when you need more space. Use the zoom button next to Settings to scale the main screen from 75% to 150%.

**Android** has a phone layout and handles selected, shared, or pasted text. Settings let you choose where the text conversion result appears. Custom themes and saved currency choices are available on Android too.

## Download and install

Choose the release for your platform. [Windows v1.1.5](https://github.com/qFumipon/Konlyut-Currency-Converter/releases/tag/v1.1.5) · [Android v1.1.0](https://github.com/qFumipon/Konlyut-Currency-Converter/releases/tag/v1.1.0)

| File | Requirements | How to install |
| --- | --- | --- |
| `Konlyut-v1.1.0.apk` | Android 8.0 or later | Open the APK and confirm installation in Android. The official 1.0.0 app can be updated in place without uninstalling it first. |
| `Konlyut-Windows-v1.1.5.exe` | Windows 10 or 11 x64 | Run the installer and choose a folder. A Start menu shortcut is included and a desktop shortcut is optional. |
| `Konlyut-Windows-Portable-v1.1.5.zip` | Windows 10 or 11 x64 | Extract the whole ZIP to a writable folder and run `Konlyut.exe`. Settings and cached rates live in `data` next to it. |

Windows builds include Java. The Windows files are unsigned, so SmartScreen may show a warning. If Steam holds files in the Portable folder and blocks deletion, fully exit Steam and try again. **Updating from 1.1.0:** run the 1.1.5 installer once, or extract Portable into a new folder and copy your existing `data` folder while Konlyut is closed.

From Windows 1.1.5 onwards, go to **General → App updates**. Choose automatic checks or check manually. Select **Update** to download the matching package, verify its signed manifest and restart Konlyut in the same folder. You can cancel during the download. Keep the application folder writable. The `.update` file is for the updater and needs no manual installation.

## Steam integration on Windows

If you want, Konlyut can show converted prices directly in the official Steam client's store. It's off by default and asks for consent when first enabled. You can choose the display currency, color, size, and position. Discounted prices are supported, and converting the original price before a discount is optional. `Ctrl+Alt+X` shows or hides converted prices. On first use, the display currency comes from your Windows regional settings. Automatic shutdown is on by default and applies when you fully exit Konlyut, provided it launched the debug session and the shutdown checks pass. You can turn off the informational reminder if Steam is left running.

When integration is enabled, Konlyut converts prices across the loaded page by default, including prices outside the viewport. If you previously turned off full-page conversion, it stays off. Standard placement adapts to each price block. Dedicated DLC pages are supported. Konlyut tries to reconnect after Steam restarts, account changes, or Windows sign-in. If Steam needs to restart, Konlyut runs safety checks first.

> [!WARNING]
> **The high-severity risk identified in the audit remains open.** This unofficial integration uses Steam's debug mode. Other local programs may be able to access the debugger, which can put your Steam account at risk. Automatic shutdown reduces exposure time. The risk remains while the debugger is active, including if Steam stays in debug mode after Konlyut crashes. To end debug mode, fully exit Steam and launch it normally. Konlyut does not modify games or anti-cheat systems. Valve may still enforce its terms. [Security review](SECURITY_AUDIT.md)

## Build from source

You'll need JDK 21. For Android, install the SDK platform and build tools required by Gradle, then set `ANDROID_HOME` or `sdk.dir` in your local `local.properties`. From the project root on Windows:

```powershell
.\gradlew.bat :shared:test :app:assembleDebug :app:testDebugUnitTest :desktopApp:test
.\gradlew.bat :desktopApp:run
```

Android and Windows share the Kotlin conversion core. Private signing material belongs outside the source tree. [Development notes](docs/DEVELOPMENT.md) · [Release guide](docs/RELEASING.md)

## License

Konlyut's source is available under MIT. Dependencies keep their own licenses. [MIT license](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md)
