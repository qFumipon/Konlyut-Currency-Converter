package com.maxim.currency.desktop

import com.maxim.currency.data.ProductRelease
import com.maxim.currency.data.ReleaseAsset
import com.maxim.currency.data.ReleaseCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal enum class WindowsDistribution { TEST, INSTALLER, PORTABLE }

/** This unpacked test bundle has no safe installer and must never install a public release. */
internal class DesktopUpdates(private val distribution: WindowsDistribution = WindowsDistribution.TEST) {
    private val repo = "qFumipon/Konlyut-Currency-Converter"
    fun compatible(release: ProductRelease): ReleaseAsset? = when (distribution) {
        WindowsDistribution.TEST -> null
        WindowsDistribution.INSTALLER -> release.windowsInstaller
        WindowsDistribution.PORTABLE -> release.windowsPortable
    }
    suspend fun latest(): ProductRelease = withContext(Dispatchers.IO) {
        val url = URI("https://api.github.com/repos/$repo/releases/latest").toURL()
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000; connection.readTimeout = 15_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "Konlyut-Windows/$productVersion")
            if (connection.responseCode != 200) throw IOException("GitHub HTTP ${connection.responseCode}")
            val text = connection.inputStream.use { input ->
                val bytes = input.readNBytes(256_001)
                if (bytes.size > 256_000) throw IOException("Release response too large")
                String(bytes, Charsets.UTF_8)
            }
            ReleaseCatalog.parse(text, repo)
        } finally { connection.disconnect() }
    }
    suspend fun downloadVerified(asset: ReleaseAsset, release: ProductRelease, folder: Path): Path = withContext(Dispatchers.IO) {
        require(compatible(release) == asset && ReleaseCatalog.compare(release.version, productVersion) > 0)
        val uri = URI(asset.url)
        require(uri.scheme == "https" && uri.host == "github.com" &&
            uri.path == "/$repo/releases/download/${release.tag}/${asset.name}")
        Files.createDirectories(folder)
        val temporary = Files.createTempFile(folder, "Konlyut-download-", ".part")
        try {
            var next = uri
            var redirects = 0
            while (true) {
                require(next.scheme == "https" && next.port == -1 && next.userInfo == null &&
                    (next.host == "github.com" || next.host.endsWith(".githubusercontent.com")))
                val connection = next.toURL().openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 10_000; connection.readTimeout = 20_000
                    connection.instanceFollowRedirects = false
                    if (connection.responseCode in 300..399) {
                        if (++redirects > 5) throw IOException("Too many redirects")
                        next = next.resolve(connection.getHeaderField("Location") ?: throw IOException("Missing redirect"))
                        continue
                    }
                    if (connection.responseCode != 200) throw IOException("Download HTTP ${connection.responseCode}")
                    connection.inputStream.use { input -> Files.newOutputStream(temporary).use { output ->
                        val bytes = ByteArray(32_768)
                        var total = 0L
                        while (true) {
                            val n = input.read(bytes); if (n < 0) break
                            total += n
                            if (total > asset.size) throw IOException("Download exceeds expected size")
                            output.write(bytes, 0, n)
                        }
                    } }
                    break
                } finally { connection.disconnect() }
            }
            if (Files.size(temporary) != asset.size) throw IOException("Download size mismatch")
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(temporary).use { input ->
                val bytes = ByteArray(32_768)
                while (true) { val n = input.read(bytes); if (n < 0) break; digest.update(bytes, 0, n) }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != asset.sha256)
                throw IOException("Download checksum mismatch")
            val ready = folder.resolve(asset.name)
            Files.move(temporary, ready, StandardCopyOption.REPLACE_EXISTING)
            ready
        } finally { Files.deleteIfExists(temporary) }
    }
}
