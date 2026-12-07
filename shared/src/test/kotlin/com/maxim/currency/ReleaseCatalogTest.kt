package com.maxim.currency

import com.maxim.currency.data.ReleaseCatalog
import org.junit.Assert.*
import org.junit.Test

class ReleaseCatalogTest {
    private val digest = "sha256:" + "a".repeat(64)
    private fun payload(vararg names: String, version: String = "1.1.0"): String {
        val assets = names.joinToString(",") { name ->
            """{"name":"$name","state":"uploaded","size":8,"digest":"$digest","browser_download_url":"https://github.com/qFumipon/Konlyut-Currency-Converter/releases/download/v$version/$name"}"""
        }
        return """{"tag_name":"v$version","draft":false,"prerelease":false,"body":"Test","assets":[$assets]}"""
    }
    @Test fun platformAssetsRemainSeparate() {
        val apk = "Konlyut-Android-v1.1.0.apk"
        val exe = "Konlyut-Windows-v1.1.0.exe"
        val portable = "Konlyut-Windows-Portable-v1.1.0.zip"
        assertNull(ReleaseCatalog.parse(payload(apk), "qFumipon/Konlyut-Currency-Converter").windowsInstaller)
        assertNull(ReleaseCatalog.parse(payload(exe), "qFumipon/Konlyut-Currency-Converter").android)
        assertNull(ReleaseCatalog.parse(payload(portable), "qFumipon/Konlyut-Currency-Converter").windowsInstaller)
        val both = ReleaseCatalog.parse(payload(apk, exe, portable, "Source code.zip"),
            "qFumipon/Konlyut-Currency-Converter")
        assertEquals(apk, both.android?.name)
        assertEquals(exe, both.windowsInstaller?.name)
        assertEquals(portable, both.windowsPortable?.name)
        assertEquals("Konlyut-v1.1.0.apk", ReleaseCatalog.parse(payload("Konlyut-v1.1.0.apk"),
            "qFumipon/Konlyut-Currency-Converter").android?.name)
    }
    @Test fun unknownOrCorruptAssetsAreNeverSelected() {
        assertNull(ReleaseCatalog.parse(payload("Konlyut-Windows-v1.1.0-arm.exe"),
            "qFumipon/Konlyut-Currency-Converter").windowsInstaller)
        assertThrows(IllegalArgumentException::class.java) {
            ReleaseCatalog.parse(payload("Konlyut-Windows-v1.1.0.exe").replace(digest, "sha256:bad"),
                "qFumipon/Konlyut-Currency-Converter")
        }
        assertTrue(ReleaseCatalog.compare("1.0.0", "1.1.0") < 0)
        assertTrue(ReleaseCatalog.compare("1.2.0", "1.1.0") > 0)
    }
}
