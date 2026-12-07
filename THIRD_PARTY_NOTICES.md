# Third-party software

Konlyut's own source is licensed under MIT. Runtime dependencies remain under their own licenses; MIT does not replace their notices.

| Component | Role | License/source |
|---|---|---|
| AndroidX / Jetpack Compose / Material 3 | UI, lifecycle, DataStore, FileProvider | [Apache 2.0](https://github.com/androidx/androidx/blob/androidx-main/LICENSE.txt) |
| Kotlin and kotlinx.coroutines | Language runtime and concurrency | [Apache 2.0](https://github.com/Kotlin/kotlinx.coroutines/blob/master/LICENSE.txt) |
| OkHttp / Okio | HTTPS client | [Apache 2.0](https://github.com/square/okhttp/blob/master/LICENSE.txt) |
| Gson | JSON parser | [Apache 2.0](https://github.com/google/gson/blob/main/LICENSE) |
| Compose Multiplatform and Skiko | Windows desktop UI and rendering | [Compose Apache 2.0](https://github.com/JetBrains/compose-multiplatform/blob/master/LICENSE.txt), [Skiko Apache 2.0](https://github.com/JetBrains/skiko/blob/master/LICENSE) |
| JNA / JNA Platform | Win32 integration | [Apache 2.0 or LGPL 2.1](https://github.com/java-native-access/jna#license) |
| Flag icons | Currency flags in Windows | MIT, with the original copyright and notice in [the bundled license](desktopApp/src/main/resources/flags/LICENSE) |
| Eclipse Temurin | Bundled Java runtime | [GPLv2 with Classpath Exception](https://adoptium.net/about.html) and module-specific notices in the runtime's legal folder |

The Windows distribution includes resolved Maven component names and the license/notice files supplied in their runtime archives under licenses, along with Temurin's module notices in legal. The corresponding Java source archive is published by Adoptium. [Temurin 21.0.13.1+2 source](https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/OpenJDK21U-jdk-sources_21.0.13.1_2.tar.gz)

The Windows installer is built with Inno Setup. [Inno Setup](https://jrsoftware.org/isinfo.php)

JUnit and Robolectric are used by tests. The data sources have separate terms from Konlyut's source license. [ExchangeRate.fun](https://exchangerate.fun/) · [ExchangeRate-API](https://www.exchangerate-api.com/) · [Currency API](https://github.com/fawazahmed0/exchange-api)
