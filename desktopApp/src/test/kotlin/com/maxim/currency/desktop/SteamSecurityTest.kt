package com.maxim.currency.desktop

import com.google.gson.JsonParser
import com.maxim.currency.desktop.steam.*
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Path

class SteamSecurityTest {
    @Test fun publicDlcRoutesStayOnTheStore() {
        val store = "https://store.steampowered.com"
        for (path in listOf("/dlc/227300/Euro_Truck_Simulator_2/?l=russian", "/dlc/270880", "/dlc/281990/",
            "/dlc/987654321/Another_Game-2", "/dlc/987654321/%D0%90/"))
            assertTrue(path, publicSteamApp(store + path))
        for (path in listOf("/dlc/", "/dlc/0/", "/dlc/-1/", "/dlc/abc/", "/dlc/123/title/checkout/",
            "/dlc/123/%2f", "/dlc/123/%252e", "/account/dlc/123/", "/steamguard/", "/login/", "/cart/", "/payment/"))
            assertFalse(path, publicSteamApp(store + path))
        for (host in listOf("http://store.steampowered.com", "https://store.steampowered.com.example",
            "https://example.com", "$store:8080", "https://user@store.steampowered.com"))
            assertFalse(host, publicSteamApp("$host/dlc/123/"))
    }

    @Test fun buildAndTargetGuards() {
        assertEquals("1.1.5", productVersion)
        val store = "https://store.steampowered.com"
        for (path in listOf("/login/", "/steamguard/", "/account/", "/steamaccount/addfunds", "/cart/",
            "/checkout/", "/payment/", "/chat/", "/library/", "/search/%2f", "/app/1/%252e"))
            assertFalse(path, publicSteamApp(store + path))
        for (bad in listOf("https://store.steampowered.com.example/app/1", "https://user@store.steampowered.com/app/1",
            "https://steamcommunity.com/app/1", "https://example.com/app/1")) assertFalse(publicSteamApp(bad))
        assertTrue(publicSteamApp("$store/tags/en/%D0%90/"))
        assertNull(checkedSocket("ws://127.0.0.1:8080/devtools%2fpage/x", 8080))
    }

    @Test fun bothNetworkFamiliesAndInstallationMustAgree() {
        val v4 = "TCP 127.0.0.1:8080 0.0.0.0:0 LISTENING 456"
        assertEquals("port_external_address", scanListeners("$v4\nTCP [::]:8080 [::]:0 LISTENING 456", 8080).state)
        assertEquals("port_external_address", scanListeners("$v4\nTCP [2001:db8::1]:8080 [::]:0 LISTENING 456", 8080).state)
        assertEquals("process_info_unavailable", scanListeners(v4.replace("456", "0"), 8080).state)
        val parent = Path.of("C:/Steam/steam.exe")
        val helper = parent.resolveSibling("bin/cef/cef.win7x64/steamwebhelper.exe")
        assertFalse(signedSteamOwner(parent, helper) { it == parent })
        assertFalse(signedSteamOwner(parent, helper) { it == helper })
        assertTrue(signedSteamOwner(parent, helper) { it == parent || it == helper })
        assertTrue(installedHelper(helper, parent, listOf(parent)))
        assertFalse(installedHelper(helper, parent, listOf(Path.of("C:/Other/steam.exe"))))
        assertFalse(installedHelper(parent.resolveSibling("other/steamwebhelper.exe"), parent, listOf(parent)))
    }

    @Test fun discoveryRejectsChangedListenerInvalidDocumentsAndNonPageTargets() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        var body = "[]"
        server.createContext("/json/list") { exchange ->
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            var checks = 0
            val unstable = SteamCdp(port) { SteamListenerCheck("connected", host = "127.0.0.1", pid = (++checks).toLong()) }
            assertEquals("security_rejected", unstable.probe().state)
            val client = SteamCdp(port) { SteamListenerCheck("connected", host = "127.0.0.1", pid = 123) }
            body = """[{"type":"iframe","url":"https://store.steampowered.com/app/1/","webSocketDebuggerUrl":"ws://127.0.0.1:$port/devtools/page/X"}]"""
            assertEquals("no_public_app", client.probe().state)
            body = "invalid"
            assertEquals("cdp_incompatible_response", client.probe().state)
            body = " ".repeat(65537)
            assertTrue(client.probe().pages.isEmpty())
        } finally { server.stop(0) }
    }

    @Test fun tracesDiscardUnexpectedFieldsAndLimitRows() {
        val row = """{"value":"399 руб.","role":"current","unexpected":"PRIVATE_FIXTURE","pseudo":[{"top":"1px","extra":"PRIVATE_FIXTURE"}],
            "structure":"purchase","direction":"beside","defaultDirection":false,"noteInView":true}"""
        val raw = JsonParser.parseString("""{"state":"traced","extra":"PRIVATE_FIXTURE","rows":[${List(15) { row }.joinToString(",")}]}""").asJsonObject
        val trace = sanitizedTrace(raw)
        assertEquals(12, trace.getAsJsonArray("rows").size())
        assertFalse(trace.toString().contains("PRIVATE_FIXTURE"))
        assertTrue(trace.toString().contains("399 руб."))
        val first=trace.getAsJsonArray("rows")[0].asJsonObject
        assertEquals("purchase", first["structure"].asString)
        assertEquals("beside", first["direction"].asString)
        assertFalse(first["defaultDirection"].asBoolean)
        raw.getAsJsonArray("rows")[0].asJsonObject.apply {
            addProperty("structure", "PRIVATE_FIXTURE")
            addProperty("direction", "PRIVATE_FIXTURE")
        }
        assertFalse(sanitizedTrace(raw).toString().contains("PRIVATE_FIXTURE"))
        assertTrue(first["noteInView"].asBoolean)
    }
}
