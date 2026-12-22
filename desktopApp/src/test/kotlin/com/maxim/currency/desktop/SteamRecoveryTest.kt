package com.maxim.currency.desktop

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.maxim.currency.data.RateSources
import com.maxim.currency.desktop.steam.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.URI
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class SteamRecoveryTest {
    @get:Rule val folder = TemporaryFolder()
    private val saved = SteamPreferences(enabled = true, warningVersion = STEAM_WARNING_VERSION,
        target = "RUB", previous = true, priceColor = "#123456", shortcutEnabled = true)

    private class Fixture : SteamHost, StoreConnection {
        var now = 0L
        var live = true
        var nativeHint = false
        var conflictingHint = false
        var beforeInspect: () -> Unit = {}
        var ids: Set<Int>? = null
        var scans = 0
        var onScan: () -> Unit = {}
        var notifications: suspend (() -> Unit) -> Unit = {}
        override suspend fun watchChanges(onChange: () -> Unit) = notifications(onChange)
        override fun processIds() = ids
        override fun stillRunning(image: ProcessImage) = live && (image == client || image == helper)
        override fun listenerHint() = if (conflictingHint) setOf(ListenerHint(999, emptyList()))
            else if (!nativeHint) null else when (state) {
            "debug_port_missing", "steam_not_running" -> emptySet()
            "port_other_process" -> setOf(ListenerHint(999, emptyList()))
            else -> setOf(ListenerHint(helper.pid.toInt(), emptyList()))
        }
        var signedIn = true
        var activity = SteamActivity.IDLE
        var normal = true
        var client = ProcessImage(100, Instant.EPOCH, Path.of("Steam/steam.exe"))
        var helper = ProcessImage(101, Instant.EPOCH, Path.of("Steam/bin/cef/steamwebhelper.exe"))
        var stamp = 1L
        var state = "debug_port_missing"
        var stopResult = "steam_stopped"
        var startResult = "starting"
        var launched: ProcessImage? = null
        var stops = 0
        var starts = 0
        var probes = 0
        var checks = 0
        var preparations = 0
        var activeMatches = false
        override fun activePidMatches(image: ProcessImage) = activeMatches && image == client
        override fun prepareMode(target: SteamRecoveryTarget): PreparedSteamCheck? {
            preparations++
            return null
        }
        var inserts = 0
        var duringCheck: () -> Unit = {}
        var afterStop: () -> Unit = {}
        var beforeStart: (() -> Boolean) -> Unit = {}
        var afterListenerCheck: () -> Unit = {}
        lateinit var app: SteamExperiment

        fun tick(seconds: Long = 1): SteamOutcome {
            now += seconds * 1000
            return app.cycle()
        }
        fun poll(count: Int) = repeat(count) { tick() }
        fun replaceClient() {
            live = true
            client = client.copy(start = client.start.plusSeconds(1))
            helper = helper.copy(pid = helper.pid + 1)
            state = "debug_port_missing"
        }
        override fun running() = live
        override fun findClient(): SteamPresence {
            scans++
            onScan()
            return SteamPresence(live, client.takeIf { live })
        }
        override fun startupRegistration() = "absent"
        override fun paths() = listOf(client.file)
        override fun launchedClient() = launched
        override fun activity(session: SteamDebugSession) = activity
        override fun recoveryTarget() = if (live && signedIn && activity == SteamActivity.IDLE)
            SteamRecoveryTarget(client, helper, stamp) else null
        override fun normalMode(target: SteamRecoveryTarget, prepared: PreparedSteamCheck?, allowed: () -> Boolean): Boolean {
            checks++
            duringCheck()
            return normal
        }
        override fun stopForRecovery(target: SteamRecoveryTarget, allowed: () -> Boolean, sent: () -> Unit): String {
            sent()
            if (!allowed() || target != recoveryTarget()) return "launch_cancelled"
            stops++
            if (stopResult == "steam_stopped") {
                live = false
                state = "steam_not_running"
                afterStop()
            }
            return stopResult
        }
        override fun startWithDebugging(allowed: () -> Boolean): String = error("Unexpected manual launch")
        override fun startAfterRecovery(target: SteamRecoveryTarget, prepared: PreparedSteamCheck?, allowed: () -> Boolean): String {
            beforeStart(allowed)
            if (!allowed() || live) return "launch_cancelled"
            starts++
            if (startResult == "starting") {
                replaceClient()
                launched = client
            }
            return startResult
        }
        override fun debugListener() = SteamListenerCheck(state, session =
            if (state in setOf("connected", "no_public_app", "cdp_unavailable")) SteamDebugSession(client, helper) else null)
            .also { afterListenerCheck() }
        override fun probe(): SteamProbe {
            probes++
            val page = SteamTarget(URI("https://store.steampowered.com/"), URI("ws://127.0.0.1:8080/devtools/page/X"), helper.pid)
            return SteamProbe(state, page.takeIf { state == "connected" }, debugClient = debugListener().session?.client,
                debugHelper = debugListener().session?.helper)
        }
        override fun evaluate(target: SteamTarget, action: String, arguments: List<String>): JsonObject = when (action) {
            "inspect" -> beforeInspect().let { JsonParser.parseString("""{"state":"batch","doc":"doc","items":[{"id":"1","value":"1 USD"}]}""").asJsonObject }
            "insert" -> {
                if (arguments[1].contains("90") && arguments[4] == "#123456") inserts++
                JsonObject().apply { addProperty("shown", 1) }
            }
            "remove" -> JsonObject().apply { addProperty("state", "removed") }
            else -> error(action)
        }
    }

    private fun scenario(test: Fixture.() -> Unit) {
        val storage = DesktopStorage(folder.newFolder().toPath())
        storage.write("steam.json", saved.encode())
        val rates = JsonObject().apply {
            repeat(100) { addProperty("A" + ('A' + it / 26) + ('A' + it % 26), 1) }
            addProperty("USD", 1); addProperty("RUB", 90); addProperty("EUR", 1)
            addProperty("CNY", 7); addProperty("KZT", 500)
        }
        val payload = """{"base":"USD","timestamp":1790000000,"rates":$rates}"""
        storage.write("rates-v2.json", JsonObject().apply {
            addProperty("sourceId", RateSources.FUN); addProperty("payload", payload); addProperty("fetchedAt", 1790000000)
        }.toString())
        val controller = DesktopController(storage, DesktopRateTransport { error("Offline") }) { 1790000100 }
        assertNotNull(controller.rates.value.snapshot)
        val f = Fixture()
        f.app = SteamExperiment(controller, storage, f, f, nowMs = { f.now })
        try { f.test() } finally { f.app.close(); controller.close() }
    }

    @Test fun registryWakeChecksLoginImmediatelyEvenWithoutNativeTcpAndCoalescesBursts() = scenario {
        signedIn = false
        app.monitor("startup")
        val before = probes
        now = 150L
        signedIn = true
        repeat(10) { app.monitor("active_process_change") }
        assertEquals(before + 1, probes)
        assertEquals(0, preparations)
        poll(2)
        assertEquals(1, preparations)
        assertEquals(0, checks)
        tick()
        assertEquals(1, starts)
    }

    @Test fun warmupCannotAuthorizeAReplacedProcessOrALoginChange() = scenario {
        signedIn = false
        poll(6)
        assertEquals(0, preparations)
        signedIn = true
        poll(3)
        assertEquals(1, preparations)
        replaceClient()
        poll(3)
        assertEquals(2, preparations)
        stamp++
        poll(3)
        assertEquals(3, preparations)
        assertEquals(0, checks)
        tick()
        assertEquals(1, starts)
    }

    @Test fun matchingRegistryPidStillRequiresALiveImage() = scenario {
        val detection = SteamStartDetection(this)
        activeMatches = true
        detection.discover(0, true)
        detection.discover(100, true)
        assertEquals(1, scans)
        live = false
        assertFalse(detection.discover(200, true).running)
        assertEquals(2, scans)
    }

    @Test fun rapidPollingOnlyUsesCheapHintsAndExpires() = scenario {
        poll(4)
        app.monitor("after_launch")
        assertEquals(500L, app.nextDelay("starting"))
        nativeHint = true
        app.monitor("timer")
        assertEquals(100L, app.nextDelay("starting"))
        now += 3000
        app.monitor("timer")
        assertEquals(500L, app.nextDelay("starting"))
        assertEquals(1, starts)
    }

    @Test fun pollingUsesPidChangesAndRechecksReusedIds() = scenario {
        live = false
        ids = setOf(1, 2)
        val detector = SteamStartDetection(this)
        assertFalse(detector.discover(0, false).running)
        assertFalse(detector.discover(500, false).sampled)
        assertEquals(1, scans)
        live = true
        ids = setOf(1, 2, 100)
        assertEquals(client, detector.discover(1000, false).client)
        assertEquals(client, detector.discover(1500, false).client)
        assertEquals(2, scans)
        live = false
        assertFalse(detector.discover(2000, false).running)
        replaceClient()
        assertFalse(detector.discover(2500, false).sampled)
        assertEquals(client, detector.discover(3500, false).client)
        live = false
        ids = null
        assertFalse(detector.discover(4000, false).running)
        replaceClient()
        assertEquals(client, detector.discover(4500, false).client)
    }

    @Test fun notificationWakesMonitorWithoutAuthorizingShutdown() = scenario {
        signedIn = false
        live = false
        ids = setOf(1)
        val callback = CompletableDeferred<() -> Unit>()
        val initial = CompletableDeferred<Unit>()
        val detected = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        notifications = { notify ->
            callback.complete(notify)
            try { awaitCancellation() } finally { stopped.complete(Unit) }
        }
        onScan = { if (live) detected.complete(Unit) else initial.complete(Unit) }
        runBlocking {
            withTimeout(5_000) {
                val monitor = launch(Dispatchers.IO) { app.watch() }
                initial.await()
                val notify = callback.await()
                live = true
                repeat(5) { notify() }
                detected.await()
                monitor.cancelAndJoin()
                stopped.await()
            }
        }
        assertEquals(0, starts)
        assertEquals(0, stops)
    }

    @Test fun unavailableNotificationsKeepTheTimerAndExistingRecovery() = scenario {
        val failed = CompletableDeferred<Unit>()
        val timer = CompletableDeferred<Unit>()
        notifications = { failed.complete(Unit); error("key unavailable") }
        onScan = { if (scans > 1) timer.complete(Unit) }
        live = false
        assertEquals(500L, app.nextDelay("steam_not_running"))
        runBlocking {
            withTimeout(5_000) {
                val monitor = launch(Dispatchers.IO) { app.watch() }
                failed.await()
                timer.await()
                monitor.cancelAndJoin()
            }
        }
        assertEquals(0, starts)
        replaceClient()
        poll(4)
        assertEquals(1, starts)
    }

    @Test fun registryWatcherIsRearmedBeforeCallbackAndCancelledCleanly() = runBlocking {
        var armed = false
        var pending = true
        var delivered = 0
        val complete = CompletableDeferred<Unit>()
        withTimeout(3_000) {
            val watcher = launch {
                consumeSteamChanges(arm = {
                    check(!armed)
                    armed = true
                }, waitForChange = {
                    check(armed && pending)
                    armed = false
                    pending = false
                    true
                }, onChange = {
                    assertTrue(armed)
                    delivered++
                    if (delivered == 1) pending = true else complete.complete(Unit)
                })
            }
            complete.await()
            watcher.cancelAndJoin()
        }
        assertEquals(2, delivered)
    }

    @Test fun earlyWakeKeepsOriginalSampleDeadline() = scenario {
        nativeHint = true
        app.monitor("startup")
        repeat(3) {
            now += 700
            val result = app.monitor("active_process_change")
            assertEquals(300L, app.nextDelay(result.state))
            assertEquals(0, stops)
            now += 300
            app.monitor("timer")
        }
        assertEquals(3000L, now)
        assertEquals(1, starts)
    }

    @Test fun rapidLoginEventsCannotBypassFourStableSamples() = scenario {
        nativeHint = true
        signedIn = false
        app.monitor("startup")
        now = 150
        signedIn = true
        app.monitor("active_process_change")
        repeat(30) { app.monitor("active_process_change") }
        assertEquals(0, checks)
        poll(2)
        assertEquals(0, stops)
        tick()
        assertEquals(1, starts)
    }

    @Test fun stalePreflightDoesNotPenalizeAnIndependentClient() = scenario {
        nativeHint = true
        normal = false
        duringCheck = { replaceClient() }
        poll(4)
        assertEquals(0, stops)
        duringCheck = {}
        normal = true
        poll(4)
        assertEquals(1, starts)
    }

    @Test fun twoSignaturesMustBeVerifiedIndependentlyInOneInvocation() {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val dollar = '$'
        val stub = """
            function Get-AuthenticodeSignature {
              param([string]${dollar}LiteralPath)
              ${dollar}status = if (${dollar}LiteralPath -like '*unsigned*') { 'NotSigned' } else { 'Valid' }
              ${dollar}subject = if (${dollar}LiteralPath -like '*other*') { 'O=Other' } else { 'CN=Valve, O=Valve Corporation, C=US' }
              [pscustomobject]@{Status=${dollar}status; SignerCertificate=[pscustomobject]@{Subject=${dollar}subject}}
            }
        """.trimIndent()
        val files = listOf("steam.exe", "unsigned.exe", "other.exe", "steamwebhelper.exe").map { Path.of(it) }
        assertEquals("1001", runSteamPowerShell("$stub\n${steamSignatureScript(files)}").second)
    }

    @Test fun startupOrderAndLateLoginUseOneRestartAndResumeConversion() {
        for (order in listOf("Steam first", "Konlyut first", "simultaneous")) scenario {
            live = order != "Konlyut first"
            signedIn = order == "Steam first"
            if (!signedIn) {
                poll(8)
                live = true
                poll(8)
                assertEquals(0, stops)
                signedIn = true
            }
            poll(3)
            assertEquals(0, stops)
            assertEquals("starting", tick().state)
            assertEquals(1, starts)
            state = "connected"
            assertEquals(0L, app.nextDelay("starting"))
            assertEquals("connected", tick().state)
            assertEquals(1, inserts)
            assertEquals(saved, app.preferences)
            assertEquals(SteamStopState.AUTOMATIC, app.stopPlan(true).state)
            replaceClient()
            state = "connected"
            assertEquals(SteamStopState.CONFIRM, app.stopPlan(true).state)
        }
    }

    @Test fun accountSwitchAndLoginChangesResetGraceEvenOnReusedPid() = scenario {
        state = "no_public_app"
        poll(5)
        state = "connected"
        tick(3)
        app.togglePrices()
        replaceClient()
        signedIn = false
        poll(30)
        signedIn = true
        poll(3)
        stamp++
        poll(3)
        helper = helper.copy(pid = 400)
        poll(3)
        assertEquals(0, stops)
        tick()
        assertEquals(1, starts)
        state = "connected"
        assertEquals("prices_hidden", tick().state)
        app.togglePrices()
        assertEquals("connected", tick().state)
        assertEquals(2, inserts)
    }

    @Test fun knownDebugClientAndUnverifiedListenersAreNeverRestarted() = scenario {
        for (failure in listOf("security_rejected", "port_other_process", "port_external_address",
            "diagnostic_timeout", "owner_not_steam", "cdp_unavailable", "connected", "debug_port_missing")) {
            state = failure
            poll(8)
        }
        assertEquals(0, checks)
        assertEquals(0, stops)
        assertEquals(SteamStopState.NONE, app.stopPlan(true).state)
    }

    @Test fun missingClientIsNeverLaunchedAndItsNextIndependentStartRecovers() = scenario {
        poll(3)
        live = false
        poll(60)
        assertEquals(0, starts)
        replaceClient()
        poll(4)
        assertEquals(1, starts)
        poll(100)
        assertEquals(1, stops)
    }

    @Test fun gameUpdateOrUncertainActivityDefersWithoutUsingAttempts() = scenario {
        for (busy in listOf(SteamActivity.UNKNOWN, SteamActivity.BUSY)) {
            activity = busy
            poll(20)
        }
        activity = SteamActivity.IDLE
        normal = false
        poll(20)
        assertEquals(0, stops)
        normal = true
        poll(50)
        assertEquals(1, starts)
    }

    @Test fun changesDuringVerificationAbortBeforeShutdown() {
        for (change in listOf("port", "quit", "game", "client", "logout", "disable", "exit")) scenario {
            duringCheck = {
                when (change) {
                    "port" -> state = "connected"
                    "quit" -> live = false
                    "game" -> activity = SteamActivity.BUSY
                    "client" -> replaceClient()
                    "logout" -> signedIn = false
                    "disable" -> { app.setEnabled(false); app.setEnabled(true) }
                    "exit" -> app.pauseLaunches()
                }
            }
            poll(4)
            assertEquals(1, checks)
            assertEquals(0, stops)
        }
    }

    @Test fun failedShutdownBacksOffAndPidChurnCannotProduceRestartLoop() = scenario {
        stopResult = "shutdown_timeout"
        poll(4)
        assertEquals(1, stops)
        poll(62)
        assertEquals(1, stops)
        tick()
        assertEquals(2, stops)
        repeat(10) { replaceClient(); poll(10) }
        assertEquals(2, stops)
        assertEquals(0, starts)
        live = false
        poll(32)
        replaceClient()
        stopResult = "steam_stopped"
        poll(4)
        assertEquals(1, starts)
    }

    @Test fun exitJustAfterLaunchWaitsForVerifiedOwnership() = scenario {
        poll(4)
        assertEquals(1, starts)
        app.pauseLaunches()
        afterListenerCheck = { state = "connected" }
        assertEquals(SteamStopState.AUTOMATIC, app.stopPlan(true).state)
        assertEquals(1, starts)
    }

    @Test fun failedLaunchCannotOpenAnAbsentClientLater() = scenario {
        startResult = "installation_unconfirmed"
        poll(40)
        assertEquals(1, stops)
        assertEquals(1, starts)
        assertFalse(live)
    }

    @Test fun disableExitOrReplacementAfterShutdownCancelsLaunch() {
        for (change in listOf("disable", "exit", "replacement", "port")) scenario {
            afterStop = {
                when (change) {
                    "disable" -> app.setEnabled(false)
                    "exit" -> app.pauseLaunches()
                    "replacement" -> replaceClient()
                    "port" -> state = "port_other_process"
                }
            }
            poll(4)
            assertEquals(1, stops)
            assertEquals(0, starts)
        }
    }

    @Test fun cachedObservationsPauseAndDisabledPeriodsCannotAdvanceGrace() = scenario {
        poll(3)
        repeat(30) { app.cycle() }
        assertEquals(3, probes)
        app.pauseLaunches()
        poll(5)
        assertEquals(3, probes)
        app.resumeLaunches()
        poll(3)
        app.setEnabled(false)
        poll(6)
        assertEquals(6, probes)
        app.setEnabled(true)
        poll(3)
        assertEquals(0, stops)
        assertEquals("starting", tick().state)
        assertEquals(1, starts)
    }

    @Test fun simultaneousCyclesAndQueuedManualRestartLaunchOnce() = scenario {
        poll(3)
        now += 1_000
        val pool = Executors.newFixedThreadPool(4)
        try {
            val cycles = List(8) { pool.submit<SteamOutcome> { app.cycle() } }
            cycles.forEach { assertEquals("starting", it.get(5, TimeUnit.SECONDS).state) }
            assertEquals("starting", app.launchSteam(restart = true))
            assertEquals(1, stops)
            assertEquals(1, starts)
        } finally { pool.shutdownNow() }
    }

    @Test fun consecutiveVerifiedSwitchesNeedNoStorePageAndNoOldBackoff() = scenario {
        nativeHint = true
        repeat(3) { index ->
            val start = now
            assertEquals("debug_port_missing", app.monitor("timer").state)
            poll(3)
            assertEquals(index + 1, starts)
            assertEquals(3000L, now - start)
            assertEquals("starting", app.monitor("after_launch").state)
            assertEquals(100L, app.nextDelay("starting"))
            state = "no_public_app"
            now += 500
            assertEquals("no_public_app", app.monitor("timer").state)
            tick()
            assertEquals(0, inserts)
            replaceClient()
        }
    }

    @Test fun shortPortPulseDoesNotReplenishAttemptBudgetEvenWithNewPid() = scenario {
        nativeHint = true
        poll(4)
        state = "connected"
        tick()
        replaceClient()
        client = client.copy(pid = 1000)
        poll(58)
        assertEquals(1, stops)
        poll(4)
        assertEquals(2, stops)
        state = "no_public_app"
        tick()
        replaceClient()
        poll(90)
        assertEquals(2, stops)
    }

    @Test fun delayedCdpRespondsBeforeAnyStorePageExists() = scenario {
        nativeHint = true
        poll(4)
        state = "cdp_unavailable"
        assertEquals("cdp_unavailable", app.monitor("after_launch").state)
        state = "no_public_app"
        now += 500
        assertEquals("no_public_app", app.monitor("timer").state)
        poll(10)
        assertEquals(1, stops)
        assertEquals(0, inserts)
    }

    @Test fun sameVerifiedClientAndForeignListenerNeverTriggerShutdown() = scenario {
        nativeHint = true
        state = "connected"
        poll(6)
        assertEquals(1, probes)
        state = "debug_port_missing"
        assertEquals("debug_port_missing", tick().state)
        poll(9)
        replaceClient()
        state = "port_other_process"
        assertEquals("port_other_process", tick().state)
        poll(10)
        assertEquals(0, stops)
        state = "debug_port_missing"
        poll(4)
        assertEquals(1, starts)
    }

    @Test fun contradictoryPortObservationsCannotAuthorizeShutdownOrRelaunch() {
        for (stage in listOf("initial", "final", "launch")) scenario {
            nativeHint = true
            when (stage) {
                "initial" -> conflictingHint = true
                "final" -> duringCheck = { conflictingHint = true }
                "launch" -> afterStop = { conflictingHint = true }
            }
            poll(6)
            assertEquals(if (stage == "launch") 1 else 0, stops)
            assertEquals(0, starts)
        }
    }

    @Test fun closedPageSocketDoesNotDelayNewClientOrRequireNavigation() = scenario {
        nativeHint = true
        state = "connected"
        beforeInspect = { error("page_socket_closed") }
        assertEquals("connection_lost", tick().state)
        replaceClient()
        poll(4)
        assertEquals(1, starts)
        beforeInspect = {}
        state = "connected"
        assertEquals("connected", tick().state)
        assertEquals(1, inserts)
    }

    @Test fun slowPageCannotBlockRecoveryOrPublishOldPrices() = scenario {
        nativeHint = true
        state = "connected"
        app.monitor("timer")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        beforeInspect = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        try {
            val render = pool.submit<SteamOutcome?> { app.renderPrices() }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            replaceClient()
            repeat(4) { now += 1000; app.monitor("timer") }
            assertEquals(1, starts)
            release.countDown()
            render.get(5, TimeUnit.SECONDS)
            assertEquals(0, inserts)
            assertEquals("starting", app.status.value.state)
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun longGuardAndProcessReplacementRequireFourFreshObservations() = scenario {
        nativeHint = true
        signedIn = false
        poll(180)
        assertEquals(0, checks)
        assertTrue(probes < 30)
        signedIn = true
        poll(3)
        replaceClient()
        poll(3)
        assertEquals(0, stops)
        tick()
        assertEquals(1, stops)
    }

    @Test fun localLibraryQueuesAndUnavailableRootsAreNotConfused() {
        val primary = folder.newFolder().toPath()
        val other = folder.newFolder().toPath()
        val roots = listOf(primary, other)
        val files = java.nio.file.Files.createDirectories(primary.resolve("steamapps"))
        assertEquals(SteamActivity.UNKNOWN, steamLibraryActivity(primary, roots))
        val apps = java.nio.file.Files.createDirectories(other.resolve("steamapps"))
        assertEquals(SteamActivity.IDLE, steamLibraryActivity(primary, roots))
        for (dir in listOf(apps, files)) for (queue in listOf("downloading", "staging")) {
            val marker = java.nio.file.Files.createDirectories(dir.resolve(queue).resolve("pending"))
            assertEquals(SteamActivity.BUSY, steamLibraryActivity(primary, roots))
            java.nio.file.Files.delete(marker)
        }
        assertEquals(SteamActivity.UNKNOWN, steamLibraryActivity(primary, listOf(other)))
        assertEquals(SteamActivity.UNKNOWN, steamLibraryActivity(primary, roots + listOf(Path.of("//server/share/x"))))
        assertEquals(SteamActivity.UNKNOWN, steamLibraryActivity(primary, roots + listOf(other.resolve("../x"))))
    }

    @Test fun hintRequiresBothTablesAndExtractsOnlyTheRequestedPort() {
        fun read(failFamily: Int) = readListenerHint(8080) { family, buffer, length ->
            val ipv4 = family == 2
            when {
                family == failFamily -> 5
                buffer == null -> {
                    length.value = if (ipv4) 28 else 60
                    122 // ERROR_INSUFFICIENT_BUFFER
                }
                else -> {
                    buffer.clear()
                    buffer.setInt(0, 1)
                    buffer.setInt(if (ipv4) 12 else 24, 0x901f) // 8080 in network order
                    buffer.setInt(if (ipv4) 24 else 56, family)
                    0
                }
            }
        }
        assertEquals(setOf(2, 23), read(0)?.map { it.pid }?.toSet())
        assertNull(read(2))
        assertNull(read(23))
        assertNull(readListenerHint(8080) { _, _, _ -> 5 })
    }

    @Test fun nativeListenerHintFindsAndLosesLocalTestSocket() {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        for (family in listOf(2, 23)) {
            val code = com.sun.jna.platform.win32.IPHlpAPI.INSTANCE.GetExtendedTcpTable(
                null, com.sun.jna.ptr.IntByReference(), false, family, 3, 0)
            org.junit.Assume.assumeTrue("Windows denied TCP table access", code != 5)
        }
        val pid = ProcessHandle.current().pid().toInt()
        val port = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { socket ->
            assertTrue(requireNotNull(steamListenerHint(socket.localPort)).any { it.pid == pid })
            socket.localPort
        }
        assertTrue(requireNotNull(steamListenerHint(port)).none { it.pid == pid })
    }

    @Test fun separateWindowsProfilesCannotLaunchConcurrently() {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val pool = Executors.newSingleThreadExecutor()
        try {
            val result = SteamInstallation.withLaunchLock {
                val concurrent = pool.submit<String?> { SteamInstallation.withLaunchLock { "unexpected" } }
                assertNull(concurrent.get(5, TimeUnit.SECONDS))
                "first"
            }
            assertEquals("first", result)
            assertEquals("second", pool.submit<String?> { SteamInstallation.withLaunchLock { "second" } }.get())
        } finally { pool.shutdownNow() }
    }

    @Test fun recoveryCimVetoesOtherDebugPortsAndUnavailableArguments() {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val helper = "C:/Steam/bin/cef/steamwebhelper.exe"
        for ((command, expected) in listOf("helper.exe --normal" to "flag_missing",
            "helper.exe --remote-debugging-port=9222" to "confirmed", "" to "command_unavailable")) {
            val stub = """
                function Get-CimInstance {
                    [pscustomobject]@{ProcessId=123; Name='steamwebhelper.exe'; ExecutablePath='$helper'; CommandLine='$command'}
                }
            """.trimIndent()
            val (_, output) = runSteamPowerShell("$stub\n${steamCimScript(123, null)}")
            assertEquals(expected, validateCimResponse(requireNotNull(output), 123, helper).state)
        }
    }

    @Test fun concurrentCyclesAreSerializedAndCloseInvalidatesLaunchWhileItWaits() = scenario {
        poll(3)
        now += 1_000
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        beforeStart = { allowed ->
            started.countDown()
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (allowed() && System.nanoTime() < until) Thread.sleep(5)
            if (!allowed()) cancelled.countDown()
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit<SteamOutcome> { app.cycle() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val second = pool.submit<SteamOutcome> { app.cycle() }
            app.close()
            assertEquals(0L, cancelled.count)
            first.get(5, TimeUnit.SECONDS)
            second.get(5, TimeUnit.SECONDS)
            assertEquals(1, stops)
            assertEquals(0, starts)
        } finally { pool.shutdownNow() }
    }
}
