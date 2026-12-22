package com.maxim.currency.desktop

internal val productVersion: String = requireNotNull(SteamBuild::class.java.getResourceAsStream("/konlyut-version.txt"))
    .bufferedReader().use { it.readText().trim() }

internal object SteamBuild {
    val distribution: WindowsDistribution get() = when (System.getProperty("konlyut.distribution")) {
        "installer" -> WindowsDistribution.INSTALLER
        "portable" -> WindowsDistribution.PORTABLE
        else -> WindowsDistribution.TEST
    }
    val portable get() = distribution == WindowsDistribution.PORTABLE
    const val productName = "Konlyut"
    const val dataDirectoryName = productName
}
