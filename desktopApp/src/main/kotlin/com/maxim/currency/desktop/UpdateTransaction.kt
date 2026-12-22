package com.maxim.currency.desktop

import com.maxim.currency.data.ReleaseCatalog
import java.nio.channels.FileChannel
import java.nio.file.*
import java.nio.file.StandardCopyOption.*
import java.nio.file.StandardOpenOption.*
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.jar.JarFile

internal const val WORK = ".konlyut-update"
private const val INDEX = "Konlyut.files"
private const val WORKER = "com.maxim.currency.desktop.UpdateWorker"
private fun Path.existsSafe() = Files.exists(checked(this),LinkOption.NOFOLLOW_LINKS)
internal fun atomicText(file: Path, value: String) {
    val tmp = Files.createTempFile(checked(file.parent),"journal-", ".part")
    try {
        Files.writeString(tmp,value,WRITE,SYNC)
        Files.move(tmp,checked(file),ATOMIC_MOVE,REPLACE_EXISTING)
    } finally { Files.deleteIfExists(tmp) }
}

private fun verifyWindowsVersion(file: Path, version: String) {
    val info = com.sun.jna.platform.win32.VersionUtil.getFileVersionInfo(checked(file).toString())
    require(listOf(info.fileVersionMajor, info.fileVersionMinor, info.fileVersionRevision,
        info.fileVersionBuild).joinToString(".") == "$version.0")
}

internal fun validateHome(root: Path, mode: String, version: String): Inventory {
    val inventory = Inventory.read(root.resolve(INDEX),mode)
    require(inventory.version == version)
    inventory.verify(root)
    verifyWindowsVersion(root.resolve("Konlyut.exe"),version)
    JarFile(root.resolve("app/Konlyut.jar").toFile()).use {
        require(it.getInputStream(it.getJarEntry("konlyut-version.txt")).bufferedReader().use { r -> r.readText().trim() } == version)
    }
    if (mode == "installer") require(root.resolve("unins000.exe").existsSafe() &&
        root.resolve("unins000.dat").existsSafe())
    return inventory
}

private fun copyAtomic(source: Path, target: Path) {
    checked(target)
    Files.createDirectories(target.parent)
    val temporary = Files.createTempFile(target.parent,".konlyut-", ".part")
    try {
        Files.copy(checked(source),temporary,REPLACE_EXISTING)
        Files.move(temporary,target,ATOMIC_MOVE,REPLACE_EXISTING)
    } finally { Files.deleteIfExists(temporary) }
}

internal class UpdateTransaction(val root: Path, val mode: String) {
    val work = root.resolve(WORK)
    val backup = work.resolve("previous")
    val stage = work.resolve("next")
    val ticket = work.resolve("release.update")
    val pending = work.resolve("pending")
    val result = work.resolve("result")
    val ack = work.resolve("started")
    val lock = work.resolve("worker.lock")
    val owned = work.resolve("owner")
    val release get() = Inventory.read(ticket,"release").also {
        require(ReleaseCatalog.compare(it.version,productVersion) > 0)
    }
    fun begin(): Inventory {
        val current = validateHome(root,mode,productVersion)
        if (work.existsSafe()) clean()
        Files.createDirectory(checked(work))
        Files.writeString(owned,"Konlyut/1 $mode",CREATE_NEW)
        return current
    }

    fun prepare(old: Inventory) {
        val next = release
        val name = packageName(mode,next.version)
        val pack = work.resolve(name)
        next.files.getValue(name).check(checked(pack))
        requireSpace(old.files.values.sumOf { it.size } + 2 * Files.size(pack) + 128_000_000)
        val incoming = if (mode == "portable") unpackPortable(pack,stage,next.version).files.keys
            else next.installed.keys
        if (mode == "installer") verifyWindowsVersion(pack,next.version)
        checkTargets(old,incoming)
        for (path in old.files.keys + INDEX) {
            val dst = backup.resolve(path)
            Files.createDirectories(checked(dst.parent))
            Files.copy(checked(root.resolve(path)),checked(dst))
        }
        Inventory.read(backup.resolve(INDEX),mode).verify(backup)
    }

    fun requireSpace(bytes: Long) {
        if (Files.getFileStore(root).usableSpace < bytes) throw java.io.IOException("disk-space")
    }

    private fun checkTargets(old: Inventory, paths: Set<String>) {
        for (name in paths) {
            val path = checked(root.resolve(name))
            require(name in old.files || !path.existsSafe()) { "unmanaged" }
        }
    }

    fun spawn() {
        val parent = ProcessHandle.current().pid()
        val process = ProcessBuilder(backup.resolve("bin/javaw.exe").toString(),
            "-cp",backup.resolve("app/Konlyut.jar").toString(),WORKER,mode,parent.toString())
            .directory(root.toFile()).start()
        repeat(200) {
            if (work.resolve("ready").existsSafe() && process.isAlive) return
            check(process.isAlive)
            Thread.sleep(50)
        }
        error("Worker startup timeout")
    }

    private fun launch(token: String? = null) {
        val builder = ProcessBuilder(checked(root.resolve("Konlyut.exe")).toString()).directory(root.toFile())
        builder.environment().remove("KONLYUT_UPDATE_START")
        if (token != null) builder.environment()["KONLYUT_UPDATE_START"] = token
        val launcher = builder.start()
        check(launcher.waitFor(15,TimeUnit.SECONDS) && launcher.exitValue() == 0)
    }

    private fun install(old: Inventory, next: Inventory) {
        val name = packageName(mode,next.version)
        val pack = checked(work.resolve(name))
        next.files.getValue(name).check(pack)
        if (mode == "installer") {
            checkTargets(old,next.installed.keys)
            verifyWindowsVersion(pack,next.version)
            val setup = ProcessBuilder(pack.toString(),"/SP-","/VERYSILENT","/SUPPRESSMSGBOXES",
                "/NORESTART","/NOCLOSEAPPLICATIONS","/NORESTARTAPPLICATIONS","/DIR=$root")
                .directory(work.toFile()).start()
            atomicText(work.resolve("setup.pid"),setup.pid().toString())
            check(setup.waitFor(10,TimeUnit.MINUTES)) { "timeout" }
            check(setup.exitValue() == 0) { "installer" }
        } else {
            val fresh = Inventory.read(stage.resolve(INDEX),mode)
            require(fresh.version == next.version)
            fresh.verify(stage)
            checkTargets(old,fresh.files.keys)
            for (file in fresh.files.keys + INDEX) {
                if (file != INDEX && old.files[file] == fresh.files[file]) continue
                copyAtomic(stage.resolve(file),root.resolve(file))
            }
            for (file in old.files.keys - fresh.files.keys) {
                val path = checked(root.resolve(file))
                old.files.getValue(file).check(path)
                Files.delete(path)
            }
        }
        val installed = validateHome(root,mode,next.version)
        if (mode == "installer") require(installed.files == next.installed)
    }

    private fun restore() {
        require(mode == "portable")
        val old = Inventory.read(backup.resolve(INDEX),mode)
        require(old.version == productVersion)
        old.verify(backup)
        val fresh = Inventory.read(stage.resolve(INDEX),mode)
        for (file in fresh.files.keys - old.files.keys) {
            val path = checked(root.resolve(file))
            if (path.existsSafe()) {
                fresh.files.getValue(file).check(path)
                Files.delete(path)
            }
        }
        for (file in old.files.keys + INDEX) {
            val path = checked(root.resolve(file))
            if (file != INDEX && path.existsSafe() && runCatching { old.files.getValue(file).check(path) }.isSuccess) continue
            if (file != INDEX && path.existsSafe()) fresh.files.getValue(file).check(path)
            copyAtomic(backup.resolve(file),path)
        }
        validateHome(root,mode,productVersion)
    }

    private fun complete(status: String) {
        atomicText(result,status)
        Files.deleteIfExists(pending)
    }

    fun execute(parent: Long) {
        require(checked(owned).existsSafe() && Files.readString(owned) == "Konlyut/1 $mode")
        FileChannel.open(checked(lock),CREATE,WRITE).use { channel ->
            val lease = channel.tryLock() ?: return
            lease.use {
                val old = Inventory.read(backup.resolve(INDEX),mode)
                require(old.version == productVersion)
                val next = release
                val token = UUID.randomUUID().toString()
                if (parent > 0) {
                    require(!pending.existsSafe())
                    val app = ProcessHandle.of(parent).orElseThrow()
                    require(Path.of(app.info().command().orElseThrow()).toRealPath() == root.resolve("bin/javaw.exe").toRealPath())
                    atomicText(pending,token)
                    try {
                        atomicText(work.resolve("ready"),"ready")
                        app.onExit().get(90,TimeUnit.SECONDS)
                    } catch (e: Exception) {
                        Files.deleteIfExists(pending)
                        throw e
                    }
                } else require(pending.existsSafe())
                try {
                    if (parent == 0L) {
                        if (ack.existsSafe() && Files.readString(ack) == Files.readString(pending)) {
                            validateHome(root,mode,next.version)
                            complete("success")
                            launch()
                            return
                        }
                        error("interrupted")
                    }
                    validateHome(root,mode,productVersion)
                    install(old,next)
                    launch(token)
                    repeat(450) {
                        if (ack.existsSafe() && Files.readString(ack) == token) {
                            complete("success")
                            return
                        }
                        Thread.sleep(100)
                    }
                    error("startup")
                } catch (failure: Exception) {
                    atomicText(work.resolve("error"),failure.javaClass.simpleName)
                    if (mode == "portable" && pending.existsSafe()) restore()
                    if (mode == "installer" && work.resolve("setup.pid").existsSafe()) {
                        val pid = Files.readString(work.resolve("setup.pid")).toLong()
                        if (ProcessHandle.of(pid).isPresent) return
                    }
                    // Inno Setup owns its uninstall data. Never roll it back by copying files.
                    val actual = Inventory.read(root.resolve(INDEX),mode)
                    require(actual.version == productVersion || actual.version == next.version)
                    validateHome(root,mode,actual.version)
                    complete(if (actual.version == productVersion) "failed" else "unconfirmed")
                    if (actual.version == productVersion || parent == 0L) launch()
                }
            }
        }
    }

    fun clean() {
        if (!work.existsSafe() || pending.existsSafe()) return
        require(owned.existsSafe() && Files.readString(owned) == "Konlyut/1 $mode")
        FileChannel.open(checked(lock),CREATE,WRITE).use { channel ->
            val lease = channel.tryLock() ?: return
            lease.use {
                for (dir in listOf(backup,stage)) {
                    if (!dir.existsSafe()) continue
                    val index = dir.resolve(INDEX)
                    val names = if (index.existsSafe()) Inventory.read(index,mode).files.keys
                        else Inventory.read(root.resolve(INDEX),mode).files.keys
                    val dirs = mutableSetOf<Path>()
                    for (name in names) {
                        val file = checked(dir.resolve(name))
                        Files.deleteIfExists(file)
                        var p = file.parent
                        while (p != dir) { dirs.add(p); p = p.parent }
                    }
                    dirs.sortedByDescending { it.nameCount }.forEach { Files.deleteIfExists(it) }
                    Files.deleteIfExists(index)
                    Files.delete(dir)
                }
                if (ticket.existsSafe()) runCatching { Inventory.read(ticket,"release") }.getOrNull()?.let {
                    Files.deleteIfExists(checked(work.resolve(packageName(mode,it.version))))
                }
                for (name in listOf("release.update","payload.part","manifest.part","ready","setup.pid","started","error","result"))
                    Files.deleteIfExists(checked(work.resolve(name)))
            }
        }
        Files.deleteIfExists(lock)
        Files.deleteIfExists(owned)
        Files.delete(work)
    }
}

internal object UpdateWorker {
    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 2 && args[0] in setOf("installer","portable"))
        val root = checked(Path.of("").toAbsolutePath().normalize())
        val tx = UpdateTransaction(root,args[0])
        require(Path.of(UpdateWorker::class.java.protectionDomain.codeSource.location.toURI()) == tx.backup.resolve("app/Konlyut.jar"))
        tx.execute(args[1].toLong())
    }
}
