package com.maxim.currency.desktop

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.maxim.currency.data.*
import com.maxim.currency.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CompletionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class DesktopStorage(val directory: Path = defaultDirectory()) {
    init { Files.createDirectories(directory) }
    fun read(name: String): String? = runCatching { Files.readString(directory.resolve(name)) }.getOrNull()
    fun write(name: String, text: String) {
        val target = directory.resolve(name)
        val tmp = Files.createTempFile(directory, "$name-", ".tmp")
        try {
            Files.writeString(tmp, text)
            try { Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally { Files.deleteIfExists(tmp) }
    }
    companion object {
        fun defaultDirectory(): Path {
            if (SteamBuild.portable) return Path.of(System.getProperty("user.dir"), "data")
            val base = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                ?: Path.of(System.getProperty("user.home"), "AppData", "Local").toString()
            return Path.of(base, SteamBuild.dataDirectoryName)
        }
    }
}

internal data class RateHttpResponse(val status: Int, val body: String)
internal data class RateAttempt(val sourceId: String, val requestedAt: Long, val durationMs: Long,
    val httpStatus: Int? = null, val outcome: String, val rateTime: Long? = null)
internal fun interface DesktopRateTransport {
    suspend fun fetch(source: RateSource): RateHttpResponse
}
internal class JdkRateTransport(
    private val client: HttpClient = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(java.time.Duration.ofSeconds(12)).build()
) : DesktopRateTransport {
    override suspend fun fetch(source: RateSource): RateHttpResponse {
        // This host times out with java.net.http.HttpClient on Windows while
        // HttpURLConnection and other clients receive the same JSON promptly.
        if (source.id == RateSources.FUN) return withContext(Dispatchers.IO) {
            val connection = URI.create(source.endpoint).toURL().openConnection() as java.net.HttpURLConnection
            try {
                connection.connectTimeout = 8_000
                connection.instanceFollowRedirects = false
                connection.readTimeout = 12_000
                connection.setRequestProperty("Accept", "application/json")
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.use { it.readNBytes(1_048_577) } ?: byteArrayOf()
                if (body.size > 1_048_576) throw IOException("Rate response too large")
                RateHttpResponse(status, body.toString(Charsets.UTF_8))
            } finally { connection.disconnect() }
        }
        return suspendCancellableCoroutine { continuation ->
        val request = HttpRequest.newBuilder(URI.create(source.endpoint))
            .header("User-Agent", "Konlyut/$productVersion")
            .header("Accept", "application/json")
            .timeout(java.time.Duration.ofSeconds(20)).GET().build()
        val pending = try {
            client.sendAsync(request, boundedBody(1_048_576)).orTimeout(20, TimeUnit.SECONDS)
        } catch (error: Exception) {
            continuation.resumeWithException(IOException("Rate request failed", error))
            return@suspendCancellableCoroutine
        }
        continuation.invokeOnCancellation { pending.cancel(true) }
        pending.whenComplete { response, error ->
            if (error != null) continuation.resumeWithException(IOException("Rate request failed", error))
            else continuation.resume(RateHttpResponse(response.statusCode(), response.body().toString(Charsets.UTF_8)))
        }
    }
    }
}

/** Platform storage and HTTP only; all decoding and conversion live in shared. */
internal class DesktopController(
    private val storage: DesktopStorage = DesktopStorage(),
    private val transport: DesktopRateTransport = JdkRateTransport(),
    private val clock: () -> Long = { Instant.now().epochSecond }
) {
    private val job = SupervisorJob()
    val scope = CoroutineScope(job + Dispatchers.IO)
    private val settingsWrite = Mutex()
    private val desktopWrite = Mutex()
    private var boundsWrite: Job? = null
    private val refreshLock = Mutex()
    private val generation = AtomicLong()
    private val lastAttempt = ConcurrentHashMap<String, Long>()
    private val mutableSettings = MutableStateFlow(storage.read("settings.json")?.let(SettingsCodec::decode)
        ?: if (SteamBuild.experimental || SteamBuild.integratedTest) UserSettings(selected = listOf("USD", "EUR", "RUB", "KZT")) else UserSettings())
    val settings = mutableSettings.asStateFlow()
    private val mutableInput = MutableStateFlow(InputState(settings.value.active,
        Conversion.visibleInput(settings.value.amount), true, true,
        settings.value.amountBasisCode ?: settings.value.active,
        settings.value.amountBasis ?: settings.value.amount))
    val input = mutableInput.asStateFlow()
    private val mutableDesktop = MutableStateFlow(DesktopPreferences.decode(storage.read("desktop.json")))
    val desktop = mutableDesktop.asStateFlow()
    private val mutableRates = MutableStateFlow(loadRates())
    val rates = mutableRates.asStateFlow()
    private val mutableRateAttempts = MutableStateFlow<List<RateAttempt>>(emptyList())
    val rateAttempts = mutableRateAttempts.asStateFlow()
    val catalog: List<CurrencyInfo> = CurrencyCatalogData.parseCurrencies(resource("currencies.json"))
    val catalogByCode = catalog.associateBy { it.code }
    val aliases = CurrencyCatalogData.parseAliases(resource("currency_aliases.json"))
    val recognition = TextRecognition(aliases)

    fun rememberCurrency(token: String, code: String, allVariants: Boolean = false): Boolean {
        val current = settings.value
        if (allVariants) {
            val updated = CurrencyPreferences.putGroup(current.currencyPreferenceGroups,
                current.currencyPreferences, token, code, aliases) ?: return false
            edit { it.copy(currencyPreferenceGroups = updated) }
        } else {
            val updated = CurrencyPreferences.putExact(current.currencyPreferences,
                current.currencyPreferenceGroups, token, code, aliases) ?: return false
            edit { it.copy(currencyPreferences = updated) }
        }
        return true
    }

    private fun resource(name: String): String = requireNotNull(javaClass.getResourceAsStream("/$name")) {
        "Missing shared catalog resource $name"
    }.bufferedReader().use { it.readText() }

    private fun loadRates(): RateState = runCatching {
        val root = JsonParser.parseString(storage.read("rates-v2.json") ?: return RateState()).asJsonObject
        RateState(RateSources.parse(root["sourceId"].asString, root["payload"].asString, root["fetchedAt"].asLong))
    }.getOrElse { RateState(error = RateError.CACHE) }

    fun edit(transform: (UserSettings) -> UserSettings) {
        val old = mutableSettings.value
        var next = transform(old)
        if (next == old) return
        if (next.active != old.active && mutableInput.value.code != next.active) {
            val switched = mutableInput.value.switchCurrency(next.active, rates.value.snapshot?.rates.orEmpty())
                ?: return
            mutableInput.value = switched
            next = next.copy(amount = switched.raw, amountBasisCode = switched.basisCode,
                amountBasis = switched.basisRaw)
        }
        mutableSettings.value = next
        if (old.rateSourceId != next.rateSourceId) {
            generation.incrementAndGet()
            lastAttempt.remove(next.rateSourceId)
            scope.launch { refresh(force = true) }
        }
        scope.launch { settingsWrite.withLock { storage.write("settings.json", SettingsCodec.encode(mutableSettings.value)) } }
    }

    fun key(value: String) {
        val next = mutableInput.value.applyKey(value) ?: return
        mutableInput.value = next
        edit { it.copy(active = next.code, amount = next.raw,
            amountBasisCode = next.basisCode, amountBasis = next.basisRaw) }
    }

    fun setAmount(raw: String): Boolean {
        if (!raw.matches(Regex("[0-9]{0,36}(\\.[0-9]{0,2})?")) ||
            raw.count(Char::isDigit) > 36) return false
        val normalized = raw.ifEmpty { "0" }.let { if (it.startsWith('.')) "0$it" else it }
        if (normalized == mutableInput.value.raw) return true
        mutableInput.value = mutableInput.value.copy(raw = normalized, replace = false, ready = true,
            basisCode = mutableInput.value.code, basisRaw = normalized)
        edit { it.copy(active = input.value.code, amount = normalized,
            amountBasisCode = input.value.basisCode, amountBasis = input.value.basisRaw) }
        return true
    }

    fun editDesktop(transform: (DesktopPreferences) -> DesktopPreferences) {
        val next = transform(mutableDesktop.value)
        if (next == mutableDesktop.value) return
        mutableDesktop.value = next
        boundsWrite?.cancel()
        boundsWrite = scope.launch {
            delay(350)
            desktopWrite.withLock { storage.write("desktop.json", mutableDesktop.value.encode()) }
        }
    }

    fun choose(code: String): Boolean {
        val next = mutableInput.value.switchCurrency(code, rates.value.snapshot?.rates.orEmpty()) ?: return false
        mutableInput.value = next
        edit { it.copy(active = code, amount = next.raw,
            amountBasisCode = next.basisCode, amountBasis = next.basisRaw) }
        return true
    }

    fun removeCurrency(code: String): Boolean {
        val remaining = settings.value.selected - code
        if (remaining.isEmpty()) return false
        if (code == input.value.code && !choose(remaining.first())) return false
        edit { it.copy(selected = it.selected - code) }
        return true
    }

    fun moveCurrency(code: String, delta: Int): Boolean {
        val selected = settings.value.selected
        val from = selected.indexOf(code)
        val to = from + delta
        if (from < 0 || to !in selected.indices) return false
        edit { it.copy(selected = it.selected.toMutableList().apply { add(to, removeAt(from)) }) }
        return true
    }

    fun paste(text: String): Boolean {
        val result = MoneyParser.parse(text, catalogByCode.keys)
        val money = (result as? ParseResult.Success)?.money ?: return false
        val value = money.amounts.singleOrNull() ?: return false
        val code = money.currencies.singleOrNull()?.takeIf { it in settings.value.selected } ?: input.value.code
        val basis = Conversion.canonical(value)
        if (basis.count(Char::isDigit) > 36 || basis.substringAfter('.', "").length > 12) return false
        val raw = Conversion.editable(value)
        mutableInput.value = InputState(code, raw, replace = false, ready = true, basisCode = code, basisRaw = basis)
        edit { it.copy(active = code, amount = raw, amountBasisCode = code, amountBasis = basis) }
        return true
    }

    fun applyRecognized(value: java.math.BigDecimal, code: String): Boolean {
        if (code !in catalogByCode) return false
        val basis = Conversion.canonical(value)
        if (basis.count(Char::isDigit) > 36 || basis.substringAfter('.', "").length > 12) return false
        val raw = Conversion.editable(value)
        mutableInput.value = InputState(code, raw, replace = false, ready = true, basisCode = code, basisRaw = basis)
        edit { it.copy(active = code, amount = raw, amountBasisCode = code, amountBasis = basis,
            selected = if (code in it.selected) it.selected else listOf(code) + it.selected) }
        return true
    }

    fun copyAmount(): String = EditableAmount.format(input.value.raw,
        if (settings.value.language == "ru") java.util.Locale.forLanguageTag("ru") else java.util.Locale.US)

    fun refreshAsync(force: Boolean = false) { scope.launch { refresh(force) } }
    suspend fun refresh(force: Boolean = false) = refreshLock.withLock {
        withContext(Dispatchers.IO) {
            val selected = settings.value.rateSourceId
            val token = generation.get()
            val source = RateSources.source(selected)
            val now = clock()
            val previous = lastAttempt[selected] ?: 0L
            if (now - previous in 0..59) return@withContext
            val snapshot = mutableRates.value.snapshot
            val due = snapshot?.let { if (it.timestampPrecision == "date") it.fetchedAt + source.periodSeconds else it.nextUpdate }
            if (!force && snapshot?.sourceId == selected && due != null && now < due) return@withContext
            if (!force && now - previous in 0..899) return@withContext
            lastAttempt[selected] = now
            mutableRates.value = mutableRates.value.copy(refreshing = true, error = null)
            var failure: RateError? = null
            try {
                for (choice in listOf(source) + RateSources.all.filter { it.id != selected }) {
                    if (token != generation.get()) return@withContext
                    val started = System.nanoTime()
                    var status: Int? = null
                    fun record(outcome: String, rateTime: Long? = null) {
                        mutableRateAttempts.value = (mutableRateAttempts.value + RateAttempt(choice.id, now,
                            (System.nanoTime() - started) / 1_000_000, status, outcome, rateTime)).takeLast(20)
                    }
                    try {
                        val response = transport.fetch(choice)
                        status = response.status
                        if (response.status == 429) { failure = RateError.LIMITED; record("rate limited"); continue }
                        if (response.status !in 200..299) { failure = RateError.NETWORK; record("HTTP ${response.status}"); continue }
                        val payload = response.body
                        val parsed = try { RateSources.parse(choice.id, payload, now) }
                            catch (error: Exception) { failure = RateError.INVALID
                                record("invalid payload: ${error.message?.take(100) ?: error.javaClass.simpleName}"); continue }
                        if (token != generation.get()) return@withContext
                        val old = mutableRates.value.snapshot
                        if (old != null && parsed.rateTime + 3600 < old.rateTime) {
                            failure = RateError.INVALID; record("older than cached rates", parsed.rateTime); continue
                        }
                        storage.write("rates-v2.json", JsonObject().apply {
                            addProperty("sourceId", choice.id)
                            addProperty("fetchedAt", now)
                            addProperty("payload", payload)
                        }.toString())
                        mutableRates.value = RateState(parsed, refreshing = true)
                        record(if (choice.id == selected) "preferred source" else "fallback source", parsed.rateTime)
                        return@withContext
                    } catch (e: CancellationException) { throw e }
                    catch (e: IOException) { failure = RateError.NETWORK; record("network: ${e.cause?.javaClass?.simpleName ?: e.javaClass.simpleName}") }
                    catch (e: CompletionException) { failure = RateError.NETWORK; record("network: ${e.cause?.javaClass?.simpleName ?: e.javaClass.simpleName}") }
                    catch (e: InterruptedException) { Thread.currentThread().interrupt(); failure = RateError.NETWORK; record("interrupted") }
                    catch (e: Exception) { failure = RateError.INVALID; record("${e.javaClass.simpleName}: ${e.message?.take(100)}") }
                }
                mutableRates.value = mutableRates.value.copy(error = failure ?: RateError.NETWORK)
            } finally { mutableRates.value = mutableRates.value.copy(refreshing = false) }
        }
    }

    fun close() {
        runBlocking {
            settingsWrite.withLock { storage.write("settings.json", SettingsCodec.encode(settings.value)) }
            desktopWrite.withLock { storage.write("desktop.json", desktop.value.encode()) }
        }
        job.cancel()
    }
}
