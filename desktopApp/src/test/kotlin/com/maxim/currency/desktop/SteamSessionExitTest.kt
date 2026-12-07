package com.maxim.currency.desktop

import com.google.gson.JsonObject
import com.maxim.currency.desktop.steam.*
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Path
import java.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SteamSessionExitTest {
    @get:Rule val folder = TemporaryFolder()

    private val session = SteamDebugSession(
        ProcessImage(100, Instant.EPOCH, Path.of("steam.exe")),
        ProcessImage(200, Instant.EPOCH, Path.of("steamwebhelper.exe")))

    private inner class Fixture : SteamHost, StoreConnection {
        var activity = SteamActivity.IDLE
        var listener = SteamListenerCheck("debug_port_missing")
        var launched: ProcessImage? = null
        var disconnects = 0
        var probes = 0
        var shutdowns = 0
        var result = "steam_stopped"
        var afterStop = {}
        var beforeVerify = {}
        fun debug(identity: SteamDebugSession = session) {
            listener = SteamListenerCheck("connected", session = identity)
        }
        override fun running() = true
        override fun paths() = emptyList<Path>()
        override fun startupRegistration() = "absent"
        override fun startWithDebugging(allowed: () -> Boolean): String {
            check(allowed())
            launched = session.client
            return "starting"
        }
        override fun launchedClient() = launched
        override fun activity(session: SteamDebugSession) = activity
        override fun stopDebugging(session: SteamDebugSession, confirmUnknown: Boolean,
            stillVerified: () -> Boolean): String {
            assertTrue(disconnects > 0)
            beforeVerify()
            if (!stillVerified()) return "listener_changed"
            if (activity == SteamActivity.BUSY) return "steam_busy"
            if (activity == SteamActivity.UNKNOWN && !confirmUnknown) return "steam_activity_unknown"
            shutdowns++
            afterStop()
            return result
        }
        override fun debugListener() = listener
        override fun probe(): SteamProbe { probes++; return SteamProbe(listener.state) }
        override fun disconnect() { disconnects++ }
        override fun evaluate(target: SteamTarget, action: String, arguments: List<String>): JsonObject =
            error("No DOM expected in the process fixture")
    }

    private fun setup(saved: String? = null, test: (SteamExperiment, Fixture, DesktopStorage) -> Unit) {
        val storage = DesktopStorage(folder.root.toPath())
        if (saved != null) storage.write("steam.json", saved)
        val controller = DesktopController(storage, DesktopRateTransport { error("Offline") })
        val fixture = Fixture()
        val app = SteamExperiment(controller, storage, fixture, fixture, 0)
        try { test(app, fixture, storage) } finally { app.close(); controller.close() }
    }

    @Test fun libraryEvidenceIsLimitedToWellFormedAbsoluteRoots() {
        val roots = steamLibraryRoots("""
            "libraryfolders" {
                "path" "C:\\Steam"
                "path" "D:\\Other Library"
                "apps" { "14993" "123" }
            }
        """.trimIndent())
        assertEquals(listOf(Path.of("C:/Steam"), Path.of("D:/Other Library")), roots)
        assertNull(steamLibraryRoots(""""path" "relative""""))
        assertNull(steamLibraryRoots(""" "path" "C:\\Steam" trailing """))
    }

    @Test fun warningGatesLegacyUseAndPersistsExplicitOptOut() = setup("""{"auto":true,"target":"KZT"}""") { app, f, storage ->
        assertFalse(app.preferences.enabled)
        assertTrue(app.shouldCheckRemainingSessionAtStartup)
        assertFalse(SteamPreferences.decode(storage.read("steam.json"), setOf("KZT")).enabled)
        assertTrue(app.preferences.closeSteamOnExit)
        assertFalse(app.preferences.acceptedWarning)
        assertEquals("disabled", app.cycle().state)
        f.debug()
        assertTrue(app.debugSessionRemaining())
        assertTrue(app.capturePriceTrace().contains("state=disabled"))
        assertEquals("disabled", app.check().state)
        assertEquals(0, f.probes)
        assertEquals("disabled", app.launchSteam())
        app.setEnabled(false)
        app.setEnabled(true)
        assertFalse(app.preferences.active)
        assertEquals(0, f.probes)
        app.acceptWarning(false)
        val saved = SteamPreferences.decode(storage.read("steam.json"), setOf("KZT"))
        assertTrue(saved.active)
        assertTrue(saved.acceptedWarning)
        assertFalse(saved.closeSteamOnExit)
        assertEquals("KZT", saved.target)
        f.debug()
        assertEquals(SteamStopState.LEAVE_RUNNING, app.stopPlan(true).state)
        assertEquals(0, f.shutdowns)
    }

    @Test fun acceptedWarningSurvivesStartupAndReenableWithoutChangingExitPreference() =
        setup("""{"auto":true,"target":"KZT","closeSteamOnExit":false,"warningVersion":1}""") { app, f, storage ->
            assertTrue(app.preferences.active)
            app.cycle()
            assertEquals(1, f.probes)
            app.setEnabled(false)
            app.setEnabled(true)
            val saved = SteamPreferences.decode(storage.read("steam.json"), setOf("KZT"))
            assertTrue(saved.active)
            assertFalse(saved.closeSteamOnExit)
        }

    @Test fun exitReminderDefaultsOnAndCanBeDisabledAndRestored() =
        setup("""{"auto":false,"closeSteamOnExit":false,"warningVersion":1,"target":"KZT"}""") { app, f, storage ->
            f.debug()
            assertTrue(app.preferences.remindOnExit)
            assertEquals(SteamStopState.LEAVE_RUNNING, app.stopPlan(true).state)
            val original = app.preferences
            app.configure(original.copy(remindOnExit = false))
            assertEquals(SteamStopState.NONE, app.stopPlan(true).state)
            assertEquals(SteamStopState.CONFIRM, app.stopPlan(false).state)
            val saved = SteamPreferences.decode(storage.read("steam.json"), setOf("KZT"))
            assertEquals(original, saved.copy(remindOnExit = true))
            app.configure(saved.copy(remindOnExit = true))
            assertTrue(SteamPreferences.decode(storage.read("steam.json"), setOf("KZT")).remindOnExit)
            assertEquals(SteamStopState.LEAVE_RUNNING, app.stopPlan(true).state)
            assertEquals(0, f.shutdowns)
        }

    @Test fun onlyOwnedIdleSessionMayStopAutomatically() = setup { app, f, _ ->
        app.configure(app.preferences.copy(remindOnExit = false))
        app.acceptWarning(true)
        assertFalse(app.preferences.remindOnExit)
        assertEquals(SteamStopState.NONE, app.stopPlan(true).state)
        f.debug()
        val external = app.stopPlan(true)
        assertEquals(SteamStopState.CONFIRM, external.state)
        assertEquals("shutdown_cancelled", app.stopSteam(external))
        assertEquals(0, f.shutdowns)
        assertEquals("starting", app.launchSteam())
        assertEquals(SteamStopState.AUTOMATIC, app.stopPlan(true).state)
        app.togglePrices()
        assertEquals(0, f.shutdowns)
        f.activity = SteamActivity.BUSY
        assertEquals(SteamStopState.BUSY, app.stopPlan(true).state)
        f.activity = SteamActivity.UNKNOWN
        assertEquals(SteamStopState.CONFIRM, app.stopPlan(true).state)
        f.activity = SteamActivity.IDLE
        f.debug(session.copy(client = session.client.copy(start = Instant.EPOCH.plusSeconds(1))))
        assertTrue(app.debugSessionRemaining())
        assertEquals(SteamStopState.CONFIRM, app.stopPlan(true).state)
        f.listener = SteamListenerCheck("port_other_process")
        assertEquals(SteamStopState.UNVERIFIED, app.stopPlan(true).state)
        assertFalse(app.debugSessionRemaining())
    }

    @Test fun disableClosesConnectionThenExplicitlyStopsFixtureListener() = setup { app, f, _ ->
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            app.acceptWarning(true)
            f.debug()
            app.setEnabled(false)
            assertEquals("disabled", app.cycle().state)
            val plan = app.stopPlan(false)
            assertEquals(SteamStopState.CONFIRM, plan.state)
            f.afterStop = {
                server.close()
                if (server.isClosed) f.listener = SteamListenerCheck("steam_not_running")
            }
            assertEquals("steam_stopped", app.stopSteam(plan, confirmed = true))
            assertTrue(server.isClosed)
            assertEquals(1, f.shutdowns)
            assertFalse(app.preferences.active)
        }
    }

    @Test fun errorsTimeoutChangedOwnerAndUnconfirmedPortAreNotReportedAsSuccess() = setup { app, f, _ ->
        app.acceptWarning(true)
        app.configure(app.preferences.copy(remindOnExit = false))
        assertEquals("starting", app.launchSteam())
        f.debug()
        val plan = app.stopPlan(true)
        for (error in listOf("shutdown_failed", "shutdown_timeout")) {
            f.result = error
            assertEquals(error, app.stopSteam(plan))
        }
        f.result = "steam_stopped"
        assertEquals("port_unconfirmed", app.stopSteam(plan))
        f.beforeVerify = { f.debug(session.copy(helper = session.helper.copy(pid = 201))) }
        assertEquals("listener_changed", app.stopSteam(plan))
        assertEquals(3, f.shutdowns)
    }
}
