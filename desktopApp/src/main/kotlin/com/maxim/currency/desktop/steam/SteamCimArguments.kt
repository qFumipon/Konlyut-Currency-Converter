package com.maxim.currency.desktop.steam

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Safe status fields only. Neither stdout nor a process command line reaches the diagnostics. */
internal data class CimFlagResult(
    val state: String,
    val flagPresent: Boolean? = null,
    val durationMs: Long = 0,
    val exitCode: Int? = null,
    val stdoutBytes: Int = 0,
    val stderrBytes: Int = 0,
)

private fun JsonObject.required(name: String): String? =
    get(name)?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString

internal fun validateCimResponse(json: String, pid: Long, expectedPath: String): CimFlagResult {
    val cleaned = json.trim().trimStart('\uFEFF')
    if (cleaned.isEmpty()) return CimFlagResult("empty_response")
    val root = try { JsonParser.parseString(cleaned).asJsonObject }
        catch (_: Exception) { return CimFlagResult("invalid_json") }
    root.required("Error")?.let { error ->
        return CimFlagResult(when (error) {
            "access_denied" -> "cim_access_denied"
            "not_found" -> "process_missing"
            else -> "cim_query_failed"
        })
    }
    val actualPid = root.required("ProcessId")?.toLongOrNull() ?: return CimFlagResult("missing_fields")
    val name = root.required("Name") ?: return CimFlagResult("missing_fields")
    val encodedPath = root.required("ExecutablePathBase64") ?: return CimFlagResult("missing_fields")
    val commandKnown = root.required("CommandKnown")?.toBooleanStrictOrNull()
        ?: return CimFlagResult("missing_fields")
    val flagPresent = root.required("FlagPresent")?.toBooleanStrictOrNull()
        ?: return CimFlagResult("missing_fields")
    if (actualPid != pid) return CimFlagResult("pid_mismatch")
    if (!name.equals("steamwebhelper.exe", true)) return CimFlagResult("name_mismatch")
    if (encodedPath.isBlank()) return CimFlagResult("path_unavailable")
    val pathBytes = try { Base64.getDecoder().decode(encodedPath) }
        catch (_: IllegalArgumentException) { return CimFlagResult("base64_error") }
    if (pathBytes.isEmpty()) return CimFlagResult("path_unavailable")
    if (pathBytes.size % 2 != 0) return CimFlagResult("encoding_error")
    val actualPath = try {
        Charsets.UTF_16LE.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(pathBytes)).toString()
    } catch (_: Exception) { return CimFlagResult("encoding_error") }
    val samePath = runCatching {
        Path.of(actualPath).normalize().toString().equals(Path.of(expectedPath).normalize().toString(), true)
    }.getOrDefault(false)
    if (!samePath) return CimFlagResult("path_mismatch")
    if (!commandKnown) return CimFlagResult("command_unavailable")
    return CimFlagResult(if (flagPresent) "confirmed" else "flag_missing", flagPresent)
}

/** The script emits one UTF-8 JSON object and never emits the full command line. */
// Connection checks require an exact switch. For recovery, even an unfamiliar
// debugging switch must veto a restart, never authorize a connection.
internal fun steamCimScript(pid: Long, port: Int?, measure: Boolean = false): String = """
    ${'$'}ErrorActionPreference = 'Stop'
    ${'$'}ProgressPreference = 'SilentlyContinue'
    [Console]::OutputEncoding = [Text.UTF8Encoding]::new(${'$'}false)
    try {
        ${if (measure) "\$cimTimer = [Diagnostics.Stopwatch]::StartNew()" else ""}
        ${'$'}p = Get-CimInstance Win32_Process -Filter 'ProcessId=$pid' -ErrorAction Stop
        ${if (measure) "[Console]::Write([string]\$cimTimer.ElapsedMilliseconds + '|')" else ""}
        if (${'$'}null -eq ${'$'}p) {
            [Console]::WriteLine('{"Error":"not_found"}')
            exit 0
        }
        ${'$'}line = [string]${'$'}p.CommandLine
        ${'$'}known = -not [string]::IsNullOrWhiteSpace(${'$'}line)
        ${'$'}flag = ${'$'}known -and (${'$'}line -match '${port?.let(::debugPortPattern) ?: "remote-debugging-"}')
        ${'$'}pathBytes = [Text.Encoding]::Unicode.GetBytes([string]${'$'}p.ExecutablePath)
        ${'$'}result = [pscustomobject]@{
            ProcessId = [long]${'$'}p.ProcessId
            Name = [string]${'$'}p.Name
            ExecutablePathBase64 = [Convert]::ToBase64String(${'$'}pathBytes)
            CommandKnown = [bool]${'$'}known
            FlagPresent = [bool]${'$'}flag
        }
        [Console]::WriteLine((${'$'}result | ConvertTo-Json -Compress))
    } catch {
        ${'$'}denied = ${'$'}_.Exception -is [UnauthorizedAccessException] -or
            (${'$'}_.Exception -is [Microsoft.Management.Infrastructure.CimException] -and
                (${'$'}_.Exception.StatusCode.ToString() -eq 'AccessDenied' -or
                    ${'$'}_.Exception.NativeErrorCode.ToString() -eq 'AccessDenied'))
        if (${'$'}denied) { [Console]::WriteLine('{"Error":"access_denied"}') }
        else { [Console]::WriteLine('{"Error":"query_failed"}') }
    }
""".trimIndent()

private class CapturedPipe {
    val bytes = ByteArrayOutputStream()
    var total = 0
    var overflow = false
    var failed = false

    fun readFrom(input: java.io.InputStream) {
        try {
            input.use {
                val chunk = ByteArray(1024)
                while (true) {
                    val count = it.read(chunk)
                    if (count < 0) break
                    total = (total.toLong() + count).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    val keep = (8192 - bytes.size()).coerceAtLeast(0).coerceAtMost(count)
                    if (keep > 0) bytes.write(chunk, 0, keep)
                    if (keep < count) overflow = true
                }
            }
        } catch (_: Exception) { failed = true }
    }
}

private fun startSteamPowerShell(script: String): Process {
    val executable = Path.of(System.getenv("WINDIR") ?: "C:\\Windows", "System32", "WindowsPowerShell",
        "v1.0", "powershell.exe")
    if (!Files.isRegularFile(executable)) throw java.nio.file.NoSuchFileException("powershell")
    val encoded = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
    // A JVM started from pwsh can pass incompatible PowerShell 7 modules to
    // Windows PowerShell 5.1. Use only its own inbox modules for our fixed
    // scripts, without modifying the parent process or the user's environment.
    return ProcessBuilder(executable.toString(), "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
        "-EncodedCommand", encoded).apply {
            environment()["PSModulePath"] = executable.parent.resolve("Modules").toString()
        }.start()
}

/**
 * One waiting verifier, not a command channel. Only a fixed start token crosses stdin.
 * The script is bound at creation and cannot inspect a file or process until released.
 * Closing stdin on cancellation, JVM exit or expiry discards the unused preparation.
 */
internal class PreparedSteamCheck private constructor(private val script: String, private val process: Process) :
    AutoCloseable {
    private val created = System.nanoTime()
    private val pending = java.util.concurrent.atomic.AtomicBoolean(true)

    companion object {
        fun prepare(script: String): PreparedSteamCheck? = runCatching {
            val gated = "if ([Console]::ReadLine() -cne 'verify') { exit 1 }\n" + script
            PreparedSteamCheck(script, startSteamPowerShell(gated)).also { check ->
                java.util.concurrent.CompletableFuture.delayedExecutor(8, TimeUnit.SECONDS).execute { check.close() }
            }
        }.onFailure { recoveryTrace?.event("powershell_prepare", "cold_fallback", "UNKNOWN") }.getOrNull()
    }

    fun release(expected: String): Process? {
        if (expected != script || !process.isAlive) {
            close()
            return null
        }
        if (!pending.compareAndSet(true, false)) return null
        return try {
            process.outputStream.use { it.write("verify\n".toByteArray(Charsets.US_ASCII)) }
            recoveryTrace?.event("powershell_prepare", "released", "PASS",
                "overlapMs" to (System.nanoTime() - created) / 1_000_000)
            process
        } catch (failure: Exception) {
            process.destroy()
            throw failure
        }
    }

    override fun close() {
        if (pending.compareAndSet(true, false)) {
            runCatching { process.outputStream.close() }
            runCatching { process.destroy() }
            recoveryTrace?.event("powershell_prepare", "discarded", "SKIPPED")
        }
    }
}

/** Internal transport is also exercised by a JVM test with a synthetic Get-CimInstance. */
internal fun runSteamPowerShell(script: String, prepared: PreparedSteamCheck? = null): Pair<CimFlagResult, String?> {
    val started = System.nanoTime()
    fun elapsed() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
    val process = try {
        prepared?.release(script) ?: startSteamPowerShell(script).also {
            recoveryTrace?.event("powershell", "cold_start")
        }
    } catch (_: java.nio.file.NoSuchFileException) {
        return CimFlagResult("powershell_unavailable") to null
    } catch (_: Exception) { return CimFlagResult("launch_failed", durationMs = elapsed()) to null }
    process.outputStream.close()
    val out = CapturedPipe()
    val err = CapturedPipe()
    val outReader = Thread({ out.readFrom(process.inputStream) }, "Konlyut CIM stdout").apply { isDaemon = true; start() }
    val errReader = Thread({ err.readFrom(process.errorStream) }, "Konlyut CIM stderr").apply { isDaemon = true; start() }
    val finished = try { process.waitFor(7, TimeUnit.SECONDS) } catch (_: Exception) {
        process.destroyForcibly()
        return CimFlagResult("wait_failed", durationMs = elapsed()) to null
    }
    if (!finished) process.destroyForcibly()
    outReader.join(1_000)
    errReader.join(1_000)
    val metadata = CimFlagResult(
        state = when {
            !finished -> "timeout"
            outReader.isAlive || errReader.isAlive || out.failed || err.failed -> "read_failed"
            out.overflow || err.overflow -> "output_too_large"
            process.exitValue() != 0 -> "nonzero_exit"
            else -> "transport_ok"
        },
        durationMs = elapsed(),
        exitCode = if (finished) process.exitValue() else null,
        stdoutBytes = out.total,
        stderrBytes = err.total,
    )
    if (metadata.state != "transport_ok") return metadata to null
    val decoded = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(out.bytes.toByteArray())).toString()
    } catch (_: Exception) { return metadata.copy(state = "encoding_error") to null }
    return metadata to decoded
}

internal fun checkSteamCimArguments(pid: Long, port: Int, expectedPath: String): CimFlagResult =
    queryHelperFlag(pid, port, expectedPath)

// Prefix the existing, bounded CIM response with the two signer flags and elapsed
// time. A failed signature never permits a command-line query. No raw arguments
// leave PowerShell. All fields are checked again by the ordinary CIM validator.
internal fun steamIdentityScript(client: Path, helper: ProcessImage, port: Int?): String {
    val dollar = '$'
    return "${dollar}clock = [Diagnostics.Stopwatch]::StartNew()\n" +
        steamSignatureScript(listOf(client, helper.file), stopOnRejection = true) +
        "\n[Console]::Write('|' + ${dollar}clock.ElapsedMilliseconds + '|')\n" +
        steamCimScript(helper.pid, port, measure = true)
}

internal fun verifySteamIdentityBatch(client: Path, helper: ProcessImage, port: Int?,
    prepared: PreparedSteamCheck? = null,
    transport: (String, PreparedSteamCheck?) -> Pair<CimFlagResult, String?> = ::runSteamPowerShell): CimFlagResult? {
    if (helper.pid !in 1..Int.MAX_VALUE.toLong() || (port != null && port !in 1..65535)) return null
    val (meta, output) = timedSteamCheck("signature_cim_batch") {
        transport(steamIdentityScript(client, helper, port), prepared)
    }
    val parts = output?.split('|', limit = 4)
    val flags = parts?.firstOrNull()
    if (meta.state != "transport_ok") {
        recoveryTrace?.event("batch_transport", meta.state, "UNKNOWN", "durationMs" to meta.durationMs)
        return null
    }
    val signatureMs = parts?.getOrNull(1)?.toLongOrNull() ?: -1L
    val signed = parts != null && parts.size >= 3 && flags == "11" && signatureMs >= 0
    listOf("client_signature", "browser_signature").forEachIndexed { index, category ->
        val flag = flags?.getOrNull(index)
        val result = when {
            signed || (flag == '1' && flags == "10") -> "PASS"
            flag == '0' -> "FAIL"
            else -> "UNKNOWN"
        }
        recoveryTrace?.event(category, when (result) {
            "PASS" -> "valve"
            "FAIL" -> "signer_unconfirmed"
            else -> "signature_unavailable"
        }, result, "batchMs" to signatureMs)
    }
    if (!signed) return null
    val queryMs = if (parts.size == 4) parts[2].toLongOrNull()?.takeIf { it >= 0 } ?: return null else -1L
    val evidence = validateCimResponse(parts.last(), helper.pid, helper.file.toString())
    // On CIM exceptions the script emits the error object without a duration.
    if (queryMs < 0 && evidence.flagPresent != null) return null
    recoveryTrace?.event("batch_timing", "signature_then_cim", "PASS",
        "durationMs" to meta.durationMs, "signatureMs" to signatureMs, "cimMs" to queryMs)
    return evidence.copy(
        durationMs = queryMs, exitCode = meta.exitCode,
        stdoutBytes = meta.stdoutBytes, stderrBytes = meta.stderrBytes)
}

private fun queryHelperFlag(pid: Long, port: Int?, expectedPath: String): CimFlagResult {
    if (pid !in 1..Int.MAX_VALUE.toLong() || (port != null && port !in 1..65535)) return CimFlagResult("invalid_request")
    val (transport, output) = runSteamPowerShell(steamCimScript(pid, port))
    if (output == null) return transport
    return validateCimResponse(output, pid, expectedPath).copy(
        durationMs = transport.durationMs,
        exitCode = transport.exitCode,
        stdoutBytes = transport.stdoutBytes,
        stderrBytes = transport.stderrBytes,
    )
}
