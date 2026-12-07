package com.maxim.currency.desktop

import com.maxim.currency.data.ProductRelease
import com.maxim.currency.data.ReleaseAsset
import org.junit.Assert.*
import org.junit.Test

class DesktopUpdatesTest {
    @Test fun testBuildCannotInstallAndDistributionModesChooseOnlyTheirFiles() {
        val installer = ReleaseAsset("Konlyut-Windows-v1.1.0.exe", "https://github.com/x", 1, "a".repeat(64))
        val portable = ReleaseAsset("Konlyut-Windows-Portable-v1.1.0.zip", "https://github.com/x", 1, "a".repeat(64))
        val android = ReleaseAsset("Konlyut-Android-v1.1.0.apk", "https://github.com/x", 1, "a".repeat(64))
        val release = ProductRelease("1.1.0", "v1.1.0", "", android, installer, portable)
        assertNull(DesktopUpdates().compatible(release))
        assertEquals(installer, DesktopUpdates(WindowsDistribution.INSTALLER).compatible(release))
        assertEquals(portable, DesktopUpdates(WindowsDistribution.PORTABLE).compatible(release))
        assertNull(DesktopUpdates(WindowsDistribution.INSTALLER).compatible(release.copy(windowsInstaller = null)))
        assertNull(DesktopUpdates(WindowsDistribution.PORTABLE).compatible(release.copy(windowsPortable = null)))
    }
}
