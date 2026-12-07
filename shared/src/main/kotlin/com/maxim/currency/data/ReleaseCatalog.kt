package com.maxim.currency.data

import com.google.gson.JsonParser
import java.net.URI

data class ReleaseAsset(val name: String, val url: String, val size: Long, val sha256: String)
data class ProductRelease(val version: String, val tag: String, val notes: String,
    val android: ReleaseAsset?, val windowsInstaller: ReleaseAsset?, val windowsPortable: ReleaseAsset?)

/** Exact platform names and GitHub release URLs; source archives and unknown files are ignored. */
object ReleaseCatalog {
    private val versionPattern = Regex("v?([0-9]+)\\.([0-9]+)\\.([0-9]+)")
    fun compare(left: String, right: String): Int {
        fun numbers(value: String) = requireNotNull(versionPattern.matchEntire(value)).groupValues.drop(1).map(String::toLong)
        val a = numbers(left); val b = numbers(right)
        return a.zip(b).firstOrNull { it.first != it.second }?.let { it.first.compareTo(it.second) } ?: 0
    }
    fun parse(json: String, repo: String): ProductRelease {
        require(repo == "qFumipon/Konlyut-Currency-Converter" && json.length <= 256_000)
        val root = JsonParser.parseString(json).asJsonObject
        require(!root["draft"].asBoolean && !root["prerelease"].asBoolean)
        val tag = root["tag_name"].asString
        val version = requireNotNull(versionPattern.matchEntire(tag)).groupValues.drop(1).joinToString(".")
        val assets = root.getAsJsonArray("assets") ?: error("Missing assets")
        fun asset(name: String): ReleaseAsset? {
            val item = assets.firstOrNull { it.asJsonObject.get("name")?.asString == name }?.asJsonObject ?: return null
            require(item.get("state")?.asString == "uploaded")
            val size = item["size"].asLong
            require(size in 1..500_000_000)
            val digest = item.get("digest")?.asString ?: error("Missing digest")
            require(Regex("sha256:[0-9a-fA-F]{64}").matches(digest))
            val url = item["browser_download_url"].asString
            val uri = URI(url)
            require(uri.scheme == "https" && uri.host == "github.com" && uri.port == -1 &&
                uri.userInfo == null && uri.query == null && uri.fragment == null &&
                uri.path == "/$repo/releases/download/$tag/$name")
            return ReleaseAsset(name, url, size, digest.substringAfter(':').lowercase())
        }
        return ProductRelease(version, tag, root.get("body")?.takeUnless { it.isJsonNull }?.asString.orEmpty().take(5000),
            asset("Konlyut-Android-v$version.apk") ?: asset("Konlyut-v$version.apk"),
            asset("Konlyut-Windows-v$version.exe"), asset("Konlyut-Windows-Portable-v$version.zip"))
    }
}
