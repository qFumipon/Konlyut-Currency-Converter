package com.maxim.currency.desktop.steam

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import java.nio.file.Files
import java.nio.file.Path

internal enum class SteamActivity { IDLE, BUSY, UNKNOWN }

internal interface SteamHost {
    fun launchedClient(): ProcessImage? = null
    fun activity(session: SteamDebugSession): SteamActivity = SteamActivity.UNKNOWN
    fun stopDebugging(session: SteamDebugSession, confirmUnknown: Boolean,
        stillVerified: () -> Boolean): String = "shutdown_failed"
    fun running(): Boolean
    fun paths(): List<Path>
    fun startupRegistration(): String
    fun restartWithDebugging(allowed: () -> Boolean): String = "restart_unavailable"
    fun startWithDebugging(allowed: () -> Boolean): String
}
// Only extract the library roots used for activity checks. No app IDs are retained.
internal fun steamLibraryRoots(contents: String): List<Path>? = runCatching {
    val pathEntry = Regex("""\s*"path"\s+"((?:[^"\\]|\\\\)+)"\s*""")
    val rows = contents.lineSequence().filter { it.trimStart().startsWith("\"path\"", true) }.toList()
    if (rows.isEmpty()) return null
    rows.map { line ->
        val raw = pathEntry.matchEntire(line)?.groupValues?.get(1) ?: return null
        Path.of(raw.replace("\\\\", "\\")).takeIf { it.isAbsolute } ?: return null
    }.distinct()
}.getOrNull()

internal object SteamInstallation : SteamHost {
    @Volatile private var launched: Process? = null
    override fun launchedClient(): ProcessImage? = runCatching {
        launched?.toHandle()?.let { handle ->
            val info = handle.info()
            ProcessImage(handle.pid(), info.startInstant().orElseThrow(), Path.of(info.command().orElseThrow()).toRealPath())
        }
    }.getOrNull()
    @Volatile private var lastRunningPath: Path? = null
    override fun running(): Boolean = ProcessHandle.allProcesses().use { processes ->
        processes.map { it.info().command().orElse("") }
            .filter { it.substringAfterLast('\\').equals("steam.exe", true) }
            .findFirst().map { lastRunningPath = Path.of(it); true }.orElse(false)
    }

    override fun paths(): List<Path> =
        registeredPaths().ifEmpty { listOfNotNull(lastRunningPath?.takeIf(Files::isRegularFile)) }

    internal fun registeredPaths(): List<Path> {
        val registry = listOf(
            Triple(WinReg.HKEY_CURRENT_USER, "Software\\Valve\\Steam", "SteamExe"),
            Triple(WinReg.HKEY_LOCAL_MACHINE, "SOFTWARE\\WOW6432Node\\Valve\\Steam", "InstallPath"),
            Triple(WinReg.HKEY_LOCAL_MACHINE, "SOFTWARE\\Valve\\Steam", "InstallPath"))
        return registry.mapNotNull { (root,key,value) -> runCatching {
            val path = Path.of(Advapi32Util.registryGetStringValue(root,key,value))
            (if (value == "SteamExe") path else path.resolve("steam.exe")).toRealPath()
                .takeIf { it.fileName.toString().equals("steam.exe", true) && Files.isRegularFile(it) }
        }.getOrNull() }.distinct()
    }

    // Only on explicit user launch. Never shut down a running Steam client or game.
    override fun startupRegistration(): String = runCatching {
        val key = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
        if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, key, "Steam")) "registered" else "absent"
    }.getOrDefault("unknown")

    override fun startWithDebugging(allowed: () -> Boolean): String {
        if (running()) return "debug_port_missing"
        if (helperRunning()) return "steam_exiting"
        val path = paths().singleOrNull() ?: return "installation_unconfirmed"
        if (!signedByValve(path) || running()) return "installation_unconfirmed"
        return start(path, allowed)
    }

    override fun restartWithDebugging(allowed: () -> Boolean): String {
        if (!running()) return startWithDebugging(allowed)
        val path = lastRunningPath ?: return "installation_unconfirmed"
        val real = runCatching { path.toRealPath() }.getOrNull() ?: return "installation_unconfirmed"
        if (real !in paths() || !signedByValve(real)) return "installation_unconfirmed"
        val current = ProcessHandle.allProcesses().use { all ->
            all.filter { it.info().command().orElse("").equals(path.toString(), true) }.toList()
        }
        val client = current.singleOrNull() ?: return "installation_unconfirmed"
        if (busy(real, client)) return "steam_busy"
        if (!allowed() || !client.isAlive) return "launch_cancelled"

        val stopped = requestShutdown(real, allowed) { !client.isAlive && !running() && !helperRunning() }
        return if (stopped == "steam_stopped") start(real, allowed) else stopped
    }

    private fun liveImage(image: ProcessImage): ProcessHandle? = runCatching {
        ProcessHandle.of(image.pid).orElseThrow().takeIf {
            val info = it.info()
            it.isAlive && info.startInstant().orElse(null) == image.start &&
                Path.of(info.command().orElseThrow()).toRealPath() == image.file
        }
    }.getOrNull()

    override fun activity(session: SteamDebugSession): SteamActivity {
        val client = liveImage(session.client) ?: return SteamActivity.UNKNOWN
        return runCatching { checkActivity(session.client.file, client) }.getOrDefault(SteamActivity.UNKNOWN)
    }

    override fun stopDebugging(session: SteamDebugSession, confirmUnknown: Boolean,
        stillVerified: () -> Boolean): String {
        val client = liveImage(session.client) ?: return "listener_changed"
        val helper = liveImage(session.helper) ?: return "listener_changed"
        if (!stillVerified() || !client.isAlive || !helper.isAlive) return "listener_changed"
        when (activity(session)) {
            SteamActivity.BUSY -> return "steam_busy"
            SteamActivity.UNKNOWN -> if (!confirmUnknown) return "steam_activity_unknown"
            SteamActivity.IDLE -> Unit
        }
        // -shutdown addresses the Steam instance globally. Reject ambiguity about the running client.
        val soleClient = ProcessHandle.allProcesses().use { all ->
            all.filter { it.info().command().orElse("").substringAfterLast('\\').equals("steam.exe", true) }
                .mapToLong { it.pid() }.toArray().singleOrNull() == client.pid()
        }
        if (!soleClient || !client.isAlive || !helper.isAlive) return "listener_changed"
        return requestShutdown(session.client.file, { true }) {
            !client.isAlive && !helper.isAlive && !helperRunning()
        }
    }

    private fun requestShutdown(executable: Path, allowed: () -> Boolean, stopped: () -> Boolean): String {
        val shutdown = ProcessBuilder(executable.toString(), "-shutdown").directory(executable.parent.toFile())
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(25)
        do {
            if (!allowed()) return "launch_cancelled"
            if (!shutdown.isAlive && shutdown.exitValue() != 0) return "shutdown_failed"
            if (stopped()) return "steam_stopped"
            Thread.sleep(250)
        } while (System.nanoTime() < deadline)
        return "shutdown_timeout"
    }

    private fun helperRunning() = ProcessHandle.allProcesses().use { all ->
        all.anyMatch { it.info().command().orElse("").substringAfterLast('\\').equals("steamwebhelper.exe", true) }
    }

    private fun busy(executable: Path, client: ProcessHandle): Boolean =
        runCatching { checkActivity(executable, client) }.getOrDefault(SteamActivity.UNKNOWN) == SteamActivity.BUSY

    private fun checkActivity(executable: Path, client: ProcessHandle): SteamActivity {
        val safeChildren = setOf("steamwebhelper.exe","steamservice.exe","steamerrorreporter.exe","crashhandler.exe")
        if (client.descendants().use { children -> children.anyMatch { child ->
                child.info().command().orElse("").substringAfterLast('\\').lowercase() !in safeChildren
            } }) return SteamActivity.BUSY
        // Positive local evidence blocks shutdown. Other libraries and download activity
        // may be unavailable, so the caller also explicitly confirms the client's state.
        val appsKey = "Software\\Valve\\Steam\\Apps"
        val steamApps = executable.parent.resolve("steamapps")
        fun pendingWork(apps: Path): Boolean = listOf("downloading", "staging").any { folder ->
            try { Files.list(apps.resolve(folder)).use { it.findAny().isPresent } }
            catch (_: java.nio.file.NoSuchFileException) { false }
        }
        if (Files.isRegularFile(executable.parent.resolve("steam.exe.new")) || pendingWork(steamApps))
            return SteamActivity.BUSY
        val registry = WinReg.HKEY_CURRENT_USER
        if (!Advapi32Util.registryKeyExists(registry, appsKey)) return SteamActivity.UNKNOWN
        val gameRunning = Advapi32Util.registryGetKeys(registry, appsKey).any { app ->
            val key = "$appsKey\\$app"
            Advapi32Util.registryValueExists(registry, key, "Running") &&
                Advapi32Util.registryGetIntValue(registry, key, "Running") != 0
        }
        if (gameRunning) return SteamActivity.BUSY
        val libraries = Files.newInputStream(steamApps.resolve("libraryfolders.vdf")).use {
            it.readNBytes(262_145).takeIf { data -> data.size <= 262_144 }
        }?.let { steamLibraryRoots(it.toString(Charsets.UTF_8)) } ?: return SteamActivity.UNKNOWN
        // The extra libraries may be on removable drives or network shares. If present,
        // ask the user to confirm activity; do not traverse their paths during shutdown.
        return if (libraries.all { it.normalize() == executable.parent } && Files.isReadable(steamApps))
            SteamActivity.IDLE else SteamActivity.UNKNOWN
    }

    internal fun signedByValve(path: Path): Boolean {
        val encodedPath = java.util.Base64.getEncoder().encodeToString(path.toString().toByteArray(Charsets.UTF_8))
        val dollar = '$'
        val (_, signer) = runSteamPowerShell("""
            ${dollar}file = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('$encodedPath'))
            ${dollar}s = Get-AuthenticodeSignature -LiteralPath ${dollar}file -ErrorAction Stop
            if (${dollar}s.Status -eq 'Valid' -and ${dollar}s.SignerCertificate.Subject -match '(?:^|, *)O=Valve Corp(?:oration|\.)?(?:,|$)') { [Console]::Write('Valve') }
        """.trimIndent())
        return signer == "Valve"
    }

    private fun start(path: Path, allowed: () -> Boolean): String {
        if (!allowed() || running() || helperRunning()) return "launch_cancelled"
        launched = ProcessBuilder(path.toString(), "-cef-enable-debugging").directory(path.parent.toFile()).start()
        return "starting"
    }
}
