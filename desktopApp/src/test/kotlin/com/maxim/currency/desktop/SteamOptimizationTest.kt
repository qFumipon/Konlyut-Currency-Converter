package com.maxim.currency.desktop

import com.maxim.currency.desktop.steam.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

class SteamOptimizationTest {
    @get:Rule val folder = TemporaryFolder()
    private val client = Path.of("C:/Steam/steam.exe")
    private val helper = ProcessImage(123, Instant.EPOCH, Path.of("C:/Steam/bin/cef/steamwebhelper.exe"))

    // Exercise the real transport and encoding, without querying any installed client.
    private val stub = """
        function Get-AuthenticodeSignature {
            [pscustomobject]@{Status='Valid';SignerCertificate=[pscustomobject]@{Subject='CN=Valve, O=Valve Corporation, C=US'}}
        }
        function Get-CimInstance {
            [pscustomobject]@{ProcessId=123;Name='steamwebhelper.exe';ExecutablePath='C:/Steam/bin/cef/steamwebhelper.exe';CommandLine='helper.exe --remote-debugging-port=8080'}
        }
    """.trimIndent() + "\n"

    @Test fun preparedAndColdBatchesValidateTheExactHelperAndMode() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val script = stub + steamIdentityScript(client, helper, 8080)
        requireNotNull(PreparedSteamCheck.prepare(script)).use { check ->
            val evidence = verifySteamIdentityBatch(client, helper, 8080, check) { body, prepared ->
                runSteamPowerShell(stub + body, prepared)
            }
            assertEquals("confirmed", evidence?.state)
            assertTrue(evidence!!.durationMs >= 0)
            assertNull(check.release(script))
        }
        fun mode(prefix: String) = verifySteamIdentityBatch(client, helper, null) { body, _ ->
            runSteamPowerShell(prefix + body)
        }?.state
        assertEquals("confirmed", mode(stub))
        assertEquals("flag_missing", mode(stub.replace("--remote-debugging-port=8080", "--other")))
        assertEquals("pid_mismatch", mode(stub.replace("ProcessId=123", "ProcessId=124")))
        assertEquals("cim_access_denied", mode(stub.substringBefore("function Get-CimInstance") +
            "function Get-CimInstance { throw [UnauthorizedAccessException]::new() }\n"))
        assertNull(mode(stub.replace("Valve Corporation", "Other")))
    }

    @Test fun cancelledOrMismatchedPreparationsGrantNoEvidence() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val script = "[Console]::Write('unused')"
        requireNotNull(PreparedSteamCheck.prepare(script)).use {
            assertNull(it.release("other"))
            assertNull(it.release(script))
        }
        val unused = requireNotNull(PreparedSteamCheck.prepare(script))
        unused.close()
        assertNull(unused.release(script))
        assertEquals("fresh", runSteamPowerShell("[Console]::Write('fresh')", unused).second)
    }

    @Test fun transportAndSignerFailuresCannotYieldAValidMode() {
        for (invalid in listOf("0", "10", "", "11", "11|bad|0|{}", "11|0|bad|{}")) {
            assertNull(verifySteamIdentityBatch(client, helper, null) { _, _ ->
                CimFlagResult("transport_ok") to invalid
            })
        }
        assertNull(verifySteamIdentityBatch(client, helper, null) { _, _ ->
            CimFlagResult("timeout") to "11|4|5|{}"
        })
    }

    @Test fun parsedLibrariesRequireMatchingInstallationAndFreshContents() {
        val cache = SteamLibraryCache()
        val root = folder.root.toPath()
        fun data(name: String) = ("\"path\" \"" + root.resolve(name).toString().replace('\\', '/') + "\"").toByteArray()
        val first = cache.roots(root, data("A"))
        assertEquals(listOf(root.resolve("A")), first)
        assertSame(first, cache.roots(root, data("A")))
        assertNotSame(first, cache.roots(root.resolve("other"), data("A")))
        assertEquals(listOf(root.resolve("B")), cache.roots(root, data("B")))
        assertNull(cache.roots(root, "bad".toByteArray()))
        assertNotSame(first, cache.roots(root, data("A")))
    }

    @Test fun signatureCacheTracksBothFilesAndProcessBirthTimes() {
        val a = folder.newFile().toPath()
        val b = folder.newFile().toPath()
        val session = SteamDebugSession(ProcessImage(1, Instant.EPOCH, a), helper.copy(file = b))
        val stamp = requireNotNull(steamOwnerStamp(session))
        assertEquals(stamp, steamOwnerStamp(session))
        assertNotEquals(stamp, steamOwnerStamp(session.copy(helper = session.helper.copy(start = Instant.MAX))))
        Files.writeString(a, "client")
        val changed = steamOwnerStamp(session)
        assertNotEquals(stamp, changed)
        Files.writeString(b, "browser")
        assertNotEquals(changed, steamOwnerStamp(session))
        Files.delete(b)
        assertNull(steamOwnerStamp(session))
    }

    @Test fun exitSignalStillRequiresCommandSuccessAndActualProcessExit() {
        var clock = 0L
        fun run(code: Int = 0, until: Long = 10, exit: Long = 3) =
            awaitSteamShutdown({ clock < until }, 6, { clock < 1 }, { code }, { clock >= exit }, { clock }) { clock++ }
        assertEquals("steam_stopped", run())
        assertEquals(3L, clock)
        assertEquals("steam_stopped", run())
        assertEquals(3L, clock)
        assertEquals("shutdown_failed", run(code = 1))
        assertEquals("launch_cancelled", run(until = 3))
        assertEquals("shutdown_timeout", run(exit = 7))
        assertEquals(6L, clock)
    }
}
