package com.maxim.currency.desktop.steam

/** A signed-in, idle client and its browser process. This grants no CDP or exit privileges. */
internal data class SteamRecoveryTarget(val client: ProcessImage, val helper: ProcessImage, val loginUpdatedAt: Long)

private const val STABLE_MS = 3_000L
private const val MAX_GAP_MS = 2_500L
private const val RETRY_MS = 60_000L

internal fun processAgeMs(image: ProcessImage): Long =
    (System.currentTimeMillis() - image.start.toEpochMilli()).coerceAtLeast(0L)

/** Serialized by SteamExperiment. A cached negative requires a fresh TCP snapshot. */
internal class SteamRecovery(private val nowMs: () -> Long, private val log: SteamRecoveryLog?) {
    private var candidate: SteamRecoveryTarget? = null
    private var since = 0L
    private var lastSample = 0L
    private var absentSince: Long? = null
    private var knownDebug: ProcessImage? = null
    private var attempts = 0
    private var retryAt = Long.MIN_VALUE
    private var samples = 0
    private var modeCheck: PreparedSteamCheck? = null
    private var problemAt: Long? = null
    private var launchAt: Long? = null
    private var expectedLaunch: ProcessImage? = null
    private var restarting: ProcessImage? = null
    private var confirmation: SteamDebugSession? = null
    private var confirmationAt = 0L
    val needsConfirmation get() = confirmation != null
    val observing get() = candidate != null
    // Keep observation deadlines anchored to the first positive sample rather
    // than adding the work of every scan onto the three-second window.
    fun nextObservation(now: Long): Long = maxOf(now + 500L, since + samples.coerceAtMost(3) * 1_000L)

    private fun pause(reason: String) {
        retryAt = nowMs() + RETRY_MS
        recoveryTrace?.event("backoff_start", reason, "PASS", "delayMs" to RETRY_MS)
    }

    private fun verified(probe: SteamProbe) {
        if (probe.debugClient == null || probe.debugHelper == null) {
            confirmation = null
            return
        }
        val session = SteamDebugSession(probe.debugClient, probe.debugHelper)
        val now = nowMs()
        if (session.client != expectedLaunch) {
            // An external session may connect after the launched process already exited.
            restarting = null
            launchAt = null
        }
        problemAt?.let {
            recoveryTrace?.event("recovery_complete", safeSteamState(probe.state), "PASS",
                "durationMs" to now - it, "sinceLaunchMs" to (launchAt?.let { start -> now - start } ?: -1L),
                "sinceClientStartMs" to (restarting?.let(::processAgeMs) ?: -1L))
            restarting = null
            problemAt = null
            launchAt = null
        }
        if (attempts == 0 && retryAt == Long.MIN_VALUE) return
        // Conversion resumes immediately. The retry budget needs a second
        // independent CDP verification of the same process pair.
        if (confirmation != session || now - confirmationAt > 10_000) {
            confirmation = session
            confirmationAt = now
            recoveryTrace?.event("confirmation", "first_verified_probe")
        } else if (now - confirmationAt >= 750) {
            confirmation = null
            if (retryAt > now) recoveryTrace?.event("backoff_end", "verified_session", "PASS",
                "remainingMs" to retryAt - now)
            retryAt = Long.MIN_VALUE
            resetAttempts("verified_session")
        }
    }

    fun diagnostic(): String = when {
        attempts >= 2 -> "limit"
        nowMs() < retryAt -> "backoff"
        candidate != null -> "stabilizing"
        else -> "deferred"
    }

    fun interrupt(reason: String) {
        discardPreparation()
        confirmation = null
        if (candidate != null) log?.record(recoveryTrace?.id ?: 0, "stability_reset", reason, "SKIPPED",
            "elapsedMs" to nowMs() - since, "requiredMs" to STABLE_MS)
        candidate = null
    }

    private fun discardPreparation() {
        modeCheck?.close()
        modeCheck = null
    }

    private fun reportPause() {
        if (retryAt == Long.MIN_VALUE) return
        val remaining = retryAt - nowMs()
        if (remaining <= 0) {
            retryAt = Long.MIN_VALUE
            log?.record(recoveryTrace?.id ?: 0, "backoff_end", "deadline_passed", "PASS", "lateMs" to -remaining)
        } else recoveryTrace?.event("backoff", "waiting", "SKIPPED", "remainingMs" to remaining)
    }

    private fun resetAttempts(reason: String) {
        if (attempts > 0) recoveryTrace?.event("attempts_reset", reason, "PASS", "previous" to attempts.toLong())
        attempts = 0
    }

    fun launched(client: ProcessImage?, automatic: Boolean) {
        interrupt("launched")
        if (!automatic) restarting = null
        knownDebug = client
        expectedLaunch = client
        launchAt = nowMs()
    }

    fun absent() {
        interrupt("steam_absent")
        if (launchAt == null) problemAt = null
        reportPause()
        val now = nowMs()
        val first = absentSince ?: now.also { absentSince = it }
        // Brief gaps during updates and account changes must not replenish the budget.
        if (now - first >= 30_000) {
            resetAttempts("sustained_absence")
            restarting = null
            problemAt = null
            launchAt = null
        }
    }

    fun observe(probe: SteamProbe, host: SteamHost, connection: StoreConnection,
        allowed: () -> Boolean): String? {
        absentSince = null
        val trace = recoveryTrace
        reportPause()
        trace?.event("attempts", "current", "PASS", "count" to attempts.toLong(), "limit" to 2L)
        if (probe.debugClient != null) knownDebug = probe.debugClient
        if (probe.state == "connected" || probe.state == "no_public_app") {
            if (candidate != null) interrupt("port_available")
            if (allowed()) verified(probe)
            return null
        }
        confirmation = null
        if (probe.state == "debug_port_missing" && problemAt == null) {
            problemAt = nowMs()
            trace?.event("problem_start", "debug_port_missing")
        }
        val skip = when {
            probe.state != "debug_port_missing" -> safeSteamState(probe.state)
            !allowed() -> "permission_revoked"
            attempts >= 2 -> "limit"
            nowMs() < retryAt -> "backoff"
            knownDebug?.let(host::stillRunning) == true -> "known_debug_client"
            else -> null
        }
        if (skip != null) {
            trace?.phase(skip)
            trace?.event("restart_gate", skip, "SKIPPED")
            interrupt(skip)
            return null
        }

        trace?.event("permission", "active")
        trace?.refusal = null
        val target = timedSteamCheck("target_sample") { host.recoveryTarget() }
        if (target == null) {
            val reason = trace?.refusal ?: "target_unavailable"
            trace?.phase("deferred")
            trace?.event("restart_gate", reason, "SKIPPED")
            interrupt(reason)
            return null
        }
        trace?.log?.process(trace.id, false, target.client.pid, target.client.start.toEpochMilli())
        trace?.log?.process(trace.id, true, target.helper.pid, target.helper.start.toEpochMilli())
        if (target.client == knownDebug || !allowed()) {
            val reason = if (target.client == knownDebug) "known_debug_client" else "permission_revoked"
            trace?.phase("deferred")
            trace?.event("restart_gate", reason, "SKIPPED")
            interrupt(reason)
            return null
        }
        val now = nowMs()
        trace?.phase("stabilizing")
        if (target != candidate || now - lastSample > MAX_GAP_MS) {
            discardPreparation()
            val old = candidate
            if (old != null && trace != null) {
                trace.changes(old, target)
                if (now - lastSample > MAX_GAP_MS) trace.event("sample_gap", "interval_exceeded", "FAIL",
                    "gapMs" to now - lastSample, "maximumMs" to MAX_GAP_MS)
                trace.event("stability_reset", if (target != old) "target_changed" else "interval_exceeded",
                    "SKIPPED", "elapsedMs" to now - since, "requiredMs" to STABLE_MS)
            }
            candidate = target
            samples = 0
            since = now
            trace?.event("stability_start", "eligible", "PASS", "requiredMs" to STABLE_MS)
        }
        samples++
        trace?.event("stability_sample", "eligible", "PASS", "elapsedMs" to now - since,
            "gapMs" to (if (now == since) 0L else now - lastSample), "requiredMs" to STABLE_MS)
        lastSample = now
        if (samples == 3 && allowed()) {
            trace?.event("parallel_start", "mode_during_observation")
            modeCheck = timedSteamCheck("prepare_mode") { host.prepareMode(target) }
        }
        if (now - since < STABLE_MS || samples < 4) return null
        trace?.event("stability_complete", "threshold_met", "PASS", "elapsedMs" to now - since, "samples" to samples.toLong())
        candidate = null
        trace?.phase("preflight")

        // Recheck the port after slow signature/CIM checks. A failed preflight costs
        // time but does not consume an attempt to shut down the client.
        var acquired = false
        val requestedAt = System.nanoTime()
        val result = try {
            host.withLaunchLock {
                acquired = true
                trace?.event("mutex", "acquired", "PASS", "waitUs" to (System.nanoTime() - requestedAt) / 1000)
                restart(target, host, connection, allowed)
            }
        } catch (failure: Exception) {
            pause("operation_error")
            throw failure
        } finally {
            discardPreparation()
        }
        if (!acquired) trace?.event("mutex", "not_acquired", "FAIL")
        if (result == null) trace?.phase(diagnostic())
        return result
    }

    private fun RecoveryTrace.changes(old: SteamRecoveryTarget, new: SteamRecoveryTarget) {
        if (old.client != new.client) event("changed", "client_identity", "FAIL")
        if (old.helper != new.helper) event("changed", "browser_identity", "FAIL")
        if (old.loginUpdatedAt != new.loginUpdatedAt) event("changed", "login_key_write", "FAIL")
    }

    private fun restart(target: SteamRecoveryTarget, host: SteamHost, connection: StoreConnection,
        allowed: () -> Boolean): String? {
        val trace = recoveryTrace
        if (!timedSteamCheck("normal_mode") { host.normalMode(target, modeCheck, allowed) }
                .checkedBy("mode_gate", "normal_mode_unconfirmed")) {
            if (allowed() && host.stillRunning(target.client) && host.stillRunning(target.helper))
                pause("mode_unconfirmed")
            return null
        }
        if (!allowed()) return null
        val listener = timedSteamCheck("final_port") { connection.debugListener() }
        trace?.event("port_before_stop", safeSteamState(listener.state),
            if (listener.state == "debug_port_missing") "PASS" else "FAIL")
        if (listener.session != null) knownDebug = listener.session.client
        if (listener.state != "debug_port_missing" || !allowed()) return null
        if (connection.listenerHint()?.isNotEmpty() == true) {
            trace?.event("final_gate", "conflicting_listener", "FAIL")
            return null
        }
        val latest = timedSteamCheck("final_sample") { host.recoveryTarget() }
        if (latest != target) {
            if (latest != null) trace?.changes(target, latest)
            trace?.event("final_gate", if (latest == null) "target_unavailable" else "target_changed", "FAIL")
            return null
        }
        if (!allowed()) return null
        trace?.event("restart_ready", "final_checks_passed", "PASS", "sinceClientStartMs" to processAgeMs(target.client))
        trace?.phase("shutdown")
        attempts++
        trace?.event("restart_decision", "stable_idle_normal_client", "PASS", "attempt" to attempts.toLong(),
            "preflightMs" to nowMs() - lastSample, "sinceClientStartMs" to processAgeMs(target.client))
        if (attempts == 2) trace?.event("attempt_limit", "last_attempt", "PASS", "remaining" to 0L)
        var launchCheck: PreparedSteamCheck? = null
        try {
            val stopped = timedSteamCheck("stop_for_recovery") {
                host.stopForRecovery(target, allowed) {
                    if (allowed() && launchCheck == null) {
                        trace?.event("parallel_start", "launch_check_during_exit")
                        launchCheck = timedSteamCheck("prepare_launch") { host.prepareLaunch(target) }
                    }
                }
            }
            return relaunch(stopped, target, host, connection, launchCheck, allowed)
        } finally { launchCheck?.close() }
    }

    private fun relaunch(stopped: String, target: SteamRecoveryTarget, host: SteamHost, connection: StoreConnection,
        launchCheck: PreparedSteamCheck?, allowed: () -> Boolean): String {
        val trace = recoveryTrace
        trace?.event("stop_result", safeSteamState(stopped), if (stopped == "steam_stopped") "PASS" else "FAIL")
        if (stopped != "steam_stopped" || !allowed()) {
            pause(safeSteamState(stopped))
            return stopped
        }
        trace?.phase("launch")
        val result = timedSteamCheck("debug_launch") {
            host.startAfterRecovery(target, launchCheck) {
                allowed() && connection.debugListener().let {
                    trace?.event("port_before_launch", safeSteamState(it.state),
                        if (it.state == "steam_not_running") "PASS" else "FAIL")
                    it.state == "steam_not_running" && connection.listenerHint()?.isNotEmpty() != true
                } && allowed()
            }
        }
        pause(if (result == "starting") "awaiting_verification" else "launch_failed")
        if (result == "starting") restarting = target.client
        trace?.event("launch_result", safeSteamState(result), if (result == "starting") "PASS" else "FAIL")
        return result
    }
}
