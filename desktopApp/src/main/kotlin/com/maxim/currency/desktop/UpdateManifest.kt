package com.maxim.currency.desktop

import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes
import java.security.*
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.HexFormat
import java.util.zip.ZipFile

internal data class UpdateFile(val size: Long, val sha: String) {
    fun check(path: Path) {
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.size(path) == size)
        val hash = MessageDigest.getInstance("SHA-256")
        DigestInputStream(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS), hash).use {
            it.transferTo(java.io.OutputStream.nullOutputStream())
        }
        require(HexFormat.of().formatHex(hash.digest()) == sha) { "SHA-256" }
    }
}

internal fun safeName(name: String): String {
    require(name.length in 1..220 && name.split('/').all {
        it.matches(Regex("[A-Za-z0-9._+-]+")) && !it.endsWith('.') &&
            !it.substringBefore('.').matches(Regex("(?i)CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]"))
    })
    require(name in setOf("Konlyut.exe","Konlyut.files","LICENSE","release","README.txt","THIRD_PARTY_NOTICES.md") ||
        name.substringBefore('/') in setOf("bin","conf","legal","lib","licenses","app") && '/' in name)
    return name
}

// Refuse aliases, links and Windows junctions, including intermediate directories.
internal fun checked(path: Path): Path {
    var p = path.toAbsolutePath().normalize().root
    for (part in path.toAbsolutePath().normalize()) {
        p = p.resolve(part)
        if (Files.notExists(p, LinkOption.NOFOLLOW_LINKS)) break
        val attr = Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        require(!attr.isSymbolicLink && !attr.isOther && (attr.isDirectory || attr.isRegularFile))
    }
    return path
}

internal data class Inventory(val version: String, val files: Map<String,UpdateFile>, val installed: Map<String,UpdateFile>) {
    fun verify(root: Path) = files.forEach { (name, f) -> f.check(checked(root.resolve(name))) }

    companion object {
        private val signatureKey by lazy {
            val text = requireNotNull(Inventory::class.java.getResourceAsStream("/update.pub"))
                .bufferedReader().use { it.readText().trim() }
            KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(text)))
        }
        fun read(path: Path, mode: String): Inventory {
            require(Files.size(checked(path)) in 1..262144)
            val text = Files.readString(path)
            val signed = text.removeSuffix("\n").substringBeforeLast('\n') + "\n"
            val signature = Base64.getDecoder().decode(text.removePrefix(signed).removeSuffix("\n"))
            val verifier = Signature.getInstance("Ed25519")
            verifier.initVerify(signatureKey)
            verifier.update(signed.toByteArray())
            require(verifier.verify(signature)) { "Signature" }
            val lines = signed.dropLast(1).lines()
            val version = lines.first().removePrefix("Konlyut/1 $mode ")
            require(lines.first() == "Konlyut/1 $mode $version" && validVersion(version))
            val files = linkedMapOf<String,UpdateFile>()
            val installed = linkedMapOf<String,UpdateFile>()
            val names = mutableSetOf<String>()
            for (record in lines.drop(1)) {
                val parts = record.split(' ')
                require(parts.size == 3)
                val (sha,length,name) = parts
                require(names.add(name.lowercase()) && sha.matches(Regex("[a-f0-9]{64}")))
                val size = length.toLong()
                require(size in 0..500_000_000)
                if (mode != "release") require(safeName(name) != "Konlyut.files")
                if (mode == "release" && name.startsWith("installed/")) {
                    installed[safeName(name.removePrefix("installed/"))] = UpdateFile(size,sha)
                } else files[name] = UpdateFile(size,sha)
            }
            require(files.size <= 1500 && files.values.sumOf { it.size } <= 1_500_000_000)
            if (mode == "release") {
                require("Konlyut.exe" in installed && "app/Konlyut.jar" in installed)
                require(files.keys == setOf(packageName("installer",version),packageName("portable",version)))
            } else require(files.keys.containsAll(listOf("Konlyut.exe","app/Konlyut.jar","bin/javaw.exe","lib/modules")))
            return Inventory(version,files,installed)
        }
    }
}

internal fun validVersion(v: String) = v.matches(Regex("(0|[1-9][0-9]{0,4})(\\.(0|[1-9][0-9]{0,4})){2}")) &&
    v.split('.').all { it.toInt() <= 65535 }

internal fun packageName(mode: String, version: String) = when(mode) {
    "installer" -> "Konlyut-Windows-v$version.exe"
    "portable" -> "Konlyut-Windows-Portable-v$version.zip"
    else -> error("Distribution")
}

internal fun unpackPortable(zip: Path, destination: Path, version: String): Inventory {
    Files.createDirectory(checked(destination))
    return ZipFile(zip.toFile(), Charsets.UTF_8).use { archive ->
        require(archive.size() in 2..1501)
        val entries = archive.entries().asSequence().toList()
        val aliases = mutableSetOf<String>()
        entries.forEach {
            require(!it.isDirectory && aliases.add(safeName(it.name).lowercase()) && it.size in 0..500_000_000)
        }
        fun extract(name: String, limit: Long) {
            val file = checked(destination.resolve(name))
            Files.createDirectories(file.parent)
            val entry = requireNotNull(archive.getEntry(name))
            require(entry.size <= limit)
            archive.getInputStream(entry).use { input ->
                Files.newOutputStream(file, StandardOpenOption.CREATE_NEW).use { output ->
                    val buffer = ByteArray(65536)
                    var left = entry.size
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        left -= count
                        require(left >= 0)
                        output.write(buffer,0,count)
                    }
                    require(left == 0L)
                }
            }
        }
        extract("Konlyut.files",262144)
        val inv = Inventory.read(destination.resolve("Konlyut.files"),"portable")
        require(inv.version == version && entries.map { it.name }.toSet() == inv.files.keys + "Konlyut.files")
        for ((name,file) in inv.files) extract(name,file.size)
        inv.verify(destination)
        inv
    }
}
