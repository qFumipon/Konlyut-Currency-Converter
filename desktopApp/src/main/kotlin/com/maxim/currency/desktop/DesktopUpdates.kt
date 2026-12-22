package com.maxim.currency.desktop

import com.google.gson.JsonParser
import com.maxim.currency.data.ProductRelease
import com.maxim.currency.data.ReleaseAsset
import com.maxim.currency.data.ReleaseCatalog
import kotlinx.coroutines.*
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.*
import java.util.concurrent.atomic.AtomicBoolean

internal enum class WindowsDistribution { TEST, INSTALLER, PORTABLE }

internal const val REPOSITORY = "qFumipon/Konlyut-Currency-Converter"

internal fun parseWindowsRelease(text: String): ProductRelease {
    val json = JsonParser.parseString(text).asJsonObject
    require(listOf("draft","prerelease").all { json[it].asJsonPrimitive.isBoolean && !json[it].asBoolean })
    val tag = json["tag_name"].asString
    require(tag.startsWith("v") && validVersion(tag.drop(1)))
    require(json["html_url"].asString == "https://github.com/$REPOSITORY/releases/tag/$tag")
    val names = mutableSetOf<String>()
    for (item in json.getAsJsonArray("assets")) {
        val asset = item.asJsonObject
        require(names.add(asset["name"].asString))
        require(asset["size"].asJsonPrimitive.isNumber && asset["size"].asString.matches(Regex("[0-9]{1,10}")))
    }
    return ReleaseCatalog.parse(text,REPOSITORY)
}

internal fun validateDownload(uri: URI, original: URI) {
    require(uri.scheme == "https" && uri.port == -1 && uri.userInfo == null && uri.fragment == null &&
        (uri == original && uri.host == "github.com" ||
            uri.host in setOf("release-assets.githubusercontent.com","objects.githubusercontent.com")))
}

internal class DesktopUpdates(private val distribution: WindowsDistribution = WindowsDistribution.TEST) {
    private val root = Path.of("").toAbsolutePath().normalize()
    private val tx = UpdateTransaction(root,distribution.name.lowercase())
    private val cancelled = AtomicBoolean()
    @Volatile private var connection: HttpURLConnection? = null

    fun compatible(release: ProductRelease): ReleaseAsset? = when (distribution) {
        WindowsDistribution.TEST -> null
        WindowsDistribution.INSTALLER -> release.windowsInstaller
        WindowsDistribution.PORTABLE -> release.windowsPortable
    }

    private fun connect(uri: URI): HttpURLConnection =
        (uri.toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent","Konlyut-Windows/$productVersion")
        }

    suspend fun latest(): ProductRelease = withContext(Dispatchers.IO) {
        val api = "https://api.github.com/repos/$REPOSITORY/releases"
        fun fetch(path: String, limit: Int): String {
            val c = connect(URI(api+path))
            try {
                c.setRequestProperty("Accept","application/vnd.github+json")
                if (c.responseCode != 200) throw IOException("GitHub HTTP "+c.responseCode)
                val bytes = c.inputStream.use { it.readNBytes(limit+1) }
                require(bytes.size <= limit)
                return String(bytes,Charsets.UTF_8)
            } finally { c.disconnect() }
        }
        val newest = parseWindowsRelease(fetch("/latest",256000))
        if (compatible(newest) != null || ReleaseCatalog.compare(newest.version,productVersion) <= 0)
            return@withContext newest
        // Android-only latest must not hide a preceding stable Windows update.
        JsonParser.parseString(fetch("?per_page=30",2_000_000)).asJsonArray
            .mapNotNull { runCatching { parseWindowsRelease(it.toString()) }.getOrNull() }
            .filter { compatible(it) != null }
            .maxWithOrNull { a,b -> ReleaseCatalog.compare(a.version,b.version) } ?: newest
    }

    fun resetCancellation() { cancelled.set(false) }

    fun cancel() {
        cancelled.set(true)
        val active = connection
        if (active != null) kotlin.concurrent.thread(isDaemon = true) { active.disconnect() }
    }

    private suspend fun guard() {
        currentCoroutineContext().ensureActive()
        if (cancelled.get()) throw CancellationException()
    }

    private suspend fun fetch(name: String, tag: String, temp: String, limit: Long, progress: (Int) -> Unit): Path {
        val original = URI("https://github.com/$REPOSITORY/releases/download/$tag/$name")
        var uri = original
        val file = tx.work.resolve(temp)
        repeat(5) {
            guard()
            validateDownload(uri,original)
            val c = connect(uri)
            connection = c
            try {
                when (c.responseCode) {
                    301,302,303,307,308 -> {
                        uri = uri.resolve(requireNotNull(c.getHeaderField("Location")))
                        return@repeat
                    }
                    200 -> Unit
                    else -> throw IOException("Download HTTP "+c.responseCode)
                }
                require(c.contentLengthLong <= limit)
                var total = 0L
                var percent = -1
                c.inputStream.use { input ->
                    Files.newOutputStream(file,StandardOpenOption.CREATE_NEW).use { output ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            guard()
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= limit)
                            output.write(buffer,0,count)
                            val next = (total*100/limit).toInt()
                            if (next != percent) { progress(next); percent = next }
                        }
                    }
                }
                if (c.contentLengthLong >= 0 && total != c.contentLengthLong) throw IOException("Interrupted")
                guard()
                return file
            } finally { c.disconnect(); connection = null }
        }
        throw IOException("Redirects")
    }

    suspend fun prepare(release: ProductRelease, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        guard()
        require(release.tag == "v"+release.version && validVersion(release.version) &&
            ReleaseCatalog.compare(release.version, productVersion) > 0)
        val asset = requireNotNull(compatible(release))
        require(asset.name == packageName(tx.mode,release.version) &&
            asset.url == "https://github.com/$REPOSITORY/releases/download/${release.tag}/${asset.name}")
        require(Path.of(DesktopUpdates::class.java.protectionDomain.codeSource.location.toURI()) == root.resolve("app/Konlyut.jar"))
        require(System.getProperty("konlyut.elevated") != "true") { "elevated" }
        val old = tx.begin()
        try {
            tx.requireSpace(asset.size + old.files.values.sumOf { it.size } * 2 + 128_000_000)
            val manifest = fetch("Konlyut-Windows-${release.tag}.update",release.tag,"manifest.part",262144L) {}
            Files.move(manifest,tx.ticket)
            val next = tx.release
            val signed = next.files.getValue(asset.name)
            require(next.version == release.version && signed == UpdateFile(asset.size,asset.sha256))
            val part = fetch(asset.name,release.tag,"payload.part",asset.size,progress)
            progress(-1)
            signed.check(part)
            guard()
            Files.move(part,tx.work.resolve(asset.name))
            progress(-2)
            tx.prepare(old)
            guard()
        } catch (e: Exception) {
            runCatching { tx.clean() }
            if (cancelled.get()) throw CancellationException()
            throw e
        }
    }

    suspend fun handoff() = withContext(Dispatchers.IO + NonCancellable) { tx.spawn() }

    suspend fun startup(): String? = withContext(Dispatchers.IO) {
        if (distribution == WindowsDistribution.TEST || !Files.isDirectory(tx.work)) return@withContext null
        val token = System.getenv("KONLYUT_UPDATE_START")
        if (token != null && Files.exists(checked(tx.pending)) && Files.readString(tx.pending) == token) {
            require(Inventory.read(root.resolve("Konlyut.files"),tx.mode).version == productVersion)
            atomicText(tx.ack, token)
            for (attempt in 1..100) {
                if (Files.exists(tx.result)) break
                delay(100)
            }
        }
        if (!Files.exists(checked(tx.result))) return@withContext null
        val result = Files.readString(tx.result)
        delay(700)
        runCatching { tx.clean() }
        result
    }
}
