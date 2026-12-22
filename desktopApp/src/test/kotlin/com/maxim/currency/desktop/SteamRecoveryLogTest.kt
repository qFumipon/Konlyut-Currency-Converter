package com.maxim.currency.desktop

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.maxim.currency.desktop.steam.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

class SteamRecoveryLogTest {
    @get:Rule val folder = TemporaryFolder()
    private val directory get() = folder.root.toPath()
    private val file get() = directory.resolve("steam-recovery.log")

    private class Simulation : SteamHost, StoreConnection {
        var client = ProcessImage(41, Instant.EPOCH, Path.of("PRIVATE_PATH/steam.exe"))
        var browser = ProcessImage(42, Instant.EPOCH, Path.of("PRIVATE_PATH/steamwebhelper.exe"))
        var loginStamp = 987654321L
        var ready = true
        var port = "debug_port_missing"
        var normal = true
        var stop = "steam_stopped"
        var launches = 0
        var probes = 0
        var now = 0L
        lateinit var app: SteamExperiment
        fun tick(seconds: Long = 1) = run {
            now += seconds * 1000
            app.cycle("timer", seconds * 1000)
        }
        fun poll(count: Int) = repeat(count) { tick() }
        override fun running() = true
        override fun findClient() = SteamPresence(true, client)
        override fun stillRunning(image: ProcessImage) = image == client || image == browser
        override fun paths() = listOf(client.file)
        override fun startupRegistration() = "PRIVATE_STARTUP"
        override fun recoveryTarget() = if (ready.checkedBy("login", "not_signed_in"))
            SteamRecoveryTarget(client, browser, loginStamp) else null
        override fun normalMode(target: SteamRecoveryTarget, prepared: PreparedSteamCheck?, allowed: () -> Boolean) = normal
        override fun stopForRecovery(target: SteamRecoveryTarget, allowed: () -> Boolean, sent: () -> Unit): String {
            sent()
            if (stop == "steam_stopped") port = "steam_not_running"
            return stop
        }
        override fun startWithDebugging(allowed: () -> Boolean): String = error("no manual start")
        override fun startAfterRecovery(target: SteamRecoveryTarget, prepared: PreparedSteamCheck?, allowed: () -> Boolean): String {
            check(allowed())
            launches++
            client = client.copy(pid = 51)
            browser = browser.copy(pid = 52)
            port = "connected"
            return "starting"
        }
        override fun launchedClient() = client
        override fun debugListener() = SteamListenerCheck(port, "PRIVATE_LISTENER")
        override fun probe(): SteamProbe {
            probes++
            if (port == "throw") error("PRIVATE_EXCEPTION cookie=secret")
            val page = SteamTarget(URI("https://store.steampowered.com/app/123456/PRIVATE_SLUG?token=secret"),
                URI("ws://127.0.0.1:8080/devtools/page/PRIVATE_SOCKET"), browser.pid)
            return SteamProbe(port, page.takeIf { port == "connected" }, "ActiveUser=123456 PRIVATE_DETAIL",
                debugClient = client.takeIf { port == "connected" }, debugHelper = browser.takeIf { port == "connected" })
        }
        override fun evaluate(target: SteamTarget, action: String, arguments: List<String>) =
            JsonObject().apply { addProperty("state", "unchanged"); addProperty("doc", "PRIVATE_DOC") }
    }

    private fun simulate(log: SteamRecoveryLog? = SteamRecoveryLog(directory), run: Simulation.() -> Unit) {
        val storage = DesktopStorage(directory)
        storage.write("steam.json", SteamPreferences(enabled = true, warningVersion = STEAM_WARNING_VERSION).encode())
        val controller = DesktopController(storage, DesktopRateTransport { error("Offline") })
        val f = Simulation()
        f.app = SteamExperiment(controller, storage, f, f, nowMs = { f.now }, recoveryLog = log)
        try { f.run() } finally { f.app.close(); controller.close() }
        assertNull(recoveryTrace)
    }

    private fun entries(path: Path = file) = Files.readAllLines(path).map { JsonParser.parseString(it).asJsonObject }
    private fun JsonObject.matches(category: String, reason: String) =
        get("category").asString == category && get("reason").asString == reason

    @Test fun firstPositiveLoginAndPreparationTimingsStayCorrelatedAndRedacted() {
        val log = SteamRecoveryLog(directory)
        simulate(log) {
            log.loginReady(1, client)
            log.loginReady(2, client)
            log.loginReady(3, client.copy(start = client.start.plusMillis(1)))
            poll(4)
        }
        val rows = entries()
        assertEquals(2, rows.count { it.matches("login_ready", "first_positive") })
        val decision = rows.single { it.matches("restart_ready", "final_checks_passed") }
        assertTrue(rows.single { it.matches("prepare_mode", "completed") }.has("durationUs"))
        assertTrue(rows.single { it.matches("mutex", "acquired") }.has("waitUs"))
        assertEquals(decision["cycle"], rows.single { it.matches("parallel_start", "launch_check_during_exit") }["cycle"])
        assertFalse(Files.readString(file).contains("PRIVATE_PATH"))
    }

    @Test fun directConnectionAndFallbackAreDistinguishedWithoutGuessingTheLaunchSource() {
        simulate {
            port = "connected"
            tick()
            tick()
            assertEquals(0, launches)
            client = client.copy(start = client.start.plusSeconds(5))
            browser = browser.copy(start = browser.start.plusSeconds(5))
            port = "debug_port_missing"
            poll(4)
            assertEquals(1, launches)
            tick()
        }
        assertEquals(1, entries().count { it.matches("restart_decision", "stable_idle_normal_client") })
    }

    @Test fun externalReplacementIsNotTimedAsTheLaunchedClient() {
        simulate {
            poll(4)
            assertEquals(1, launches)
            client = client.copy(start = client.start.plusSeconds(1))
            tick()
        }
        val finished = entries().single { it.matches("recovery_complete", "connected") }
        assertEquals(-1L, finished["sinceLaunchMs"].asLong)
        assertEquals(-1L, finished["sinceClientStartMs"].asLong)
    }

    @Test fun obsoleteObservationIsIgnoredAndCannotEnableRecovery() {
        for (flag in listOf("true","false","1","null")) {
            val prefs = SteamPreferences.decode("""{"earlyObservation":$flag,"fullPage":true}""",setOf("USD"))
            assertTrue(prefs.fullPage)
            assertFalse(prefs.active)
            assertFalse(prefs.encode().contains("earlyObservation"))
        }
        simulate {
            poll(4)
            assertEquals(1,launches)
            assertEquals(4000L,now)
        }
        assertFalse(entries().any { it["category"].asString.startsWith("early_observation") })
    }

    @Test fun noPreloginProofMeansStandardFallbackEvenOnAYoungReplacement() {
        simulate {
            ready = false
            client = client.copy(start = Instant.now())
            app.monitor("startup")
            client = client.copy(start = client.start.plusMillis(10))
            app.monitor("active_process_change")
            poll(5)
            assertEquals(0, launches)
            ready = true
            poll(4)
            assertEquals(1, launches)
            tick()
        }
        val rows = entries()
        assertTrue(rows.single { it.matches("restart_decision", "stable_idle_normal_client") }.has("sinceClientStartMs"))
        assertTrue(rows.single { it.matches("recovery_complete", "connected") }.has("sinceClientStartMs"))
        assertFalse(Files.readString(file).contains("PRIVATE"))
    }

    @Test fun historyAndCorrelationSurviveConnectionAndNewSessionWithoutSensitiveValues() {
        simulate {
            tick()
            ready = false
            tick()
            ready = true
            poll(4)
            assertEquals(1, launches)
            assertEquals("connected", tick().state)
            tick()
            port = "PRIVATE_TOKEN"
            tick(8)
            port = "throw"
            tick(8)
        }
        val first = entries()
        val decision = first.single { it.matches("restart_decision", "stable_idle_normal_client") }
        assertTrue(first.any { it.matches("stability_reset", "not_signed_in") })
        assertTrue(first.any { it.matches("launch_result", "starting") && it["cycle"] == decision["cycle"] })
        assertTrue(first.any { it.matches("page_category", "app") })
        assertTrue(first.any { it.matches("probe_end", "connected") && it["allowedPages"].asInt == 1 })
        assertTrue(first.any { it.matches("cycle_end", "connection_lost") })
        assertTrue(first.any { it.matches("cycle_error", "invalid_state") })
        assertTrue(first.any { it.matches("backoff_end", "verified_session") })
        assertTrue(first.any { it.matches("recovery_complete", "connected") && it["durationMs"].asLong == 6000L })
        assertTrue(first.any { it.matches("attempts_reset", "verified_session") })
        first.forEach { row ->
            for (key in listOf("time","level","session","cycle","category","state","result","reason")) assertTrue(row.has(key))
            assertTrue(row["time"].asString.matches(Regex(""".*\.\d{3}Z""")))
            Instant.parse(row["time"].asString)
        }
        first.filter { it["category"].asString == "cycle_start" }.forEach { start ->
            assertTrue(start.has("intervalMs"))
            assertTrue(first.single { it["cycle"] == start["cycle"] && it["category"].asString == "cycle_end" }
                .has("durationMs"))
        }
        simulate { tick() }
        assertEquals(first, entries().take(first.size))
        val text = Files.readString(file)
        for (marker in listOf("PRIVATE", "secret", "ActiveUser", "987654321", "https:", "ws:", "cookie=", "token="))
            assertFalse(marker, marker in text)
    }

    @Test fun stableSamplesExplainChangedInputsAndLongGaps() {
        simulate {
            tick()
            loginStamp++
            tick()
            browser = browser.copy(start = Instant.EPOCH.plusSeconds(5))
            tick()
            client = client.copy(pid = 61)
            tick()
            tick(21)
            tick(0)
            assertEquals(5, probes)
            assertEquals(0, launches)
            app.setEnabled(false)
            tick()
        }
        val rows = entries()
        for (reason in listOf("login_key_write", "browser_identity", "client_identity"))
            assertTrue(rows.any { it.matches("changed", reason) })
        assertTrue(rows.any { it.matches("sample_gap","interval_exceeded") && it["gapMs"].asInt == 21_000 })
        assertTrue(rows.any { it.matches("stability_reset","disabled") })
        assertTrue(rows.any { it.matches("probe","cached") })
        assertTrue(rows.any { it.matches("integration","disabled") })
    }

    @Test fun distinguishesPreflightFailureFromAttemptsTimeoutAndLimit() {
        simulate {
            normal = false
            poll(4)
            normal = true
            stop = "shutdown_timeout"
            // Advance the fake clock to each retry boundary. Emitting 187
            // seconds of logs in a tight loop races the bounded async writer.
            repeat(3) { pause ->
                tick(59)
                tick()
                if (pause < 2) poll(3) // finish the four stability samples
            }
            tick()
            assertEquals(0, launches)
        }
        val rows = entries()
        assertTrue(rows.any { it.matches("mode_gate", "normal_mode_unconfirmed") && it["result"].asString == "FAIL" })
        assertEquals(1, rows.count { it.matches("backoff_start","mode_unconfirmed") })
        assertEquals(2, rows.count { it.matches("backoff_start","shutdown_timeout") })
        assertEquals(3, rows.count { it.matches("backoff_end","deadline_passed") })
        assertTrue(rows.filter { it.matches("backoff_end","deadline_passed") }.all { it["lateMs"].asLong == 0L })
        assertFalse(rows.any { it.has("lostEntries") })
        assertEquals(2, rows.count { it.matches("stop_result","shutdown_timeout") })
        assertTrue(rows.any { it.matches("restart_gate","limit") })
    }

    @Test fun unwritableFileDoesNotChangeRecoveryAndDisabledLoggerCreatesNoFile() {
        simulate(null) { poll(4); assertEquals(1, launches) }
        assertFalse(Files.exists(file))
        Files.createDirectory(file)
        simulate { poll(4); assertEquals(1, launches); assertEquals("connected", tick().state) }
        assertTrue(Files.isDirectory(file))
    }

    @Test fun rotatesOnWholeLinesAndBoundsFileCount() {
        SteamRecoveryLog(directory, maxBytes = 1024).use { log ->
            repeat(90) { log.record(it.toLong(), "probe", "cached", "SKIPPED") }
        }
        val files = Files.list(directory).use { it.toList() }
        assertEquals(4, files.size)
        files.forEach { assertTrue(Files.size(it) <= 1024); assertTrue(entries(it).isNotEmpty()) }
        assertEquals(89L, entries().last()["cycle"].asLong)
    }

    @Test fun wakeCausesAndTimingsDoNotSerializeSettingsOrDiagnosticDetails() {
        SteamRecoveryLog(directory).use { log ->
            val options = SteamPreferences(shortcut = "PRIVATE_SETTING")
            assertEquals("startup", log.schedulerWake(options, null, false, false))
            assertEquals("visibility", log.schedulerWake(options, null, true, false))
            assertEquals("paused", log.schedulerWake(options, null, true, true))
            assertEquals("resumed", log.schedulerWake(options, null, true, false))
            val trace = log.begin("PRIVATE_TRIGGER", System.nanoTime(), 500, 300)
            RecoveryTrace.scope.set(trace)
            try {
                SteamCdp { SteamListenerCheck("diagnostic_command_failed", "step=PRIVATE_ERROR") }.probe()
                trace.finish(SteamOutcome("PRIVATE_STATE", "PRIVATE_CONTENT"))
            } finally { RecoveryTrace.scope.remove() }
        }
        assertFalse(Files.readString(file).contains("PRIVATE"))
        assertTrue(entries().any { it.matches("cycle_start", "unknown") && it["dispatchMs"].asInt == 300 })
        assertTrue(entries().any { it.matches("port_check", "diagnostic_command_failed") })
    }
}
