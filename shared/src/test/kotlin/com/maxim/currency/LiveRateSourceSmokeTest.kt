package com.maxim.currency

import com.maxim.currency.data.RateSources
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant

/** Opt-in network smoke check; ordinary unit tests remain deterministic and offline. */
class LiveRateSourceSmokeTest {
    @Test fun publicResponsesMatchTheSharedDecoders() {
        assumeTrue(System.getProperty("konlyut.liveRates") == "true")
        RateSources.all.forEach { source ->
            val connection = URI.create(source.endpoint).toURL().openConnection() as HttpURLConnection
            connection.connectTimeout = 12_000
            connection.readTimeout = 15_000
            try {
                assertEquals("${source.name} HTTP", 200, connection.responseCode)
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val snapshot = RateSources.parse(source.id, body, Instant.now().epochSecond)
                assertTrue("${source.name} currency coverage", snapshot.rates.keys.containsAll(
                    listOf("USD", "RUB", "KZT", "EUR", "CNY")))
                println("LIVE ${source.name}: rateTime=${snapshot.rateTime} currencies=${snapshot.rates.size} " +
                    "USD/RUB=${snapshot.rates["RUB"]} USD/KZT=${snapshot.rates["KZT"]}")
            } finally { connection.disconnect() }
        }
    }
}
