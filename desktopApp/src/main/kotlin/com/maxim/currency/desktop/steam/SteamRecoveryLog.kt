package com.maxim.currency.desktop.steam

import com.google.gson.JsonObject
import com.maxim.currency.data.RateSnapshot
import java.awt.EventQueue
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import java.time.Instant
import java.time.format.DateTimeFormatterBuilder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** Diagnostic build only. Producers supply fixed codes and numeric observations,
 * never exception messages, command lines, probe details, paths or DOM text. */
internal class SteamRecoveryLog(val directory: Path, private val maxBytes: Long = 8L * 1024 * 1024) : AutoCloseable {
    private data class Entry(val time: Long, val cycle: Long, val state: String, val category: String,
        val reason: String, val result: String, val metrics: Array<out Pair<String, Long>>)

    private val session = System.currentTimeMillis()
    private val queue = ArrayBlockingQueue<Entry>(2048)
    private val dropped = AtomicLong()
    private val file = directory.resolve("steam-recovery.log")
    @Volatile private var closed = false
    @Volatile private var state = "idle"
    private val writer = thread(name = "Konlyut Steam diagnostics", isDaemon = true) { writeLoop() }
    @Volatile private var sequence = 0L
    private var lastCycle: Long? = null
    private var lastProbe: Long? = null
    private var lastPort: String? = null
    private var lastClient: Pair<Long, Long>? = null
    private var firstLogin: ProcessImage? = null
    private var lastHelper: Pair<Long, Long>? = null
    private var lastPresence: Boolean? = null
    private val categories = mutableMapOf<Int, String>()

    // Same four keys used by LaunchedEffect. Only the cause code goes into the file.
    private var lastOptions: SteamPreferences? = null
    private var lastRates: RateSnapshot? = null
    private var lastHidden = false
    private var lastPaused = false

    fun schedulerWake(options: SteamPreferences, rates: RateSnapshot?, hidden: Boolean, paused: Boolean): String {
        val cause = when {
            lastOptions == null -> "startup"
            lastPaused != paused -> if (paused) "paused" else "resumed"
            lastOptions != options -> "preferences"
            lastRates != rates -> "rates"
            lastHidden != hidden -> "visibility"
            else -> "effect_restart"
        }
        lastOptions = options
        lastRates = rates
        lastHidden = hidden
        lastPaused = paused
        record(0, "page_scheduler", cause)
        return cause
    }

    fun record(cycle: Long, category: String, reason: String, result: String = "PASS",
        vararg metrics: Pair<String, Long>) {
        if (!closed && !queue.offer(Entry(System.currentTimeMillis(), cycle, state, category, reason, result, metrics)))
            dropped.incrementAndGet()
    }

    fun transition(cycle: Long, next: String) {
        if (state == next) return
        val previous = state
        state = next
        record(cycle, "transition", "from_$previous")
    }

    // Called with SteamExperiment's existing monitor held. Never propagate the
    // thread-local scope across a suspension or leave it on a pooled IO thread.
    fun begin(trigger: String, requested: Long, delayMs: Long, dispatchMs: Long): RecoveryTrace {
        val now = System.nanoTime()
        val trace = RecoveryTrace(this, ++sequence, now)
        val source = when (trigger) {
            "startup","timer","paused","resumed","preferences","rates","visibility","effect_restart",
            "direct","disable_cleanup","after_launch","page_error","navigation","active_process_change" -> trigger
            else -> "unknown"
        }
        trace.event("cycle_start", source, "PASS", "intervalMs" to interval(lastCycle, now),
            "waitForLockMs" to interval(requested, now), "plannedDelayMs" to delayMs, "dispatchMs" to dispatchMs)
        lastCycle = now
        return trace
    }

    fun discovery(cycle: Long) {
        val now = System.nanoTime()
        record(cycle, "probe_start", "fresh", "PASS", "intervalMs" to interval(lastProbe, now))
        lastProbe = now
    }

    fun schedulerWait(reason: String, delayMs: Long) =
        record(sequence, "scheduler_wait", reason, "PASS", "plannedDelayMs" to delayMs)

    fun <T> auxiliary(operation: String, block: () -> T): T {
        val started = System.nanoTime()
        record(0, operation, "begin")
        try { return block() }
        finally { record(0, operation, "finished", "PASS", "durationMs" to interval(started, System.nanoTime())) }
    }

    fun presence(cycle: Long, live: Boolean) {
        val reason = when {
            lastPresence == true && !live -> "disappeared"
            lastPresence != true && live -> "detected"
            live -> "running"
            else -> "absent"
        }
        lastPresence = live
        record(cycle, "steam", reason)
        if (!live) {
            firstLogin = null
            if (lastPort != null && lastPort != "steam_not_running") record(cycle, "connection_change", "steam_not_running")
            lastPort = "steam_not_running"
            categories.clear()
        }
    }

    fun loginReady(cycle: Long, client: ProcessImage) {
        if (client == firstLogin) return
        firstLogin = client
        record(cycle, "login_ready", "first_positive", "PASS", "sinceClientStartMs" to processAgeMs(client))
    }

    fun process(cycle: Long, browser: Boolean, pid: Long, start: Long) {
        val last = if (browser) lastHelper else lastClient
        val current = pid to start
        if (last == current) return
        if (browser) lastHelper = current else lastClient = current
        record(cycle, if (browser) "browser" else "client", when {
            last == null -> "observed"
            last.first != pid -> "pid_changed"
            else -> "start_changed"
        }, "PASS", "pid" to pid, "startMs" to start,
            "ageMs" to if (start > 0) System.currentTimeMillis() - start else -1L)
    }

    fun probe(cycle: Long, probe: SteamProbe, duration: Long) {
        val code = safeSteamState(probe.state)
        if (lastPort != code) record(cycle, "connection_change", code)
        lastPort = code
        val available = code == "connected" || code == "no_public_app"
        record(cycle, "probe_end", code, if (available) "PASS" else "FAIL",
            "durationMs" to duration, "allowedPages" to probe.pages.size.toLong())
        categories.keys.removeIf { it >= probe.pages.size }
        probe.debugClient?.let { process(cycle, false, it.pid, it.start.toEpochMilli()) }
        probe.target?.pid?.let { record(cycle, "page_owner", "verified", "PASS", "pid" to it) }
        // Only a fixed store section. Never retain a slug, query, product or profile identifier.
        probe.pages.forEachIndexed { index, page ->
            val section = when (val part = page.url.rawPath?.split('/', limit = 3)?.getOrNull(1)) {
                "" -> "home"
                "app","sub","bundle","dlc","wishlist","search","specials","explore","recommended",
                "charts","genre","category","tags","sale" -> part
                else -> "unknown"
            }
            if (categories.put(index, section) != section)
                record(cycle, "page_category", section, "PASS", "index" to index.toLong())
        }
    }

    private fun writeLoop() {
        val format = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
        var output: java.io.BufferedOutputStream? = null
        var size = 0L
        fun archive(n: Int) = file.resolveSibling("steam-recovery.log.$n")
        try {
            while (!closed || queue.isNotEmpty()) {
                val first = queue.poll(150, TimeUnit.MILLISECONDS) ?: continue
                val batch = ArrayList<Entry>(64)
                batch.add(first)
                queue.drainTo(batch, 63)
                try {
                    for (entry in batch) {
                        val line = JsonObject().apply {
                            addProperty("time", format.format(Instant.ofEpochMilli(entry.time)))
                            addProperty("level", if (entry.result in setOf("FAIL","UNKNOWN")) "WARN" else "INFO")
                            addProperty("session", session)
                            addProperty("cycle", entry.cycle)
                            addProperty("category", entry.category)
                            addProperty("state", entry.state)
                            addProperty("result", entry.result)
                            addProperty("reason", entry.reason)
                            entry.metrics.forEach { (key, value) -> addProperty(key, value) }
                            dropped.getAndSet(0).takeIf { it > 0 }?.let { addProperty("lostEntries", it) }
                        }.toString().plus("\n").toByteArray(Charsets.UTF_8)
                        if (output == null) size = if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) Files.size(file) else 0
                        if (size + line.size > maxBytes) {
                            output?.close()
                            output = null
                            for (i in 3 downTo 1) {
                                val src = if (i == 1) file else archive(i - 1)
                                if (Files.isRegularFile(src, LinkOption.NOFOLLOW_LINKS))
                                    Files.move(src, archive(i), REPLACE_EXISTING)
                            }
                            size = 0
                        }
                        if (output == null) output = Files.newOutputStream(file, CREATE, APPEND, LinkOption.NOFOLLOW_LINKS).buffered()
                        output.write(line)
                        size += line.size
                    }
                    output?.flush()
                } catch (_: Exception) {
                    runCatching { output?.close() }
                    output = null
                    dropped.addAndGet(batch.size.toLong())
                    if (!closed) Thread.sleep(250)
                }
            }
        } finally { runCatching { output?.close() } }
    }

    override fun close() {
        closed = true
        if (!EventQueue.isDispatchThread()) runCatching { writer.join(1500) }
    }
}

private fun interval(previous: Long?, now: Long) = previous?.let { (now - it) / 1_000_000 } ?: -1L

internal fun safeSteamState(code: String): String = when (code) {
    "connected","no_public_app","steam_not_running","not_installed","debug_port_missing",
    "cdp_incompatible_response","cdp_unavailable","security_rejected","port_other_process",
    "port_external_address","port_multiple_listeners","process_info_unavailable","owner_not_steam",
    "steam_parent_unconfirmed","debug_flag_unconfirmed","diagnostic_command_failed","diagnostic_timeout",
    "starting","steam_stopped","steam_busy","installation_unconfirmed","launch_cancelled","shutdown_timeout",
    "shutdown_failed","prices_hidden","page_changed","connection_lost","disabled","disabled_cleanup_pending",
    "idle","steam_exiting","already_available","listener_changed","launch_unverified" -> code
    else -> "unknown"
}

internal class RecoveryTrace(val log: SteamRecoveryLog, val id: Long, private val started: Long) {
    companion object { val scope = ThreadLocal<RecoveryTrace>() }
    var refusal: String? = null
    fun event(category: String, reason: String, result: String = "PASS", vararg metrics: Pair<String, Long>) {
        if (result == "FAIL" || result == "UNKNOWN") refusal = reason
        log.record(id, category, reason, result, *metrics)
    }
    fun phase(value: String) = log.transition(id, value)
    fun finish(outcome: SteamOutcome) {
        val code = safeSteamState(outcome.state)
        if (code != "debug_port_missing") phase(code)
        val result = when (code) {
            "connected","no_public_app","prices_hidden","page_changed","starting" -> "PASS"
            "steam_not_running","disabled","idle","debug_port_missing","not_installed" -> "SKIPPED"
            else -> "FAIL"
        }
        event("cycle_end", code, result, "durationMs" to interval(started, System.nanoTime()))
    }
}

internal val recoveryTrace get() = RecoveryTrace.scope.get()

internal fun steamFailure(failure: Throwable): String = when (failure) {
    is java.util.concurrent.TimeoutException, is java.net.http.HttpTimeoutException -> "timeout"
    is java.util.concurrent.ExecutionException -> failure.cause?.let(::steamFailure) ?: "async_failure"
    is java.nio.channels.ClosedChannelException, is java.net.SocketException -> "socket_closed"
    is java.io.IOException -> "io_error"
    is java.lang.IllegalStateException -> when (failure.message) {
        "listener_changed", "cdp_evaluation_failed", "cdp_invalid_response", "page_socket_closed" -> failure.message!!
        else -> "invalid_state"
    }
    is java.util.concurrent.CancellationException, is InterruptedException -> "cancelled"
    is com.sun.jna.platform.win32.Win32Exception -> "windows_error"
    else -> "operation_error"
}

/** Log the value already computed by the guard. Preserve short-circuit evaluation. */
internal fun Boolean.checkedBy(check: String, rejection: String): Boolean {
    recoveryTrace?.event(check, if (this) "ok" else rejection, if (this) "PASS" else "FAIL")
    return this
}

internal inline fun <T> timedSteamCheck(code: String, block: () -> T): T {
    val trace = recoveryTrace ?: return block()
    val start = System.nanoTime()
    trace.event(code, "begin")
    return try {
        block().also {
            val ns = System.nanoTime() - start
            trace.event(code, "completed", "PASS", "durationMs" to ns / 1_000_000, "durationUs" to ns / 1000)
        }
    } catch (failure: Throwable) {
        trace.event(code, when (failure) {
            is java.nio.file.NoSuchFileException -> "file_missing"
            is java.nio.file.AccessDeniedException, is SecurityException -> "access_denied"
            is java.io.IOException -> "io_error"
            is java.util.NoSuchElementException -> "process_info_missing"
            is com.sun.jna.platform.win32.Win32Exception -> "windows_error"
            else -> "operation_error"
        }, "UNKNOWN", "durationMs" to (System.nanoTime() - start) / 1_000_000,
            "win32" to ((failure as? com.sun.jna.platform.win32.Win32Exception)?.errorCode?.toLong() ?: 0L))
        throw failure
    }
}
