package com.maxim.currency.desktop.steam

import com.maxim.currency.desktop.boundedBody
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.WebSocket
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal data class SteamTarget(val url: URI, val socket: URI, val pid: Long?)
internal data class SteamProbe(val state: String, val target: SteamTarget? = null, val detail: String = "",
    val pages: List<SteamTarget> = listOfNotNull(target), val debugClient: ProcessImage? = null,
    val debugHelper: ProcessImage? = null)
internal data class SteamListenerCheck(val state: String, val detail: String = "",
    val host: String? = null, val pid: Long? = null, val session: SteamDebugSession? = null)
internal data class SteamOwnerSnapshot(val executable: String?, val commandLine: String?,
    val ancestors: List<String?>, val arguments: List<String>? = null)

private val unsafeEscape = Regex("%(?:2[eEfF]|5[cC]|25|0[0-9a-fA-F])")

internal fun publicSteamApp(url: String): Boolean = runCatching {
    val uri = URI.create(url)
    uri.scheme == "https" && uri.host == "store.steampowered.com" && uri.userInfo == null &&
        uri.port == -1 && !unsafeEscape.containsMatchIn(uri.rawPath) &&
        Regex("""(?:/|/(?:app|sub|bundle|dlc)/[1-9]\d*(?:/[\w%-]+)?/?|/wishlist(?:/(?:id/[A-Za-z0-9_-]+|profiles/[0-9]+))?/?|/(?:search|specials|explore|recommended|charts|genre|category|tags|sale)(?:/[\w%-]+){0,3}/?)""").matches(uri.rawPath)
}.getOrDefault(false)

/** Fail closed for external addresses, unknown PIDs and unexpected listener combinations. */
internal fun scanListeners(netstat: String, port: Int): SteamListenerCheck {
    val rows = netstat.lineSequence().mapNotNull { line ->
        val parts = line.trim().split(Regex("\\s+"))
        if (parts.size < 5 || !parts[0].equals("TCP", true) ||
            parts[1].substringAfterLast(':').toIntOrNull() != port ||
            parts[2] !in setOf("0.0.0.0:0", "[::]:0")) null
        else parts[1].substringBeforeLast(':').removeSurrounding("[", "]") to parts[4].toLongOrNull()
    }.toList()
    val summary = "port=$port;listeners=${rows.size};ipv4=${rows.count { it.first == "127.0.0.1" }};" +
        "ipv6=${rows.count { it.first == "::1" }}"
    if (rows.isEmpty()) return SteamListenerCheck("debug_port_missing", summary)
    if (rows.any { it.first !in setOf("127.0.0.1", "::1") })
        return SteamListenerCheck("port_external_address", summary)
    if (rows.any { (it.second ?: 0) <= 0 }) return SteamListenerCheck("process_info_unavailable", summary)
    if (rows.map { it.second }.distinct().size != 1 || rows.size > 2 ||
        rows.map { it.first }.distinct().size != rows.size)
        return SteamListenerCheck("port_multiple_listeners", summary)
    val host = if (rows.any { it.first == "127.0.0.1" }) "127.0.0.1" else "::1"
    return SteamListenerCheck("connected", "$summary;bind=${if (host == "::1") "ipv6" else "ipv4"}_loopback;pid=${rows[0].second}",
        host, rows[0].second)
}

internal fun listeningPid(netstat: String, port: Int): Long? =
    scanListeners(netstat, port).takeIf { it.state == "connected" }?.pid

internal fun verifySteamOwner(owner: SteamOwnerSnapshot, port: Int): String? {
    val identity = verifySteamIdentity(owner)
    if (identity != null) return identity
    val command = owner.commandLine
    if (command != null) return if (debugPortInCommand(command, port)) null else "debug_flag_unconfirmed"
    val arguments = owner.arguments
    return if (arguments != null && arguments.any { it.equals("--remote-debugging-port=$port", true) })
        null else "debug_flag_unconfirmed"
}

internal fun verifySteamIdentity(owner: SteamOwnerSnapshot): String? {
    val executable = owner.executable ?: return "process_info_unavailable"
    if (!fileNameIs(executable, "steamwebhelper.exe")) return "port_other_process"
    val steamPath = owner.ancestors.firstOrNull { it != null && fileNameIs(it, "steam.exe") }
        ?: return "steam_parent_unconfirmed"
    return runCatching {
        val steamRoot = Path.of(steamPath).parent ?: return@runCatching "steam_parent_unconfirmed"
        if (Path.of(executable).normalize().startsWith(steamRoot.normalize())) null else "owner_not_steam"
    }.getOrDefault("owner_not_steam")
}

// Consume whole preceding Windows arguments so a flag inside another quoted value
// cannot be mistaken for a separate switch. Both Java and .NET use this pattern.
internal fun debugPortPattern(port: Int): String {
    val backslash = """\\[\\"]|\\(?![\\"])"""
    val quotedPart = """"(?:(?>[^"\\]+)|$backslash)*""""
    val argument = """(?>(?:(?>[^ \t"\\]+)|$backslash|$quotedPart)+)"""
    val flag = "--remote-debugging-port=$port"
    return """(?i)\A[ \t]*(?:$argument[ \t]+)*(?:$flag|"$flag")(?=[ \t]|\z)"""
}

internal fun debugPortInCommand(command: String, port: Int): Boolean =
    Regex(debugPortPattern(port)).containsMatchIn(command)

internal fun resolveDebugFlag(jvmFlag: Boolean?, cim: CimFlagResult?): String? = when {
    jvmFlag == true || cim?.state == "confirmed" -> null
    cim?.state in setOf("pid_mismatch", "name_mismatch", "path_mismatch") -> "owner_not_steam"
    cim != null && cim.state !in setOf("flag_missing", "command_unavailable") -> "process_info_unavailable"
    else -> "debug_flag_unconfirmed"
}

private fun fileNameIs(path: String, expected: String): Boolean = runCatching {
    Path.of(path).fileName?.toString()?.equals(expected, true) == true
}.getOrDefault(false)

internal interface StoreConnection {
    fun listenerHint(): Set<ListenerHint>? = null
    fun probe(): SteamProbe
    fun debugListener(): SteamListenerCheck = SteamListenerCheck("debug_port_missing")
    fun disconnect() {}
    fun evaluate(target: SteamTarget, action: String, arguments: List<String> = emptyList()): JsonObject
}

internal class SteamCdp(private val port: Int = 8080,
    private val listenerCheck: () -> SteamListenerCheck = { steamListenerCheck(port) }) : StoreConnection {
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
        .proxy(HttpClient.Builder.NO_PROXY).followRedirects(HttpClient.Redirect.NEVER).build()
    private val dom = requireNotNull(javaClass.getResourceAsStream("/steam-price-dom.js"))
        .bufferedReader().use { it.readText() }

    private data class SocketOwner(val endpoint: URI, val pid: Long?)
    private fun SteamTarget.owner() = SocketOwner(socket,pid)
    private val connections = java.util.concurrent.ConcurrentHashMap<SocketOwner, PageSocket>()

    override fun listenerHint() = steamListenerHint(port)

    override fun disconnect() {
        connections.forEach { (key, page) ->
            if (connections.remove(key, page)) {
                page.answer?.completeExceptionally(IllegalStateException("page_socket_closed"))
                page.socket.abort()
            }
        }
    }

    override fun debugListener(): SteamListenerCheck {
        val trace = recoveryTrace ?: return listenerCheck()
        val started = System.nanoTime()
        val listener = listenerCheck()
        val step = listener.detail.substringAfter("step=", "").substringBefore(';')
        val reason = when (step) {
            "netstat_missing","netstat_start","netstat_wait","netstat","netstat_read","netstat_output_limit","netstat_empty",
            "steam_search","owner_pid","owner_info","parent_info" -> step
            else -> safeSteamState(listener.state)
        }
        trace.event("port_check", reason, if (listener.state == "connected") "PASS" else "FAIL",
            "durationMs" to (System.nanoTime() - started) / 1_000_000, "port" to port.toLong())
        return listener
    }

    override fun probe(): SteamProbe {
        val listener = debugListener()
        val result = verifiedProbe(listener).copy(debugClient = listener.session?.client, debugHelper = listener.session?.helper)
        val currentOwners = result.pages.map { it.owner() }.toSet()
        connections.keys.forEach { if (it !in currentOwners) connections.remove(it)?.socket?.abort() }
        return result
    }

    private fun verifiedProbe(listener: SteamListenerCheck): SteamProbe {
        if (listener.state != "connected") return SteamProbe(listener.state, detail = listener.detail)
        val host = listener.host ?: return SteamProbe("process_info_unavailable", detail = listener.detail)
        if (listener.pid == null || listener.pid <= 0 || host !in setOf("::1", "127.0.0.1"))
            return SteamProbe("security_rejected", detail = "invalid_listener")
        val endpointHost = if (host == "::1") "[::1]" else host
        return runCatching {
            val request = HttpRequest.newBuilder(URI.create("http://$endpointHost:$port/json/list"))
                .timeout(Duration.ofSeconds(3)).GET().build()
            val response = timedSteamCheck("cdp_http") {
                val pending = client.sendAsync(request, boundedBody(65_536))
                try { pending.get(3, TimeUnit.SECONDS) } finally { pending.cancel(true) }
            }
            if (response.statusCode() != 200) return SteamProbe("cdp_unavailable",
                detail = "httpStatus=${response.statusCode()};${listener.detail}")
            val bytes = response.body()
            if (!debugListener().let { it.state == "connected" && it.pid == listener.pid && it.host == host &&
                    it.session == listener.session }
                    .checkedBy("cdp_recheck", "listener_changed"))
                return SteamProbe("security_rejected", detail = "listener_changed")
            val targets = runCatching { JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonArray }
                .getOrElse { return SteamProbe("cdp_incompatible_response", detail = "invalid_target_list") }
            val pages = mutableListOf<SteamTarget>()
            var invalidPublicSocket = false
            for (item in targets) {
                val target = item.asJsonObject
                if (target.get("type")?.asString != "page") continue
                val url = target.get("url")?.asString ?: continue
                if (!publicSteamApp(url)) continue
                val socket = checkedSocket(target.get("webSocketDebuggerUrl")?.asString ?: continue, port, host)
                if (socket == null) { invalidPublicSocket = true; continue }
                val rawPath = URI.create(url).rawPath
                val pathOnly = if (rawPath.startsWith("/wishlist")) "/wishlist/" else rawPath
                pages += SteamTarget(URI.create("https://store.steampowered.com" + pathOnly), socket, listener.pid)
            }
            recoveryTrace?.event("page_filter", if (invalidPublicSocket) "invalid_page_socket" else "public_store_only",
                if (invalidPublicSocket) "FAIL" else "PASS", "totalTargets" to targets.size().toLong(),
                "accepted" to pages.size.toLong())
            if (pages.isNotEmpty()) SteamProbe("connected", pages.first(), listener.detail, pages.distinctBy { it.socket }.take(8))
            else if (invalidPublicSocket) SteamProbe("cdp_incompatible_response", detail = "invalid_page_socket")
            else SteamProbe("no_public_app", detail = "${listener.detail};targets=${targets.size()}")
        }.getOrElse {
            val state = if (it is IllegalStateException || it is ClassCastException ||
                it is com.google.gson.JsonParseException) "cdp_incompatible_response" else "cdp_unavailable"
            SteamProbe(state, detail = "error=${it.javaClass.simpleName};${listener.detail}")
        }
    }

    override fun evaluate(target: SteamTarget, action: String, arguments: List<String>): JsonObject {
        require(action in setOf("inspect", "insert", "remove", "tracePrices"))
        require(publicSteamApp(target.url.toString()))
        val owner = target.owner()
        val connection = connections.getOrPut(owner) { openPage(target) }
        val encoded = arguments.joinToString(",") { com.google.gson.JsonPrimitive(it).toString() }
        val path = com.google.gson.JsonPrimitive(target.url.rawPath)
        val routeCheck = if (target.url.rawPath == "/wishlist/")
            """/^\/wishlist(?:\/(?:id\/[A-Za-z0-9_-]+|profiles\/[0-9]+))?\/?$/.test(location.pathname)"""
        else "location.pathname === $path"
        val expression = "window === window.top && location.origin === 'https://store.steampowered.com' && ($routeCheck) ? ($dom).$action($encoded) : ({state:'page_changed'})"
        val command = JsonObject().apply {
            addProperty("id", ++connection.requestId)
            addProperty("method", "Runtime.evaluate")
            add("params", JsonObject().apply {
                addProperty("expression", expression)
                addProperty("returnByValue", true)
                addProperty("silent", true)
                addProperty("awaitPromise", true)
                addProperty("includeCommandLineAPI", false)
            })
        }
        val answer = CompletableFuture<JsonObject>()
        connection.answer = answer
        try {
            connection.socket.sendText(command.toString(), true).get(2, TimeUnit.SECONDS)
            val reply = answer.get(4, TimeUnit.SECONDS)
            val protocolError = reply.getAsJsonObject("error")
            if (protocolError != null && isNavigationContextError(protocolError))
                return JsonObject().apply { addProperty("state","page_changed") }
            if (protocolError != null || reply.getAsJsonObject("result")?.has("exceptionDetails") == true)
                error("cdp_evaluation_failed")
            return reply.getAsJsonObject("result")?.getAsJsonObject("result")
                ?.getAsJsonObject("value") ?: error("cdp_invalid_response")
        } catch (failure: Exception) {
            connections.remove(owner, connection)
            connection.socket.abort()
            throw failure
        } finally { connection.answer = null }
    }

    private fun openPage(target: SteamTarget): PageSocket {
        fun verify() {
            val owner = debugListener()
            val host = owner.host ?: error("listener_changed")
            if (!(owner.state == "connected" && owner.pid == target.pid &&
                checkedSocket(target.socket.toString(), port, host) == target.socket)
                    .checkedBy("socket_owner", "listener_changed")) error("listener_changed")
        }
        verify()
        val page = PageSocket()
        page.socket = client.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(2))
            .buildAsync(target.socket, page).get(3, TimeUnit.SECONDS)
        try { verify() } catch (failure: Exception) {
            page.socket.abort()
            throw failure
        }
        return page
    }

    private class PageSocket : WebSocket.Listener {
        lateinit var socket: WebSocket
        @Volatile var answer: CompletableFuture<JsonObject>? = null
        @Volatile var requestId = 0
        private val fragments = StringBuilder()

        override fun onOpen(webSocket: WebSocket) { webSocket.request(1) }
        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean):
            java.util.concurrent.CompletionStage<*> {
            if (data.length > 65_536 - fragments.length) {
                answer?.completeExceptionally(IllegalStateException("response_too_large"))
                webSocket.abort()
                return CompletableFuture.completedFuture(null)
            }
            fragments.append(data)
            if (last) {
                runCatching { JsonParser.parseString(fragments.toString()).asJsonObject }
                    .onSuccess { if (it.get("id")?.asInt == requestId) answer?.complete(it) }
                fragments.setLength(0)
            }
            webSocket.request(1)
            return CompletableFuture.completedFuture(null)
        }
        override fun onError(webSocket: WebSocket, error: Throwable) {
            answer?.completeExceptionally(error)
        }
        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String):
            java.util.concurrent.CompletionStage<*> {
            answer?.completeExceptionally(IllegalStateException("page_socket_closed"))
            return CompletableFuture.completedFuture(null)
        }
    }
}

internal fun isNavigationContextError(error: JsonObject): Boolean {
    if (error.get("code")?.asInt != -32000) return false
    val message = error.get("message")?.asString.orEmpty()
    return message.startsWith("Execution context was destroyed") ||
        message.startsWith("Cannot find context with specified id") ||
        message.startsWith("Cannot find default execution context") ||
        message.startsWith("Inspected target navigated or closed")
}

internal fun checkedSocket(raw: String, port: Int, host: String = "127.0.0.1"): URI? = runCatching {
    val uri = URI.create(raw)
    if (host !in setOf("127.0.0.1", "::1") || uri.scheme != "ws" || uri.port != port || uri.userInfo != null ||
        uri.host?.removeSurrounding("[", "]")?.lowercase() !in setOf("localhost", "127.0.0.1", "::1") ||
        uri.rawQuery != null || uri.rawFragment != null ||
        !uri.rawPath.matches(Regex("/devtools/page/[A-Za-z0-9-]+"))) return null
    URI("ws", null, host, port, uri.path, null, null)
}.getOrNull()

// Cache positive signatures only while both verified process instances are unchanged.
internal data class ProcessImage(val pid: Long, val start: java.time.Instant, val file: Path)
internal data class SteamDebugSession(val client: ProcessImage, val helper: ProcessImage)
internal data class SteamOwnerStamp(val session: SteamDebugSession, val files: List<FileStamp>)
internal data class FileStamp(val created: java.nio.file.attribute.FileTime, val modified: java.nio.file.attribute.FileTime,
    val size: Long, val key: Any?)

internal fun steamOwnerStamp(session: SteamDebugSession): SteamOwnerStamp? = runCatching {
    SteamOwnerStamp(session, listOf(session.client.file, session.helper.file).map { file ->
        val attrs = java.nio.file.Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes::class.java,
            java.nio.file.LinkOption.NOFOLLOW_LINKS)
        if (!attrs.isRegularFile) return null
        FileStamp(attrs.creationTime(), attrs.lastModifiedTime(), attrs.size(), attrs.fileKey())
    })
}.getOrNull()

@Volatile private var signedOwner: SteamOwnerStamp? = null
private data class OwnerCheck(val session: SteamDebugSession, val arguments: CimFlagResult?)

internal fun signedSteamOwner(client: Path, helper: Path, signedByValve: (Path) -> Boolean): Boolean =
    signedByValve(client) && signedByValve(helper)

internal fun installedHelper(helper: Path, parent: Path, registered: List<Path>): Boolean =
    parent in registered && helper.fileName.toString().equals("steamwebhelper.exe", true) &&
        helper.startsWith(parent.resolveSibling("bin").resolve("cef"))

private fun registeredOwnerCheck(snapshot: SteamOwnerSnapshot, owner: ProcessHandle, cimPort: Int?): OwnerCheck? = runCatching {
    val parent = generateSequence(owner.parent().orElse(null)) { it.parent().orElse(null) }.take(8)
        .firstOrNull { fileNameIs(it.info().command().orElse(""), "steam.exe") }
        ?: return null
    val info = parent.info()
    val path = Path.of(info.command().orElseThrow()).toRealPath()
    val helper = Path.of(requireNotNull(snapshot.executable)).toRealPath()
    if (!installedHelper(helper, path, SteamInstallation.registeredPaths())
            .checkedBy("owner_installation", "unregistered_client_or_helper")) return null
    val images = SteamDebugSession(ProcessImage(parent.pid(), info.startInstant().orElseThrow(), path),
        ProcessImage(owner.pid(), owner.info().startInstant().orElseThrow(), helper))
    val stamp = steamOwnerStamp(images) ?: return null
    val previous = signedOwner
    var arguments: CimFlagResult? = null
    if (previous != stamp) {
        recoveryTrace?.event("signature_cache", when {
            previous == null -> "empty"
            previous.session != images -> "process_changed"
            else -> "file_changed"
        }, "SKIPPED")
        if (cimPort != null) {
            arguments = verifySteamIdentityBatch(path, images.helper, cimPort) ?: return null
        } else if (!SteamInstallation.signedPair(path, helper)) return null
        if (steamOwnerStamp(images) != stamp) return null
        signedOwner = stamp
    } else recoveryTrace?.event("owner_signatures", "verified_cache")
    OwnerCheck(images, arguments).takeIf { parent.isAlive.checkedBy("owner_parent", "client_exited") &&
        owner.isAlive.checkedBy("owner_helper", "helper_exited") }
}.onFailure { recoveryTrace?.event("owner_identity", "image_unavailable", "UNKNOWN") }.getOrNull()

/** Drain output while netstat runs: waiting before reading can fill its pipe and hit the timeout. */
private fun steamListenerCheck(port: Int): SteamListenerCheck {
    val started = System.nanoTime()
    fun elapsed() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
    val netstat = Path.of(System.getenv("WINDIR") ?: "C:\\Windows", "System32", "netstat.exe")
    if (!Files.isRegularFile(netstat)) return SteamListenerCheck("diagnostic_command_failed", "step=netstat_missing")
    val process = try {
        ProcessBuilder(netstat.toString(), "-ano").redirectErrorStream(true).start()
    } catch (failure: Exception) {
        return SteamListenerCheck("diagnostic_command_failed", "step=netstat_start;error=${failure.javaClass.simpleName}")
    }
    val matches = StringBuilder()
    val sawTcp = AtomicBoolean(false)
    val overflow = AtomicBoolean(false)
    val readError = AtomicReference<String?>(null)
    val reader = Thread({
        try {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (!sawTcp.get() && line.trimStart().startsWith("TCP ", true)) sawTcp.set(true)
                    if (line.contains(":$port")) {
                        if (matches.length < 100_000) matches.appendLine(line) else overflow.set(true)
                    }
                }
            }
        } catch (failure: Exception) { readError.set(failure.javaClass.simpleName) }
    }, "Konlyut netstat reader").apply { isDaemon = true; start() }
    val finished = try { process.waitFor(8, TimeUnit.SECONDS) } catch (failure: Exception) {
        process.destroyForcibly()
        return SteamListenerCheck("diagnostic_command_failed",
            "step=netstat_wait;error=${failure.javaClass.simpleName};durationMs=${elapsed()}")
    }
    if (!finished) {
        process.destroyForcibly()
        reader.join(1_000)
        return SteamListenerCheck("diagnostic_timeout", "step=netstat;durationMs=${elapsed()}")
    }
    reader.join(1_000)
    if (reader.isAlive) return SteamListenerCheck("diagnostic_timeout", "step=netstat_read;durationMs=${elapsed()}")
    if (process.exitValue() != 0 || readError.get() != null)
        return SteamListenerCheck("diagnostic_command_failed",
            "step=netstat_read;exit=${process.exitValue()};error=${readError.get() ?: "none"};durationMs=${elapsed()}")
    if (overflow.get()) return SteamListenerCheck("diagnostic_command_failed",
        "step=netstat_output_limit;durationMs=${elapsed()}")
    if (!sawTcp.get()) return SteamListenerCheck("diagnostic_command_failed", "step=netstat_empty")
    val scanned = scanListeners(matches.toString(), port)
    recoveryTrace?.event("netstat", safeSteamState(scanned.state), if (scanned.state == "connected") "PASS" else "FAIL",
        "durationMs" to elapsed(), "pid" to (scanned.pid ?: -1L))
    val detail = "${scanned.detail};netstatMs=${elapsed()}"
    if (scanned.state != "connected") {
        if (scanned.state != "debug_port_missing") return scanned.copy(detail = detail)
        val running = try {
            timedSteamCheck("missing_port_process_scan") { ProcessHandle.allProcesses().use { all ->
                all.anyMatch { fileNameIs(it.info().command().orElse(""), "steam.exe") }
            } }
        } catch (failure: Exception) {
            return SteamListenerCheck("process_info_unavailable", "$detail;step=steam_search;error=${failure.javaClass.simpleName}")
        }
        return SteamListenerCheck(if (running) "debug_port_missing" else "steam_not_running", detail)
    }
    val ownerStarted = System.nanoTime()
    val owner = runCatching { ProcessHandle.of(scanned.pid!!).orElse(null) }.getOrNull()
        ?: return SteamListenerCheck("process_info_unavailable", "$detail;step=owner_pid")
    val info = try { owner.info() } catch (failure: Exception) {
        return SteamListenerCheck("process_info_unavailable", "$detail;step=owner_info;error=${failure.javaClass.simpleName}")
    }
    val ancestors = try {
        generateSequence(owner.parent().orElse(null)) { it.parent().orElse(null) }
            .take(8).map { it.info().command().orElse(null) }.toList()
    } catch (failure: Exception) {
        return SteamListenerCheck("process_info_unavailable", "$detail;step=parent_info;error=${failure.javaClass.simpleName}")
    }
    val snapshot = SteamOwnerSnapshot(runCatching { info.command().orElse(null) }.getOrNull(),
        runCatching { info.commandLine().orElse(null)?.takeIf(String::isNotBlank) }.getOrNull(),
        ancestors, runCatching { info.arguments().orElse(null)?.toList()?.takeIf { it.isNotEmpty() } }.getOrNull())
    val basicIdentity = verifySteamIdentity(snapshot)
    recoveryTrace?.event("process_ancestry", basicIdentity ?: "verified", if (basicIdentity == null) "PASS" else "FAIL")
    val jvmFlag = when {
        snapshot.commandLine != null -> debugPortInCommand(snapshot.commandLine, port)
        snapshot.arguments != null -> snapshot.arguments.any { it.equals("--remote-debugging-port=$port", true) }
        else -> null
    }
    val check = if (basicIdentity == null) timedSteamCheck("registered_owner") {
        registeredOwnerCheck(snapshot, owner, port.takeIf { jvmFlag == null })
    } else null
    val session = check?.session
    if (session != null) recoveryTrace?.let {
        it.log.process(it.id, false, session.client.pid, session.client.start.toEpochMilli())
        it.log.process(it.id, true, session.helper.pid, session.helper.start.toEpochMilli())
    }
    val identityReason = basicIdentity ?: if (session == null) "owner_not_steam" else null
    // Arguments from the current signed batch only. The post-HTTP check always
    // obtains its own listener snapshot and command evidence.
    val cim = if (identityReason == null && jvmFlag == null) check?.arguments ?:
        timedSteamCheck("cim_query") { checkSteamCimArguments(scanned.pid!!, port, snapshot.executable!!) } else null
    val reason = identityReason ?: resolveDebugFlag(jvmFlag, cim)
    recoveryTrace?.event("debug_arguments", cim?.state ?: when (jvmFlag) {
        true -> "jvm_confirmed"
        false -> "jvm_flag_missing"
        null -> "identity_unconfirmed"
    }, if (identityReason != null) "SKIPPED" else if (reason == null) "PASS" else "FAIL",
        "durationMs" to (cim?.durationMs ?: 0L))
    val processMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - ownerStarted)
    val argumentDetail = "argumentSource=${when {
        jvmFlag != null -> if (snapshot.commandLine != null) "jvm_command" else "jvm_arguments"
        cim != null -> "cim"
        else -> "none"
    }};jvmCommandKnown=${snapshot.commandLine != null};jvmArgumentsKnown=${snapshot.arguments != null};" +
        "jvmFlag=${jvmFlag ?: "unknown"};cimState=${cim?.state ?: "not_used"};" +
        "cimFlag=${cim?.flagPresent ?: "unknown"};cimMs=${cim?.durationMs ?: 0};" +
        "cimExit=${cim?.exitCode ?: "unknown"};cimStdoutBytes=${cim?.stdoutBytes ?: 0};" +
        "cimStderrBytes=${cim?.stderrBytes ?: 0}"
    return if (reason == null) scanned.copy(session = session, detail = "$detail;owner=verified;ancestors=${ancestors.size};" +
        "$argumentDetail;processMs=$processMs")
    else SteamListenerCheck(reason, "$detail;ownerPathKnown=${snapshot.executable != null};" +
        "ancestors=${ancestors.size};$argumentDetail;processMs=$processMs")
}
