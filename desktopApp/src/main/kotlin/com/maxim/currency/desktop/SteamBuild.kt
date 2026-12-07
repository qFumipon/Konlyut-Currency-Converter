package com.maxim.currency.desktop

import java.nio.file.Path

internal val productVersion: String = requireNotNull(SteamBuild::class.java.getResourceAsStream("/konlyut-version.txt"))
    .bufferedReader().use { it.readText().trim() }

/** Local test distributions keep separate settings and single-instance locks. */
internal object SteamBuild {
    val distribution: WindowsDistribution get() = when (System.getProperty("konlyut.distribution")) {
        "installer" -> WindowsDistribution.INSTALLER
        "portable" -> WindowsDistribution.PORTABLE
        else -> WindowsDistribution.TEST
    }
    val portable get() = distribution == WindowsDistribution.PORTABLE
    fun testOption(name: String): String? =
        if (distribution == WindowsDistribution.TEST) System.getenv("KONLYUT_TEST_$name") else null

    val experimental: Boolean get() = distribution == WindowsDistribution.TEST && Path.of(System.getProperty("user.dir"))
        .fileName?.toString()?.equals("Konlyut-Windows-Steam-Test", ignoreCase = true) == true
    val integratedTest: Boolean get() = distribution == WindowsDistribution.TEST && java.lang.Boolean.getBoolean("konlyut.integratedTest")
    val productName: String get() = if (experimental && !integratedTest) "Konlyut Steam Test" else "Konlyut"
    val dataDirectoryName: String get() = windowsProfileName(integratedTest, experimental)
}

internal fun windowsProfileName(integratedTest: Boolean, experimental: Boolean): String = when {
    integratedTest -> "Konlyut Integrated Test"
    experimental -> "Konlyut Steam Test"
    else -> "Konlyut"
}
