package com.maxim.currency.desktop

import com.maxim.currency.data.RateSources
import kotlinx.coroutines.runBlocking
import java.time.Instant

/** Manual one-shot network probe; never called by the converter UI. */
fun main(args: Array<String>) = runBlocking {
    val transport = JdkRateTransport()
    RateSources.all.forEach { source ->
        val started = System.nanoTime()
        try {
            val response = transport.fetch(source)
            val elapsed = (System.nanoTime() - started) / 1_000_000
            val parsed = runCatching { RateSources.parse(source.id, response.body, Instant.now().epochSecond) }
            println("${source.name}: HTTP ${response.status}, ${elapsed} ms, " +
                parsed.fold({ "${it.rates.size} rates; rateTime=${Instant.ofEpochSecond(it.rateTime)}" },
                    { "rejected: ${it.message}" }))
        } catch (error: Exception) {
            println("${source.name}: ${error.javaClass.simpleName}: ${error.cause?.javaClass?.simpleName ?: error.message}")
        }
    }
}
