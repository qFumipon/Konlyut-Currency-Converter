package com.maxim.currency.data

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneOffset

data class RateSnapshot(
    val rates: Map<String, BigDecimal>, val rateTime: Long, val nextUpdate: Long, val fetchedAt: Long,
    val sourceId: String = RateSources.OPEN_API, val timestampPrecision: String = "instant"
)
enum class RateError { NETWORK, INVALID, CACHE, LIMITED }
data class RateState(val snapshot: RateSnapshot? = null, val refreshing: Boolean = false,
    val error: RateError? = null)

data class RateSource(val id: String, val name: String, val periodSeconds: Long,
    val endpoint: String, val site: String, val attribution: Boolean = false)

object RateSources {
    const val FUN = "exchange-rate-fun"
    const val OPEN_API = "exchange-rate-api"
    const val CURRENCY_API = "currency-api"
    val all = listOf(
        RateSource(FUN, "ExchangeRate.fun", 3600,
            "https://api.exchangerate.fun/latest?base=USD", "https://exchangerate.fun/"),
        RateSource(OPEN_API, "ExchangeRate-API", 86_400,
            "https://open.er-api.com/v6/latest/USD", "https://www.exchangerate-api.com/", true),
        RateSource(CURRENCY_API, "Currency API", 86_400,
            "https://cdn.jsdelivr.net/npm/@fawazahmed0/currency-api@latest/v1/currencies/usd.json",
            "https://github.com/fawazahmed0/exchange-api")
    )
    fun source(id: String): RateSource = all.firstOrNull { it.id == id } ?: all.first()

    fun parse(id: String, json: String, fetchedAt: Long): RateSnapshot {
        require(json.length in 2..999_999)
        val source = all.firstOrNull { it.id == id } ?: error("Unknown source")
        val root = JsonParser.parseString(json).asJsonObject
        val (base, values, rateTime, next, precision) = when (id) {
            FUN -> {
                val base = root.requiredString("base")
                val time = root.get("timestamp")?.asLong ?: error("Missing timestamp")
                ParsedSource(base, root.getAsJsonObject("rates") ?: error("Missing rates"),
                    time, time + source.periodSeconds, "instant")
            }
            OPEN_API -> {
                require(root.requiredString("result") == "success")
                ParsedSource(root.requiredString("base_code"),
                    root.getAsJsonObject("rates") ?: error("Missing rates"),
                    root.get("time_last_update_unix")?.asLong ?: error("Missing update time"),
                    root.get("time_next_update_unix")?.asLong ?: error("Missing next update"), "instant")
            }
            else -> {
                val date = LocalDate.parse(root.requiredString("date"))
                val time = date.atStartOfDay().toEpochSecond(ZoneOffset.UTC)
                ParsedSource("USD", root.getAsJsonObject("usd") ?: error("Missing rates"),
                    time, time + source.periodSeconds, "date")
            }
        }
        require(base.equals("USD", true))
        require(rateTime in 1_500_000_000..(fetchedAt + 3600) && fetchedAt - rateTime < 14 * 86_400)
        require(next > rateTime && next - rateTime <= 7 * 86_400)
        val rates = values.entrySet().mapNotNull { (raw, value) ->
            val code = raw.uppercase()
            if (!code.matches(Regex("[A-Z]{3}"))) return@mapNotNull null
            val decimal = runCatching { value.asBigDecimal }.getOrNull() ?: error("Invalid rate $code")
            require(decimal.signum() > 0 && decimal.precision() <= 36 && decimal.scale() in -12..18)
            code to decimal
        }.toMap()
        require(rates.size >= 100)
        require(rates["USD"]?.compareTo(BigDecimal.ONE) == 0)
        require(listOf("RUB", "KZT", "USD", "EUR", "CNY").all { it in rates })
        return RateSnapshot(rates, rateTime, next, fetchedAt, id, precision)
    }
    private data class ParsedSource(val base: String, val values: JsonObject,
        val time: Long, val next: Long, val precision: String)
    private fun JsonObject.requiredString(key: String) = get(key)?.asString ?: error("Missing $key")
}

/** Compatibility entry point for the original Android cache and its tests. */
object RatesCodec {
    fun parse(json: String, fetchedAt: Long): RateSnapshot = RateSources.parse(RateSources.OPEN_API, json, fetchedAt)
}
