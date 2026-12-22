package com.maxim.currency.desktop

import com.maxim.currency.data.ReleaseCatalog
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class UpdateSystemTest {
    private val url = "https://github.com/$REPOSITORY/releases"
    private val version = "1.1.6"
    private fun release(name: String): String = """
        {"name":"Konlyut v1.1.6 — Windows Update","tag_name":"v$version","html_url":"$url/tag/v$version",
         "draft":false,"prerelease":false,"assets":[{"state":"uploaded","size":12,"digest":"sha256:${"f".repeat(64)}",
         "name":"$name","browser_download_url":"$url/download/v$version/$name"}]}
    """.trimIndent()
    private fun denied(block: () -> Unit) = assertThrows(Exception::class.java, block)

    @Test fun exactPlatformAndStableTag() {
        for (mode in listOf("installer","portable")) {
            val name = packageName(mode,version)
            val json = release(name)
            val item = parseWindowsRelease(json)
            assertEquals(name,DesktopUpdates(WindowsDistribution.valueOf(mode.uppercase())).compatible(item)?.name)
            for (field in listOf("draft","prerelease")) {
                denied { parseWindowsRelease(json.replace("\"$field\":false","\"$field\":true")) }
                denied { parseWindowsRelease(json.replace("\"$field\":false","\"$field\":\"other\"")) }
            }
            denied { parseWindowsRelease(json.replace(REPOSITORY,"other/repo")) }
            denied { parseWindowsRelease(json.replace("v1.1.6","v1.1.6-preview")) }
            denied { parseWindowsRelease(json.replace(":12,",":12.5,")) }
            denied { parseWindowsRelease(json.replace("sha256:","md5:")) }
            denied { parseWindowsRelease(json.replace("uploaded","starter")) }
        }
        val onlyAndroid = parseWindowsRelease(release("Konlyut-v1.1.6.apk"))
        assertNull(onlyAndroid.windowsPortable)
        assertNull(onlyAndroid.windowsInstaller)
        assertTrue(ReleaseCatalog.compare("1.11.0","1.2.0") > 0)
    }

    @Test fun noReinstallOrDowngradeOrWrongType() {
        val app = DesktopUpdates(WindowsDistribution.PORTABLE)
        val offer = parseWindowsRelease(release(packageName("portable",version)))
        for (v in listOf(productVersion,"0.9.9")) {
            denied { runBlocking { app.prepare(offer.copy(version=v,tag="v$v")) {} } }
        }
        denied { runBlocking { app.prepare(parseWindowsRelease(release(packageName("installer",version)))) {} } }
        app.cancel()
        denied { runBlocking { app.prepare(offer) {} } }
    }

    @Test fun redirects() {
        val original = URI("$url/download/v1.1.6/file")
        validateDownload(original,original)
        validateDownload(URI("https://release-assets.githubusercontent.com/path?token=example"),original)
        for (bad in listOf("http://github.com/","https://github.com/other","https://github.com.example.com/",
            "https://user@release-assets.githubusercontent.com/","https://objects.githubusercontent.com:8443/path",
            "file:///C:/test","https://example.githubusercontent.com/"))
            denied { validateDownload(URI(bad),original) }
    }

    @Test fun archivesFailClosed() {
        val temp = Files.createTempDirectory("update-test")
        try {
            for ((i,name) in listOf("app/../data/x","C:/other","/app/x","app\\x","data/x","app/NUL.txt",
                "app/info:stream","bin/file.","app/./file","app/a//b","app/CoM1","App/test","app/BAD").withIndex()) {
                val zip = temp.resolve("$i.zip")
                ZipOutputStream(Files.newOutputStream(zip)).use { z ->
                    for (n in listOf(name,"app/bad","Konlyut.files")) {
                        z.putNextEntry(ZipEntry(n))
                        z.write(byteArrayOf(1))
                        z.closeEntry()
                    }
                }
                denied { unpackPortable(zip,temp.resolve("target$i"),version) }
                assertFalse(Files.exists(temp.resolve("target$i/app/bad")))
            }
            val file = Files.createTempFile(temp,"payload","tmp")
            Files.writeString(file,"abc")
            denied { UpdateFile(3,"f".repeat(64)).check(file) }
            denied { Inventory.read(file,"release") }
            denied { UpdateTransaction(temp,"portable").requireSpace(Long.MAX_VALUE) }
        } finally { temp.toFile().deleteRecursively() }
    }

    @Test fun managedPaths() {
        for (n in listOf("app/Konlyut.jar","Konlyut.exe","bin/server/jvm.dll")) assertEquals(n,safeName(n))
        for (n in listOf("data/desktop.json","settings.json","../file","lib/AUX","app/f:ads",".konlyut-update/index"))
            denied { safeName(n) }
    }
}
