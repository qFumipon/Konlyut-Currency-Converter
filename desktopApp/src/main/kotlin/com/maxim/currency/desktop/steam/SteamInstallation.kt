package com.maxim.currency.desktop.steam

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.Tlhelp32
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinError
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.platform.win32.WinReg
import java.nio.file.Files
import java.nio.file.Path

internal enum class SteamActivity { IDLE, BUSY, UNKNOWN }

internal interface SteamHost {
    fun launchedClient(): ProcessImage? = null
    fun activity(session: SteamDebugSession): SteamActivity = SteamActivity.UNKNOWN
    fun stopDebugging(session: SteamDebugSession, confirmUnknown: Boolean,
        stillVerified: () -> Boolean): String = "shutdown_failed"
    fun stillRunning(image: ProcessImage): Boolean = running()
    fun running(): Boolean
    fun findClient(): SteamPresence = SteamPresence(running())
    fun processIds(): Set<Int>? = null
    suspend fun watchChanges(onChange: () -> Unit) {}
    fun activePidMatches(image: ProcessImage): Boolean = false
    fun paths(): List<Path>
    fun startupRegistration(): String
    fun restartWithDebugging(allowed: () -> Boolean): String = "restart_unavailable"
    fun startWithDebugging(allowed: () -> Boolean): String
    fun withLaunchLock(action: () -> String?): String? = action()
    fun recoveryTarget(): SteamRecoveryTarget? = null
    fun prepareMode(target: SteamRecoveryTarget): PreparedSteamCheck? = null
    fun prepareLaunch(target: SteamRecoveryTarget): PreparedSteamCheck? = null
    fun normalMode(target: SteamRecoveryTarget, prepared: PreparedSteamCheck?, allowed: () -> Boolean): Boolean = false
    fun stopForRecovery(target: SteamRecoveryTarget, allowed: () -> Boolean, sent: () -> Unit): String = "launch_cancelled"
    fun startAfterRecovery(target: SteamRecoveryTarget, prepared: PreparedSteamCheck?, allowed: () -> Boolean): String = "launch_cancelled"
}
// Reuse only parsing. Each scan still reads the file and rechecks every live queue.
internal class SteamLibraryCache {
    private data class Entry(val primary: Path, val hash: ByteArray, val roots: List<Path>)
    private var last: Entry? = null

    @Synchronized fun roots(primary: Path, bytes: ByteArray): List<Path>? {
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        val previous = last
        if (previous != null && primary == previous.primary && hash.contentEquals(previous.hash)) {
            recoveryTrace?.event("library_cache", "same_contents")
            return previous.roots
        }
        last = null
        recoveryTrace?.event("library_cache", when {
            previous == null -> "empty"
            previous.primary != primary -> "installation_changed"
            else -> "contents_changed"
        }, "SKIPPED")
        val parsed = steamLibraryRoots(bytes.toString(Charsets.UTF_8)) ?: return null
        val roots = java.util.List.copyOf(parsed)
        last = Entry(primary, hash, roots)
        return roots
    }
}

// Only extract the library roots used for activity checks. No app IDs are retained.
internal fun steamLibraryRoots(contents: String): List<Path>? = runCatching {
    val pathEntry = Regex("""\s*"path"\s+"((?:[^"\\]|\\\\)+)"\s*""")
    val rows = contents.lineSequence().filter { it.trimStart().startsWith("\"path\"", true) }.toList()
    if (rows.isEmpty() || rows.size > 64 || Regex(""""path"""", RegexOption.IGNORE_CASE).findAll(contents).count() != rows.size)
        return null
    if (contents.count { it == '{' } != contents.count { it == '}' }) return null
    // Reject legacy drive entries and incomplete numbered library records.
    val records = Regex("""(?m)^\s*"\d+"\s*\{""").findAll(contents).count()
    if (records != 0 && (records != rows.size || !contents.trimEnd().endsWith("}"))) return null
    if (Regex("""(?m)^\s*"\d+"\s+"(?!\d+")""").containsMatchIn(contents)) return null
    rows.map { line ->
        val raw = pathEntry.matchEntire(line)?.groupValues?.get(1) ?: return null
        Path.of(raw.replace("\\\\", "\\")).takeIf { it.isAbsolute } ?: return null
    }.distinct()
}.getOrNull()

// Check only local fixed drives and immediate work queues. Never follow a
// library junction to a network share or interpret access errors as empty.
internal fun steamLibraryActivity(primary: Path, roots: List<Path>): SteamActivity = runCatching {
    if (!(primary in roots).checkedBy("libraries", "primary_missing")) return SteamActivity.UNKNOWN
    fun localDirectory(path: Path): Boolean {
        val attributes = Kernel32.INSTANCE.GetFileAttributes(path.toString())
        return attributes != -1 && attributes and WinNT.FILE_ATTRIBUTE_REPARSE_POINT == 0 &&
            attributes and WinNT.FILE_ATTRIBUTE_DIRECTORY != 0 && Files.isReadable(path)
    }
    for (root in listOf(primary) + roots.filterNot { it == primary }) {
        if (!root.isAbsolute || root != root.normalize() || root.nameCount > 64 ||
            !root.root.toString().matches(Regex("""[A-Za-z]:\\""")) ||
            Kernel32.INSTANCE.GetDriveType(root.root.toString()) != 3) {
            recoveryTrace?.event("libraries", "unsupported_drive", "UNKNOWN")
            return SteamActivity.UNKNOWN
        }
        var dir = root.root
        for (part in root.resolve("steamapps")) {
            dir = dir.resolve(part)
            if (!localDirectory(dir).checkedBy("library_directory", "inaccessible_or_redirected"))
                return SteamActivity.UNKNOWN
        }
        for (name in listOf("downloading", "staging")) {
            val queue = dir.resolve(name)
            if (Files.notExists(queue, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue
            if (!localDirectory(queue).checkedBy(name, "queue_unreadable")) return SteamActivity.UNKNOWN
            if (Files.list(queue).use { it.findAny().isPresent }) {
                recoveryTrace?.event(name, "pending_$name", "FAIL")
                return SteamActivity.BUSY
            }
        }
        if (!localDirectory(dir)) return SteamActivity.UNKNOWN
    }
    recoveryTrace?.event("libraries", "queues_clear", "PASS", "count" to roots.size.toLong())
    SteamActivity.IDLE
}.onFailure { recoveryTrace?.event("libraries", "scan_failed", "UNKNOWN") }.getOrDefault(SteamActivity.UNKNOWN)

internal object SteamInstallation : SteamHost {
    private val librariesCache = SteamLibraryCache()
    @Volatile private var launched: Process? = null
    private fun ProcessHandle.image(): ProcessImage {
        val info = info()
        return ProcessImage(pid(), info.startInstant().orElseThrow(), Path.of(info.command().orElseThrow()).toRealPath())
    }

    override fun launchedClient(): ProcessImage? = runCatching { launched?.toHandle()?.image() }.getOrNull()
    @Volatile private var lastRunningPath: Path? = null
    override fun stillRunning(image: ProcessImage) = liveImage(image) != null
    override fun processIds() = windowsProcessIds()
    override suspend fun watchChanges(onChange: () -> Unit) = watchSteamKey(ACTIVE_KEY, onChange)
    override fun running() = findClient().running
    override fun findClient(): SteamPresence = ProcessHandle.allProcesses().use { processes ->
        val process = processes.filter {
            it.info().command().orElse("").substringAfterLast('\\').equals("steam.exe", true)
        }.findFirst().orElse(null) ?: return SteamPresence(false)
        val image = runCatching { process.image() }.getOrNull()
        lastRunningPath = image?.file
        // A disappearing/inaccessible image must never count as proof of absence.
        SteamPresence(true, image)
    }

    override fun paths(): List<Path> =
        registeredPaths().ifEmpty { listOfNotNull(lastRunningPath?.takeIf(Files::isRegularFile)) }

    internal fun registeredPaths(): List<Path> {
        val registry = listOf(
            Triple(WinReg.HKEY_CURRENT_USER, "Software\\Valve\\Steam", "SteamExe"),
            Triple(WinReg.HKEY_LOCAL_MACHINE, "SOFTWARE\\WOW6432Node\\Valve\\Steam", "InstallPath"),
            Triple(WinReg.HKEY_LOCAL_MACHINE, "SOFTWARE\\Valve\\Steam", "InstallPath"))
        return registry.mapIndexedNotNull { index, (root,key,value) -> runCatching {
            val path = Path.of(Advapi32Util.registryGetStringValue(root,key,value))
            (if (value == "SteamExe") path else path.resolve("steam.exe")).toRealPath()
                .takeIf { it.fileName.toString().equals("steam.exe", true) && Files.isRegularFile(it) }
        }.getOrNull().also {
            recoveryTrace?.event("installation_entry", if (it != null) "valid_path" else "unavailable",
                if (it != null) "PASS" else "UNKNOWN", "entry" to index.toLong())
        } }.distinct()
    }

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

        val stopped = stopForRestart(real, client, allowed)
        return if (stopped == "steam_stopped") start(real, allowed) else stopped
    }

    private fun stopForRestart(path: Path, client: ProcessHandle, allowed: () -> Boolean,
        started: java.time.Instant? = null, sent: () -> Unit = {}): String =
        requestShutdown(path, allowed, started, client, sent) {
            !client.isAlive && !clientOrHelperRunning()
        }

    // Test, portable and installed builds have independent profile locks, but
    // share one Steam client in this Windows session. Never queue a stale launch.
    override fun withLaunchLock(action: () -> String?): String? {
        val kernel = Kernel32.INSTANCE
        val mutex = kernel.CreateMutex(null, false, "Local\\Konlyut.Steam.Launch") ?: run {
            recoveryTrace?.event("mutex_create", "create_failed", "UNKNOWN")
            return null
        }
        try {
            when (val wait = kernel.WaitForSingleObject(mutex, 0)) {
                WinBase.WAIT_OBJECT_0, WinBase.WAIT_ABANDONED ->
                    try {
                        recoveryTrace?.event("mutex_wait", if (wait == WinBase.WAIT_ABANDONED) "abandoned" else "available")
                        return action()
                    } finally { kernel.ReleaseMutex(mutex).checkedBy("mutex_release", "release_failed") }
                else -> {
                    recoveryTrace?.event("mutex_wait", if (wait == WinError.WAIT_TIMEOUT) "busy" else "wait_failed", "FAIL")
                    return null
                }
            }
        } finally { kernel.CloseHandle(mutex) }
    }

    // The active Windows user's Steam process must report a completed login. Reduce
    // ActiveUser to a boolean immediately; never read login files or the client command line.
    private const val STEAM_KEY = "Software\\Valve\\Steam"
    private const val ACTIVE_KEY = "$STEAM_KEY\\ActiveProcess"

    override fun activePidMatches(image: ProcessImage) = runCatching {
        Advapi32Util.registryGetIntValue(WinReg.HKEY_CURRENT_USER, ACTIVE_KEY, "pid").toLong() == image.pid
    }.getOrDefault(false)

    private fun loginStamp(client: ProcessImage): Long? {
        val root = WinReg.HKEY_CURRENT_USER
        if (timedSteamCheck("game_indicator") { Advapi32Util.registryValueExists(root, STEAM_KEY, "RunningAppID") }) {
            if (!timedSteamCheck("game_status") { Advapi32Util.registryGetIntValue(root, STEAM_KEY, "RunningAppID") == 0 }
                    .checkedBy("game", "game_running")) return null
        } else recoveryTrace?.event("game", "indicator_absent", "SKIPPED")
        val key = timedSteamCheck("login_key") { Advapi32Util.registryGetKey(root, ACTIVE_KEY, WinNT.KEY_READ).value }
        try {
            val before = Advapi32Util.registryQueryInfoKey(key, 0).lpftLastWriteTime.toTime()
            if (!timedSteamCheck("login_process") { Advapi32Util.registryGetIntValue(key, "pid").toLong() == client.pid }
                    .checkedBy("login_pid", "pid_mismatch") ||
                !timedSteamCheck("login_indicator") { Advapi32Util.registryGetIntValue(key, "ActiveUser") != 0 }
                    .checkedBy("login", "not_signed_in")) return null
            // Detect account changes between polls, including reuse of the same PID.
            return timedSteamCheck("login_timestamp") { Advapi32Util.registryQueryInfoKey(key, 0).lpftLastWriteTime.toTime() }
                .takeIf { (it == before).checkedBy("login_snapshot", "concurrent_login_write") }
                ?.takeIf { (it >= client.start.toEpochMilli()).checkedBy("login_freshness", "predates_client") }
        } finally { Advapi32Util.registryCloseKey(key) }
    }

    override fun recoveryTarget(): SteamRecoveryTarget? = runCatching {
        val pid = timedSteamCheck("registered_pid") {
            Advapi32Util.registryGetIntValue(WinReg.HKEY_CURRENT_USER, ACTIVE_KEY, "pid").toLong()
        }
        if (!(pid > 0).checkedBy("active_process", "invalid_pid")) return null
        val client = timedSteamCheck("client_handle") { ProcessHandle.of(pid).orElseThrow() }
        val image = timedSteamCheck("client_image") { client.image() }
        recoveryTrace?.let { it.log.process(it.id, false, image.pid, image.start.toEpochMilli()) }
        val stamp = timedSteamCheck("login_snapshot_read") { loginStamp(image) } ?: return null
        recoveryTrace?.let { it.log.loginReady(it.id, image) }
        val registered = timedSteamCheck("installation_scan") { registeredPaths() }
        if (!(image.file in registered).checkedBy("installation", "client_not_registered")) return null
        val helpers = timedSteamCheck("direct_children") {
            client.children().use { children ->
                children.filter { child ->
                    val info = child.info()
                    val browser = info.command().orElse("").substringAfterLast('\\').equals("steamwebhelper.exe", true)
                    if (browser) recoveryTrace?.event("direct_browser", "observed", "PASS",
                        "pid" to child.pid(), "startMs" to (info.startInstant().orElse(null)?.toEpochMilli() ?: -1L))
                    browser
                }.toList()
            }
        }
        recoveryTrace?.event("browser_children", when (helpers.size) {
            0 -> "no_direct_browser"
            1 -> "single_direct_browser"
            else -> "multiple_direct_browsers"
        }, if (helpers.size == 1) "PASS" else "FAIL", "count" to helpers.size.toLong())
        val helper = helpers.singleOrNull() ?: return null
        val browser = timedSteamCheck("browser_image") { helper.image() }
        recoveryTrace?.let { it.log.process(it.id, true, browser.pid, browser.start.toEpochMilli()) }
        if (!installedHelper(browser.file, image.file, registered).checkedBy("browser_installation", "helper_outside_cef")) return null
        // Require an initialized CEF process tree even with the main window hidden.
        // Renderer PIDs can change on navigation and are deliberately not pinned.
        val initialized = timedSteamCheck("cef_children") { helper.children().use { children ->
            children.anyMatch { child ->
                child.isAlive && child.info().command().orElse("").let { it.isNotEmpty() &&
                    runCatching { Path.of(it).toRealPath() == browser.file }.getOrDefault(false) }
            }
        } }
        if (!initialized.checkedBy("browser_ready", "no_browser_subprocess")) return null
        val activity = timedSteamCheck("activity_scan") { checkActivity(image.file, client) }
        recoveryTrace?.let { trace ->
            when (activity) {
                SteamActivity.IDLE -> trace.event("activity", "idle")
                SteamActivity.BUSY -> trace.event("activity", trace.refusal ?: "busy", "FAIL")
                SteamActivity.UNKNOWN -> trace.event("activity", trace.refusal ?: "unknown", "UNKNOWN")
            }
        }
        if (activity != SteamActivity.IDLE) return null
        SteamRecoveryTarget(image, browser, stamp).takeIf {
            client.isAlive.checkedBy("client_alive", "client_exited") &&
                helper.isAlive.checkedBy("helper_alive", "helper_exited") &&
                (loginStamp(image) == stamp).checkedBy("login_recheck", "login_state_changed")
        }
    }.onFailure { recoveryTrace?.event("target", "sample_exception", "UNKNOWN") }.getOrNull()

    override fun prepareMode(target: SteamRecoveryTarget) =
        PreparedSteamCheck.prepare(steamIdentityScript(target.client.file, target.helper, null))

    override fun prepareLaunch(target: SteamRecoveryTarget) =
        PreparedSteamCheck.prepare(steamSignatureScript(listOf(target.client.file)))

    override fun normalMode(target: SteamRecoveryTarget, prepared: PreparedSteamCheck?, allowed: () -> Boolean): Boolean {
        if (!timedSteamCheck("toolhelp_preflight") { expectedSteamProcesses(target.client.pid) }
                .checkedBy("sole_client", "snapshot_unconfirmed")) return false
        fun current() = allowed() && stillRunning(target.client) && stillRunning(target.helper)
        if (!current()) return false
        val evidence = verifySteamIdentityBatch(target.client.file, target.helper, null, prepared) ?: return false
        recoveryTrace?.event("normal_arguments", if (evidence.state == "confirmed") "debug_switch_present" else evidence.state,
            when (evidence.state) { "flag_missing" -> "PASS"; "confirmed" -> "FAIL"; else -> "UNKNOWN" },
            "durationMs" to evidence.durationMs)
        return evidence.state == "flag_missing" && current()
    }

    // -shutdown is global. Toolhelp also sees names for processes whose paths
    // ProcessHandle cannot read. An incomplete snapshot never authorizes a restart.
    private fun expectedSteamProcesses(expectedPid: Long?): Boolean {
        val kernel = Kernel32.INSTANCE
        val snapshot = kernel.CreateToolhelp32Snapshot(Tlhelp32.TH32CS_SNAPPROCESS, WinDef.DWORD(0))
        if (snapshot == WinBase.INVALID_HANDLE_VALUE) {
            recoveryTrace?.event("snapshot", "invalid_handle", "UNKNOWN")
            return false
        }
        try {
            val entry = Tlhelp32.PROCESSENTRY32()
            if (!kernel.Process32First(snapshot, entry).checkedBy("snapshot_first", "snapshot_empty")) return false
            var found = false
            do {
                when (com.sun.jna.Native.toString(entry.szExeFile).lowercase()) {
                    "steam.exe" -> {
                        if (found) {
                            recoveryTrace?.event("single_client", "multiple_clients", "FAIL")
                            return false
                        }
                        if (!(entry.th32ProcessID.toLong() == expectedPid).checkedBy("expected_process", "unexpected_client")) return false
                        found = true
                    }
                    "steamwebhelper.exe" -> if (expectedPid == null) {
                        recoveryTrace?.event("snapshot", "browser_still_running", "FAIL")
                        return false
                    }
                }
            } while (kernel.Process32Next(snapshot, entry))
            return (kernel.GetLastError() == WinError.ERROR_NO_MORE_FILES).checkedBy("snapshot_end", "incomplete_snapshot") &&
                (found == (expectedPid != null)).checkedBy("snapshot_match", "expected_client_missing")
        } finally { kernel.CloseHandle(snapshot) }
    }

    override fun stopForRecovery(target: SteamRecoveryTarget, allowed: () -> Boolean, sent: () -> Unit): String {
        val client = liveImage(target.client).also { (it != null).checkedBy("final_client", "client_identity_lost") }
            ?: return "launch_cancelled"
        val helper = liveImage(target.helper).also { (it != null).checkedBy("final_helper", "browser_identity_lost") }
            ?: return "launch_cancelled"
        if (!timedSteamCheck("toolhelp_shutdown") { expectedSteamProcesses(client.pid()) } ||
            !(loginStamp(target.client) == target.loginUpdatedAt).checkedBy("final_login", "login_state_changed") ||
            !helper.isAlive.checkedBy("final_helper_alive", "helper_exited") ||
            !client.isAlive.checkedBy("final_client_alive", "client_exited") || !allowed()) return "launch_cancelled"
        return stopForRestart(target.client.file, client, allowed, target.client.start, sent)
    }

    override fun startAfterRecovery(target: SteamRecoveryTarget, prepared: PreparedSteamCheck?, allowed: () -> Boolean): String {
        val path = target.client.file
        if (!timedSteamCheck("launch_registration") { path in registeredPaths() }
                .checkedBy("launch_installation", "registration_changed") ||
            !timedSteamCheck("launch_signature") { path in verifySignatures(listOf(path), prepared) })
            return "installation_unconfirmed"
        return start(path) { timedSteamCheck("toolhelp_launch") { expectedSteamProcesses(null) } && allowed() }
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

    private fun requestShutdown(executable: Path, allowed: () -> Boolean, clientStart: java.time.Instant? = null,
        client: ProcessHandle? = null, sent: () -> Unit = {},
        stopped: () -> Boolean): String {
        if (!allowed()) return "launch_cancelled"
        val shutdown = ProcessBuilder(executable.toString(), "-shutdown").directory(executable.parent.toFile())
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val started = System.nanoTime()
        val deadline = started + java.util.concurrent.TimeUnit.SECONDS.toNanos(25)
        recoveryTrace?.event("shutdown_command", "sent", "PASS", "timeoutMs" to 25_000L,
            "sinceClientStartMs" to (clientStart?.let { System.currentTimeMillis() - it.toEpochMilli() } ?: -1L))
        fun result(code: String): String {
            recoveryTrace?.event("shutdown_wait", code, if (code == "steam_stopped") "PASS" else "FAIL",
                "durationMs" to (System.nanoTime() - started) / 1_000_000)
            return code
        }
        if (allowed()) sent()
        val exit = runCatching { client?.onExit() }.getOrNull()
        val confirmed = { timedSteamCheck("shutdown_exit_scan", stopped) }
        return result(awaitSteamShutdown(allowed, deadline, shutdown::isAlive, shutdown::exitValue, confirmed) {
            when {
                shutdown.isAlive -> shutdown.waitFor(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                exit != null && !exit.isDone -> try {
                    exit.get(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                } catch (_: java.util.concurrent.TimeoutException) {
                    // Bound cancellation latency while waiting for the real process handle.
                } catch (_: java.util.concurrent.ExecutionException) {
                    // Fall back to the fresh stopped() check below.
                }
                else -> Thread.sleep(75)
            }
        })
    }

    private fun clientOrHelperRunning() = ProcessHandle.allProcesses().use { all ->
        all.anyMatch {
            val name = it.info().command().orElse("").substringAfterLast('\\')
            name.equals("steam.exe", true) || name.equals("steamwebhelper.exe", true)
        }
    }

    private fun helperRunning() = ProcessHandle.allProcesses().use { all ->
        all.anyMatch { it.info().command().orElse("").substringAfterLast('\\').equals("steamwebhelper.exe", true) }
    }

    private fun busy(executable: Path, client: ProcessHandle): Boolean =
        runCatching { checkActivity(executable, client) }.getOrDefault(SteamActivity.UNKNOWN) == SteamActivity.BUSY

    private fun checkActivity(executable: Path, client: ProcessHandle): SteamActivity {
        val safeChildren = setOf("steamwebhelper.exe","steamservice.exe","steamerrorreporter.exe","crashhandler.exe")
        val unexpected = timedSteamCheck("descendants") {
            client.descendants().use { children -> children.anyMatch { child ->
                val name = child.info().command().orElse("").substringAfterLast('\\').lowercase()
                (name !in safeChildren).also {
                    if (it) recoveryTrace?.event("child", if (name.isEmpty()) "unreadable_child" else "unexpected_child", "FAIL")
                }
            } }
        }
        if (unexpected) return SteamActivity.BUSY
        val appsKey = "Software\\Valve\\Steam\\Apps"
        val steamApps = executable.parent.resolve("steamapps")
        val update = executable.parent.resolve("steam.exe.new")
        if (!Files.notExists(update).checkedBy("client_update", "update_pending_or_unknown"))
            return SteamActivity.BUSY
        // Keep positive evidence of primary downloads even when the games key
        // or library list is unavailable (also used by confirmed manual stops).
        val primary = executable.parent
        val queues = timedSteamCheck("primary_queues") { steamLibraryActivity(primary, listOf(primary)) }
        if (queues != SteamActivity.IDLE) return queues
        val registry = WinReg.HKEY_CURRENT_USER
        if (!Advapi32Util.registryKeyExists(registry, appsKey).checkedBy("games_registry", "apps_key_missing"))
            return SteamActivity.UNKNOWN
        val gameRunning = timedSteamCheck("games_scan") {
            Advapi32Util.registryGetKeys(registry, appsKey).any { app ->
                val key = "$appsKey\\$app"
                Advapi32Util.registryValueExists(registry, key, "Running") &&
                    Advapi32Util.registryGetIntValue(registry, key, "Running") != 0
            }
        }
        (!gameRunning).checkedBy("games", "running_flag")
        if (gameRunning) return SteamActivity.BUSY
        val libraries = timedSteamCheck("library_scan") {
            Files.newInputStream(steamApps.resolve("libraryfolders.vdf")).use {
                it.readNBytes(262_145).takeIf { data -> (data.size <= 262_144).checkedBy("library_size", "too_large") }
            }?.let { librariesCache.roots(primary, it).also { roots ->
                (roots != null).checkedBy("library_format", "malformed_library_list")
            } }
        } ?: return SteamActivity.UNKNOWN
        if (libraries == listOf(primary)) return SteamActivity.IDLE
        return timedSteamCheck("library_activity") { steamLibraryActivity(primary, libraries) }
    }

    // One PowerShell startup, two distinct Authenticode results. No signature
    // evidence from a previous recovery or sample is reused for shutdown.
    internal fun signedPair(client: Path, helper: Path): Boolean {
        val verified = verifySignatures(listOf(client, helper))
        return signedSteamOwner(client, helper, verified::contains)
    }

    internal fun signedByValve(path: Path) = path in verifySignatures(listOf(path))

    private fun verifySignatures(files: List<Path>, prepared: PreparedSteamCheck? = null): Set<Path> {
        val (transport, output) = runSteamPowerShell(steamSignatureScript(files), prepared)
        val flags = output?.takeIf { it.length == files.size && it.all { c -> c == '0' || c == '1' } }
        return files.filterIndexed { index, path ->
            val verified = flags?.get(index) == '1'
            recoveryTrace?.event(if (path.fileName.toString().equals("steam.exe", true)) "client_signature" else "browser_signature",
                when {
                    verified -> "valve"
                    output == null -> transport.state
                    flags == null -> "invalid_response"
                    else -> "signer_unconfirmed"
                }, if (verified) "PASS" else if (flags == null) "UNKNOWN" else "FAIL", "batchMs" to transport.durationMs)
            verified
        }.toSet()
    }

    private fun start(path: Path, allowed: () -> Boolean): String {
        if (timedSteamCheck("launch_process_scan") { clientOrHelperRunning() }
                .also { (!it).checkedBy("before_launch", "client_or_helper_running") } || !allowed()) return "launch_cancelled"
        launched = ProcessBuilder(path.toString(), "-cef-enable-debugging").directory(path.parent.toFile()).start()
        recoveryTrace?.event("debug_command", "started")
        return "starting"
    }
}

internal fun awaitSteamShutdown(allowed: () -> Boolean, deadlineNs: Long, commandAlive: () -> Boolean,
    exitValue: () -> Int, stopped: () -> Boolean, clock: () -> Long = System::nanoTime, awaitChange: () -> Unit): String {
    while (clock() < deadlineNs) {
        if (!allowed()) return "launch_cancelled"
        if (!commandAlive()) {
            if (exitValue() != 0) return "shutdown_failed"
            if (stopped()) return "steam_stopped"
        }
        awaitChange()
    }
    return "shutdown_timeout"
}

internal fun steamSignatureScript(files: List<Path>, stopOnRejection: Boolean = false): String = files.joinToString("\n") { path ->
    val encoded = java.util.Base64.getEncoder().encodeToString(path.toString().toByteArray(Charsets.UTF_8))
    val dollar = '$'
    """
        ${dollar}ErrorActionPreference = 'Stop'
        ${dollar}s = ${dollar}null
        ${dollar}file = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('$encoded'))
        ${dollar}s = Get-AuthenticodeSignature -LiteralPath ${dollar}file -ErrorAction Stop
        if (${dollar}s.Status -eq 'Valid' -and ${dollar}s.SignerCertificate.Subject -match '(?:^|, *)O=Valve Corp(?:oration|\.)?(?:,|$)') {
            [Console]::Write('1')
        } else { [Console]::Write('0')${if (stopOnRejection) "; exit 0" else ""} }
    """.trimIndent()
}
