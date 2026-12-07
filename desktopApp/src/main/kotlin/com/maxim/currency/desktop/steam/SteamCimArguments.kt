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
internal fun steamCimScript(pid: Long, port: Int): String = """
    ${'$'}ErrorActionPreference = 'Stop'
    ${'$'}ProgressPreference = 'SilentlyContinue'
    [Console]::OutputEncoding = [Text.UTF8Encoding]::new(${'$'}false)
    try {
        ${'$'}p = Get-CimInstance Win32_Process -Filter 'ProcessId=$pid' -ErrorAction Stop
        if (${'$'}null -eq ${'$'}p) {
            [Console]::WriteLine('{"Error":"not_found"}')
            exit 0
        }
        ${'$'}line = [string]${'$'}p.CommandLine
        ${'$'}known = -not [string]::IsNullOrWhiteSpace(${'$'}line)
        ${'$'}flag = ${'$'}known -and (${'$'}line -match '${debugPortPattern(port)}')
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

/** Internal transport is also exercised by a JVM test with a synthetic Get-CimInstance. */
internal fun runSteamPowerShell(script: String): Pair<CimFlagResult, String?> {
    val started = System.nanoTime()
    fun elapsed() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
    val executable = Path.of(System.getenv("WINDIR") ?: "C:\\Windows", "System32", "WindowsPowerShell",
        "v1.0", "powershell.exe")
    if (!Files.isRegularFile(executable)) return CimFlagResult("powershell_unavailable") to null
    val encoded = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
    val process = try {
        ProcessBuilder(executable.toString(), "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
            "-EncodedCommand", encoded).start()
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

internal fun checkSteamCimArguments(pid: Long, port: Int, expectedPath: String): CimFlagResult {
    if (pid !in 1..Int.MAX_VALUE.toLong() || port !in 1..65535) return CimFlagResult("invalid_request")
    val (transport, output) = runSteamPowerShell(steamCimScript(pid, port))
    if (output == null) return transport
    return validateCimResponse(output, pid, expectedPath).copy(
        durationMs = transport.durationMs,
        exitCode = transport.exitCode,
        stdoutBytes = transport.stdoutBytes,
        stderrBytes = transport.stderrBytes,
    )
}
