package com.maxim.currency.desktop.steam

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.maxim.currency.desktop.DesktopController
import com.maxim.currency.desktop.DesktopStorage
import com.maxim.currency.desktop.Hotkey
import com.maxim.currency.desktop.DesktopPreferences
import com.maxim.currency.desktop.conflictingShortcuts
import kotlinx.coroutines.flow.asStateFlow
import com.maxim.currency.domain.Conversion
import com.maxim.currency.domain.MoneyParser
import com.maxim.currency.domain.ParseResult
import com.maxim.currency.domain.ParsedMoney
import com.maxim.currency.domain.TextRecognition
import kotlinx.coroutines.flow.MutableStateFlow
import java.math.BigDecimal
import java.util.Currency
import java.util.Locale
import java.util.concurrent.TimeUnit

internal fun defaultSteamCurrency(locale: Locale, supported: Set<String>): String =
    runCatching { Currency.getInstance(locale)?.currencyCode }.getOrNull()
        ?.takeIf { it in supported } ?: "USD"

internal const val STEAM_WARNING_VERSION = 1

internal const val DEFAULT_STEAM_SHORTCUT = "Ctrl+Alt+X"
private const val LEGACY_STEAM_SHORTCUT = "Ctrl+Alt+S"

internal data class SteamPreferences(val enabled: Boolean = false, val target: String = "USD",
    val source: String? = null, val beside: Boolean = true, val size: String = "small", val previous: Boolean = false,
    val priceColor: String = "#FFFFFF", val currencyCode: Boolean = false,
    val shortcutEnabled: Boolean = false, val shortcut: String = DEFAULT_STEAM_SHORTCUT,
    val legacyShortcut: Boolean = false, val closeSteamOnExit: Boolean = true,
    val warningVersion: Int = 0, val remindOnExit: Boolean = true) {
    val acceptedWarning get() = warningVersion >= STEAM_WARNING_VERSION
    val active get() = enabled && acceptedWarning
    fun encode(): String = JsonObject().apply {
        addProperty("closeSteamOnExit", closeSteamOnExit)
        addProperty("remindOnExit", remindOnExit)
        addProperty("warningVersion", warningVersion)
        addProperty("auto", enabled); addProperty("target", target); addProperty("source", source)
        addProperty("shortcutEnabled", shortcutEnabled); addProperty("shortcut", shortcut)
        addProperty("shortcutVersion", if (legacyShortcut) 1 else 2)
        addProperty("currencyCode", currencyCode); addProperty("priceColor", priceColor); addProperty("beside", beside); addProperty("size", size); addProperty("previous", previous)
    }.toString()
    companion object {
        fun decode(raw: String?, supported: Set<String>, defaultTarget: () -> String = { "USD" }): SteamPreferences = runCatching {
            if (raw == null) return SteamPreferences(target = defaultTarget())
            val root = JsonParser.parseString(raw).asJsonObject
            fun field(k: String) = root.get(k)?.takeIf { it.isJsonPrimitive }?.asString
            val shortcut = field("shortcut")?.let(Hotkey::parse)?.label ?: DEFAULT_STEAM_SHORTCUT
            val legacyShortcut = (field("shortcutVersion")?.toIntOrNull() ?: 1) < 2 &&
                conflictingShortcuts(shortcut, true, LEGACY_STEAM_SHORTCUT, true)
            val storedTarget = field("target")?.takeIf(String::isNotBlank)
            val target = if (storedTarget == null) defaultTarget() else storedTarget.takeIf { it in supported } ?: "USD"
            SteamPreferences(field("auto") == "true", target,
                field("source")?.takeIf { it in supported }, field("beside") != "false",
                field("size")?.takeIf { it in setOf("small","medium","large") } ?: "small", field("previous") == "true", validSteamColor(field("priceColor")) ?: "#FFFFFF",
                field("currencyCode") == "true", field("shortcutEnabled") == "true",
                shortcut, legacyShortcut, field("closeSteamOnExit") != "false",
                field("warningVersion")?.toIntOrNull() ?: 0, field("remindOnExit") != "false")
        }.getOrDefault(SteamPreferences())
    }
}

/**
 * A disabled shortcut can migrate without reserving any system key.
 * For an enabled legacy shortcut, persist the new default only after registration.
 */
internal fun migrateSteamShortcut(saved: SteamPreferences, text: DesktopPreferences,
    register: (String) -> String?): SteamPreferences {
    if (!saved.legacyShortcut) return saved
    if (conflictingShortcuts(DEFAULT_STEAM_SHORTCUT, saved.shortcutEnabled, text.hotkey, text.hotkeyEnabled))
        return saved
    if (saved.shortcutEnabled && register(DEFAULT_STEAM_SHORTCUT) != null) return saved
    return saved.copy(shortcut = DEFAULT_STEAM_SHORTCUT, legacyShortcut = false)
}

private val steamCurrencySymbols = mapOf(
    "RUB" to "₽", "USD" to "$", "EUR" to "€", "KZT" to "₸", "GBP" to "£", "JPY" to "¥"
)

internal fun steamCurrencyLabel(code: String, country: String?, useCode: Boolean): String {
    if (useCode) return code
    // The packaged runtime has no jdk.localedata. These standard signs
    // must work there as well as on a full JDK.
    steamCurrencySymbols[code]?.let { return it }
    if (country == null) return code
    val locale = runCatching { Locale.Builder().setRegion(country).build() }.getOrDefault(Locale.ROOT)
    val currency = runCatching { Currency.getInstance(code) }.getOrNull() ?: return code
    val locales = if (country == "US") listOf(Locale.US)
        else listOf(locale, Locale.US, Locale.forLanguageTag("ru-RU"))
    return locales.map(currency::getSymbol).firstOrNull { it.any { char -> Character.getType(char) == Character.CURRENCY_SYMBOL.toInt() } }
        ?: code
}

internal fun validSteamColor(value: String?): String? = value?.trim()?.removePrefix("#")?.uppercase(Locale.ROOT)
    ?.takeIf { it.matches(Regex("[0-9A-F]{6}")) }?.let { "#$it" }

// These are display tokens in the public Steam store. The shared dictionary
// continues to represent ambiguity in arbitrary text.
private val steamPriceTokens = mapOf(
    "руб." to listOf("RUB"), "руб" to listOf("RUB"),
    "£" to listOf("GBP"), "₩" to listOf("KRW"),
    "тг." to listOf("KZT"), "тг" to listOf("KZT"), "грн." to listOf("UAH"), "грн" to listOf("UAH"),
    "cdn$" to listOf("CAD"), "r$" to listOf("BRL"), "zł" to listOf("PLN"),
    "clp$" to listOf("CLP"), "col$" to listOf("COP"), "₡" to listOf("CRC"),
    "₪" to listOf("ILS"), "rp" to listOf("IDR"), "kd" to listOf("KWD"), "mex$" to listOf("MXN"),
    "rm" to listOf("MYR"), "s/." to listOf("PEN"), "s/" to listOf("PEN"), "p" to listOf("PHP"),
    "qr" to listOf("QAR"), "sr" to listOf("SAR"), "฿" to listOf("THB"), "nt$" to listOf("TWD"),
    "$"+"u" to listOf("UYU"), "₫" to listOf("VND"), "r" to listOf("ZAR"),
    "kr" to listOf("NOK","SEK","DKK","ISK")
)
private val steamPriceParts = Regex("""^([^0-9]*?)([0-9][0-9 .,']*[0-9]|[0-9])([^0-9]*?)$""")
private val steamCode = Regex("[A-Z]{3}")
private val steamWholeGrouping = mapOf("JPY" to ',', "KRW" to ',', "CLP" to '.', "COP" to '.', "CRC" to '.', "VND" to '.')

internal fun normalizeSteamPrice(value: String) = TextRecognition.normalize(value).replace('’', '\'')

internal fun parseSteamAmount(part: String, recognition: TextRecognition, codes: Set<String>): ParsedMoney? {
    val input = normalizeSteamPrice(part)
    val match = steamPriceParts.matchEntire(input) ?: return null
    val (prefix, digits, suffix) = match.destructured
    val labels = listOf(prefix.trim(),suffix.trim()).filter(String::isNotEmpty)
    val numbers = MoneyParser.parseNumbers(digits) ?: return null
    if (numbers.any { it.precision() > 36 || it.scale() > 12 }) return null
    fun candidates(token: String): List<String> {
        steamPriceTokens[token]?.let { return it.filter(codes::contains) }
        val explicit = token.uppercase(Locale.ROOT)
        if (steamCode.matches(explicit) && explicit in codes) return listOf(explicit)
        val piece = "$digits $token"
        val strict = MoneyParser.parse(piece,codes)
        if (strict is ParseResult.Success) return strict.money.currencies
        return recognition.recognize(piece,codes).singleOrNull()?.money
            ?.takeIf { it.token==token && it.amounts==numbers }?.currencies.orEmpty()
    }
    val currencies = labels.map(::candidates).reduceOrNull { a,b -> a.intersect(b.toSet()).toList() }.orEmpty()
    if (currencies.isEmpty() && labels.any { ' ' in it }) return null
    return ParsedMoney(numbers,currencies,labels.joinToString(" "))
}

internal fun resolveSteamSource(parts: List<ParsedMoney>, metadata: String?, override: String?): Pair<String?, String> {
    val explicit = parts.filter { it.token.isNotEmpty() || it.currencies.isNotEmpty() }
    if (metadata != null) {
        if (explicit.any { it.currencies.isNotEmpty() && metadata !in it.currencies } ||
            (explicit.isNotEmpty() && explicit.all { it.currencies.isEmpty() }))
            return null to "metadataConflict"
        return metadata to "offerCurrency"
    }
    if (explicit.isEmpty() || explicit.any { it.currencies.isEmpty() }) return null to "unknown"
    val joint = explicit.map { it.currencies.toSet() }.reduce { a,b -> a.intersect(b) }
    return when {
        joint.size==1 -> joint.first() to "priceToken"
        override!=null && override in joint -> override to "userOverride"
        joint.isEmpty() -> null to "conflictingTokens"
        else -> null to "ambiguous"
    }
}

internal fun steamNumber(input: String, money: ParsedMoney, code: String?): BigDecimal? =
    money.amounts.singleOrNull() ?: steamWholeGrouping[code]?.let { separator ->
        // The shop renders these integer prices with a fixed grouping separator.
        val decimal = money.amounts.firstOrNull() ?: return@let null
        money.amounts.lastOrNull()?.takeIf {
            decimal.scale()==3 && it.compareTo(decimal.movePointRight(3))==0 &&
                normalizeSteamPrice(input).any { it == separator }
        }
    }

internal data class SteamOutcome(val state: String, val detail: String = "", val durationMs: Long = 0) {
    fun report() = "state=$state\n$detail\ndurationMs=$durationMs"
}

internal enum class SteamStopState { NONE, UNVERIFIED, LEAVE_RUNNING, BUSY, CONFIRM, AUTOMATIC }
internal data class SteamStopPlan(val state: SteamStopState, val session: SteamDebugSession? = null)

internal class SteamExperiment(private val controller: DesktopController,
    private val storage: DesktopStorage = DesktopStorage(), private val cdp: StoreConnection = SteamCdp(),
    private val host: SteamHost = SteamInstallation, private val probeIntervalSeconds: Long = 8,
    private val formatLocale: Locale = Locale.getDefault(Locale.Category.FORMAT)) {
    val shouldCheckRemainingSessionAtStartup: Boolean
    val config: MutableStateFlow<SteamPreferences>

    init {
        var needsTarget = false
        val supported = controller.catalogByCode.keys
        val saved = SteamPreferences.decode(storage.read("steam.json"), supported) {
            needsTarget = true
            defaultSteamCurrency(formatLocale, supported)
        }
        shouldCheckRemainingSessionAtStartup = saved.acceptedWarning || saved.enabled
        val effective = saved.copy(enabled = saved.active)
        // Keep the in-memory consent gate closed even if the profile cannot be written.
        if (needsTarget || effective != saved) runCatching { storage.write("steam.json", effective.encode()) }
        config = MutableStateFlow(effective)
    }
    val preferences get() = config.value
    val status = MutableStateFlow(SteamOutcome(if (preferences.active) "idle" else "disabled"))
    private val hiddenPrices = MutableStateFlow(false)
    val pricesHidden = hiddenPrices.asStateFlow()
    private val hiddenCleanup = mutableSetOf<SteamTarget>()
    private val visited = mutableSetOf<SteamTarget>()
    @Volatile private var closed = false
    @Volatile private var prepareUntil = 0L
    private var currentProbe: SteamProbe? = null
    private var nextProbe = 0L
    private var lastRevision = ""
    private var documentRevision = ""
    private var startup = "unknown"
    private val sourcePeriod = Regex("""\s*/\s*(?:мес\.?|месяц|month(?:s)?|mo\.?|год|year(?:s)?|yr\.?|нед\.?|week(?:s)?)\s*$""", RegexOption.IGNORE_CASE)
    private val rangeSeparator = Regex("""(?<=\d)[–—-](?=\d)|\s+[–—-]\s+""")
    private val wholePrice = Regex("""(?<=\d)[,.]--(?=\s*[^0-9]|$)""")
    private data class PriceContext(val source: String?, val target: String, val rates: Map<String, BigDecimal>)
    private enum class PriceFailure { INVALID, UNKNOWN, AMBIGUOUS, SAME, NO_RATE }
    private data class PriceResult(val amounts: List<BigDecimal> = emptyList(), val period: String = "",
        val failure: PriceFailure? = null, val recognition: JsonObject = JsonObject(), val recognizeNs: Long, val convertNs: Long = 0) {
        fun label(denomination: String, locale: Locale): String {
            val formatted = amounts.joinToString("–") { Conversion.display(it, locale) }
            return "≈ $formatted $denomination$period"
        }
    }
    private var priceContext: PriceContext? = null
    private val priceCache = object : LinkedHashMap<Pair<String,String?>, PriceResult>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String,String?>, PriceResult>?): Boolean = size > 512
    }
    private data class DocumentReport(val doc: String, val scan: String, val batch: String, val processedAt: String?, val cacheHitsById: Map<String,Boolean>)
    private val documentReports = mutableMapOf<SteamTarget, DocumentReport>()
    private val scanFields = listOf("areas","known","regions","fallbackVisited","accepted","seedOutside","seedOffscreen",
        "seedHidden","seedInactive","seedClipped","seedExcluded","indexed","reindexed","discoveryUs")
    private val readinessStates = setOf("loading","interactive","complete")
    private val scanReasons = setOf("document","mutation","scroll","resize","visibilitychange","pageshow","popstate",
        "hashchange","slide","settings","viewport","retry","loading","hidden","unchanged")
    private var lastOwner: Long? = null
    private var launchMethod = "external"
    private var launchedSteam: ProcessImage? = null
    private var sessions = 0
    private var connected = false
    private val runtimeJar = runCatching {
        java.nio.file.Path.of(javaClass.protectionDomain.codeSource.location.toURI()).fileName.toString()
            .takeIf { it.matches(Regex("[A-Za-z0-9._-]+[.]jar")) }
    }.getOrNull() ?: "unpackaged"

    fun configure(value: SteamPreferences) {
        if (value == preferences || closed) return
        storage.write("steam.json", value.encode())
        config.value = value
    }
    fun setEnabled(value: Boolean) {
        if (value && !preferences.acceptedWarning) return
        configure(preferences.copy(enabled=value))
        if (!value) hiddenPrices.value = false
    }

    fun acceptWarning(closeSteam: Boolean) {
        configure(preferences.copy(enabled = true, closeSteamOnExit = closeSteam, warningVersion = STEAM_WARNING_VERSION))
    }

    /** Inspect process evidence only. No target enumeration or DOM requests. */
    @Synchronized fun debugSessionRemaining(): Boolean =
        runCatching { cdp.debugListener().session != null }.getOrDefault(false)

    @Synchronized fun stopPlan(exiting: Boolean): SteamStopPlan {
        val listener = runCatching { cdp.debugListener() }.getOrNull()
        val session = listener?.session
        if (session == null) {
            val state = if (listener?.state in noDebugListener) SteamStopState.NONE else SteamStopState.UNVERIFIED
            return SteamStopPlan(state)
        }
        if (exiting && (!preferences.acceptedWarning || !preferences.closeSteamOnExit)) {
            return if (preferences.remindOnExit) SteamStopPlan(SteamStopState.LEAVE_RUNNING, session)
                else SteamStopPlan(SteamStopState.NONE)
        }
        val activity = runCatching { host.activity(session) }.getOrDefault(SteamActivity.UNKNOWN)
        val state = when {
            activity == SteamActivity.BUSY -> SteamStopState.BUSY
            !exiting || launchedSteam != session.client || activity == SteamActivity.UNKNOWN -> SteamStopState.CONFIRM
            else -> SteamStopState.AUTOMATIC
        }
        return SteamStopPlan(state, session)
    }

    /** The caller pauses the scheduler before this operation and may resume it on cancellation. */
    @Synchronized fun stopSteam(plan: SteamStopPlan, confirmed: Boolean = false): String {
        val session = plan.session ?: return "listener_changed"
        val automatic = plan.state == SteamStopState.AUTOMATIC && preferences.acceptedWarning &&
            preferences.closeSteamOnExit && launchedSteam == session.client
        if (!automatic && !(plan.state == SteamStopState.CONFIRM && confirmed))
            return "shutdown_cancelled"
        cleanup()
        return runCatching {
            val state = host.stopDebugging(session, confirmUnknown = confirmed) {
                cdp.debugListener().session == session
            }
            if (state != "steam_stopped") state
            else if (cdp.debugListener().state in noDebugListener) state else "port_unconfirmed"
        }.getOrDefault("shutdown_failed")
    }

    private val noDebugListener = setOf("debug_port_missing", "steam_not_running")

    fun togglePrices() {
        if (preferences.active && !closed) hiddenPrices.value = !hiddenPrices.value
    }
    fun setTarget(code: String) { if (code in controller.catalogByCode) configure(preferences.copy(target=code)) }
    fun check(): SteamOutcome = if (!preferences.active) SteamOutcome("disabled") else
        cdp.probe().let { SteamOutcome(it.state,it.detail) }

    @Synchronized fun capturePriceTrace(): String {
        val prefs = preferences
        val header = "jar=$runtimeJar previous=${prefs.previous} pricesHidden=${pricesHidden.value}"
        if (closed || !prefs.active) return "$header\nstate=disabled"
        return runCatching {
            val probe = cdp.probe()
            val pages = probe.pages.filter { publicSteamApp(it.url.toString()) }
            if (pages.isEmpty()) return@runCatching "$header\nstate=${if (probe.pages.isEmpty()) probe.state else "no_trace_page"}"
            (listOf(header) + pages.map { page ->
                sanitizedTrace(cdp.evaluate(page, "tracePrices", listOf(prefs.previous.toString()))).apply {
                    val last = documentReports[page]?.takeIf { it.doc == get("doc")?.takeIf { id -> id.isJsonPrimitive }?.asString }
                    val rates = controller.rates.value.snapshot?.rates.orEmpty()
                    val context = PriceContext(prefs.source, prefs.target, rates)
                    val locale = when (controller.settings.value.language) {
                        "ru" -> Locale.forLanguageTag("ru-RU")
                        "en" -> Locale.US
                        else -> Locale.getDefault()
                    }
                    val unit = steamCurrencyLabel(prefs.target, controller.catalogByCode[prefs.target]?.country, prefs.currencyCode)
                    for (element in getAsJsonArray("rows")?.take(12).orEmpty()) {
                        val row = element.asJsonObject
                        val value = row.get("value").asString.take(120)
                        val metadata = row.get("currency")?.takeIf { it.isJsonPrimitive }?.asString
                            ?.takeIf { it in controller.catalogByCode }
                        val cached = if (priceContext == context) priceCache[value to metadata] else null
                        val price = cached ?: calculatePrice(value, metadata, context)
                        row.add("recognition", price.recognition)
                        row.get("batchId")?.takeIf { it.isJsonPrimitive }?.asString?.let { id ->
                            last?.cacheHitsById?.get(id)?.let { row.addProperty("batchCacheHit", it) }
                        }
                        row.addProperty("diagnosticCacheHit", cached != null)
                        row.addProperty("target", prefs.target)
                        val source = price.recognition.get("selected")?.takeIf { it.isJsonPrimitive }?.asString
                        row.addProperty("rateAvailable", source in rates && prefs.target in rates)
                        row.addProperty("conversion", price.failure?.name ?: price.label(unit, locale))
                    }
                }.toString()
            }).joinToString("\n")
        }.getOrElse { "$header\nstate=trace_unavailable" }
    }

    @Synchronized fun launchSteam(restart: Boolean = false): String {
        if (closed || !preferences.active) return "disabled"
        val allowed = { !closed && preferences.active }
        val state = if (restart) {
            val probe = cdp.probe()
            if (probe.state == "debug_port_missing") host.restartWithDebugging(allowed)
            else if (probe.state == "connected" || probe.state == "no_public_app") "already_available"
            else probe.state
        } else host.startWithDebugging(allowed)
        if (state == "starting") {
            launchedSteam = host.launchedClient()
            launchMethod = if (restart) "confirmed_restart" else "user_button"
            prepareUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
            currentProbe = null
            cdp.disconnect()
        }
        if (restart && state in setOf("starting","already_available")) setEnabled(true)
        return state
    }

    private fun calculatePrice(value: String, metadata: String?, context: PriceContext): PriceResult {
        val recognitionStart = System.nanoTime()
        val suffix = sourcePeriod.find(value)?.value.orEmpty()
        val amountText = value.removeSuffix(suffix).replace(wholePrice, "")
        val parts = amountText.split(rangeSeparator, limit = 3)
        val parsed = parts.map { parseSteamAmount(it, controller.recognition, controller.catalogByCode.keys) }
        val (code, reason) = resolveSteamSource(parsed.filterNotNull(), metadata, context.source)
        val amounts = parts.zip(parsed).map { (text,money) -> money?.let { steamNumber(text,it,code) } }
        val recognizeNs = System.nanoTime() - recognitionStart
        val invalid = parts.size > 2 || parsed.any { it==null } ||
            (code!=null && amounts.any { it?.signum()!=1 })
        val recognition = JsonObject().apply {
            addProperty("value",value)
            addProperty("normalized",normalizeSteamPrice(value))
            addProperty("token",parsed.mapNotNull { it?.token }.joinToString(" | "))
            add("candidates",JsonArray().apply { parsed.flatMap { it?.currencies.orEmpty() }.distinct().forEach { add(it) } })
            addProperty("offerCurrency",metadata)
            addProperty("selected",code)
            addProperty("reason",if (invalid) "invalidAmount" else reason)
        }
        fun failed(failure: PriceFailure, convertNs: Long = 0) =
            PriceResult(failure = failure, recognition = recognition, recognizeNs = recognizeNs, convertNs = convertNs)
        if (invalid) return failed(PriceFailure.INVALID)
        if (code==null) return failed(if (reason=="unknown") PriceFailure.UNKNOWN else PriceFailure.AMBIGUOUS)
        if (code==context.target) return failed(PriceFailure.SAME)
        val conversionStart = System.nanoTime()
        val prices = amounts.mapNotNull { Conversion.convert(it!!, code, context.target, context.rates) }
        val convertNs = System.nanoTime() - conversionStart
        if (prices.size != parts.size) return failed(PriceFailure.NO_RATE, convertNs)
        val period = suffix.trim().takeIf(String::isNotEmpty)?.let { " $it" }.orEmpty()
        return PriceResult(prices, period, recognition = recognition, recognizeNs = recognizeNs, convertNs = convertNs)
    }

    @Synchronized fun cycle(): SteamOutcome {
        val prefs = preferences
        val start = System.nanoTime()
        fun elapsed() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)
        val answer = runCatching {
            if (closed || !prefs.active) return@runCatching cleanup()
            val now = System.nanoTime()
            if (prepareUntil > now) return@runCatching SteamOutcome("starting")
            val discoveryStart = elapsed()
            val probe = if (now >= nextProbe || currentProbe == null) {
                startup = host.startupRegistration()
                if (!host.running()) {
                    visited.clear()
                    hiddenCleanup.clear()
                    documentReports.clear()
                    connected = false
                    currentProbe = null
                    cdp.disconnect()
                    return@runCatching SteamOutcome(if (host.paths().isEmpty()) "not_installed" else "steam_not_running",
                        "discoveryMs=${elapsed()-discoveryStart}")
                }
                val detected = elapsed()
                cdp.probe().let {
                    nextProbe = System.nanoTime() + TimeUnit.SECONDS.toNanos(probeIntervalSeconds)
                    currentProbe = it.copy(detail = it.detail +
                        "\ndiscoveryMs=${detected-discoveryStart} probeMs=${elapsed()-detected}")
                    currentProbe!!
                }
            } else currentProbe!!
            val connectMs = elapsed()
            if (probe.pages.isEmpty()) {
                documentReports.clear()
                connected=false
                return@runCatching SteamOutcome(probe.state,probe.detail)
            }
            if (!connected || lastOwner != probe.target?.pid) sessions++
            lastOwner = probe.target?.pid
            connected=true
            if (pricesHidden.value) {
                val pages = probe.pages.toSet()
                hiddenCleanup.retainAll(pages)
                visited.retainAll(pages)
                documentReports.clear()
                for (page in pages - hiddenCleanup) {
                    when (cdp.evaluate(page, "remove").get("state")?.asString) {
                        "removed" -> { hiddenCleanup.add(page); visited.remove(page) }
                        "page_changed" -> currentProbe = null
                    }
                }
                return@runCatching SteamOutcome("prices_hidden", probe.detail)
            }
            hiddenCleanup.clear()
            val snapshot=controller.rates.value.snapshot
            val language=controller.settings.value.language
            val revision=listOf(prefs,snapshot?.sourceId,snapshot?.fetchedAt,snapshot?.rates?.hashCode(),language).joinToString("|")
            if (revision != lastRevision) documentRevision = java.util.UUID.randomUUID().toString()
            val locale=when(language) {"ru" -> Locale.forLanguageTag("ru-RU"); "en" -> Locale.US; else -> Locale.getDefault()}
            val symbol = steamCurrencyLabel(prefs.target, controller.catalogByCode[prefs.target]?.country, prefs.currencyCode)
            val conversion = PriceContext(prefs.source, prefs.target, snapshot?.rates.orEmpty())
            if (conversion != priceContext) {
                priceCache.clear()
                priceContext = conversion
            }
            var batches=0
            var ready=0
            var navigated=false
            val details = mutableListOf<String>()
            val present = probe.pages.toSet()
            visited.retainAll(present)
            documentReports.keys.retainAll(present)
            for ((index,page) in probe.pages.withIndex()) {
                if (closed || pricesHidden.value || preferences != prefs) break
                val inspectStart = elapsed()
                val observed=cdp.evaluate(page,"inspect",
                    listOf(documentRevision,prefs.previous.toString(),(index==0 && revision==lastRevision && probe.pages.size==1).toString()))
                val pageState=observed.get("state")?.asString
                if (pageState=="page_changed") {
                    currentProbe=null
                    navigated=true
                    documentReports.remove(page)
                    details += "page${index+1} state=page_changed"
                    continue
                }
                val kind = observed.get("kind")?.asString?.takeIf {
                    it in setOf("home","app","sub","bundle","dlc","wishlist","search","specials","explore","recommended","charts","genre","category","tags","sale")
                } ?: "unknown"
                val doc = observed.get("doc")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val tag = doc.takeIf { it.matches(Regex("[0-9a-fA-F-]{36}")) }?.take(8) ?: "-"
                val readiness = observed.get("ready")?.asString?.takeIf { it in readinessStates } ?: "unknown"
                val reason = observed.get("reason")?.asString?.takeIf { it in scanReasons } ?: "unknown"
                val build = observed.get("scriptBuild")?.asString?.takeIf { it == "4.10.1" } ?: "unknown"
                val retired = observed.get("retired")?.asInt?.coerceIn(0, 9) ?: 0
                val heading = "page${index+1} kind=$kind generation=$tag ready=$readiness reason=$reason script=$build retired=$retired"
                if (documentReports[page]?.doc != doc) documentReports.remove(page)
                if (pageState in setOf("batch","unchanged")) ready++
                if (pageState!="batch") {
                    val previous = documentReports[page]?.takeIf { pageState=="unchanged" }
                    details += "$heading state=" + if(pageState=="unchanged") "unchanged" else "waiting"
                    if (previous != null) {
                        details += previous.scan.replaceFirst("scan ", "lastScan ")
                        details += "lastProcessedAt=${previous.processedAt ?: "-"} lastBatch=${previous.batch}"
                    }
                    continue
                }
                val inspectMs=elapsed()-inspectStart
                val eventMs=observed.get("eventMs")?.asInt ?: 0
                val scan=observed.getAsJsonObject("scan")
                val scanText="scan "+scanFields.joinToString(" ") { key -> "$key=${scan?.get(key)?.asInt ?: 0}" }+
                    " fallbackRan=${scan?.get("fallbackRan")?.asBoolean ?: false}"
                val domSkips=observed.getAsJsonObject("skips")
                var found=0; var unknown=0; var invalidAmount=0; var fallback=0; var ambiguous=0; var same=0; var noRate=0
                var recognizeNs=0L; var convertNs=0L; var cacheHits=0
                visited.add(page)
                batches++
                val rows=JsonArray()
                val cacheHitsById = mutableMapOf<String,Boolean>()
                for (item in observed.getAsJsonArray("items").take(200)) {
                    val row=item.asJsonObject
                    val previous=row.get("previous")?.asBoolean ?: false
                    if (previous && !prefs.previous) continue
                    found++
                    val value=row.get("value").asString.take(120)
                    if (row.get("fallback")?.asBoolean == true) fallback++
                    val metadata = row.get("currency")?.takeIf { it.isJsonPrimitive }?.asString
                        ?.takeIf { it in controller.catalogByCode }
                    val key = value to metadata
                    val cached = priceCache[key]
                    cacheHitsById[row.get("id").asString] = cached != null
                    val price = if (cached != null) {
                        cacheHits++
                        cached
                    } else calculatePrice(value,metadata,conversion).also {
                        priceCache[key] = it
                        recognizeNs += it.recognizeNs
                        convertNs += it.convertNs
                    }
                    when (price.failure) {
                        PriceFailure.INVALID -> invalidAmount++
                        PriceFailure.UNKNOWN -> unknown++
                        PriceFailure.AMBIGUOUS -> ambiguous++
                        PriceFailure.SAME -> same++
                        PriceFailure.NO_RATE -> noRate++
                        null -> rows.add(JsonObject().apply {
                            addProperty("id",row.get("id").asString)
                            addProperty("value",value)
                            addProperty("previous",previous)
                            addProperty("label",price.label(symbol, locale))
                        })
                    }
                }
                if(closed || pricesHidden.value || preferences != prefs || controller.rates.value.snapshot != snapshot) break
                val insertStart = System.nanoTime()
                val result=cdp.evaluate(page,"insert",listOf(doc,rows.toString(),
                    if(prefs.beside) "beside" else "below",prefs.size,prefs.priceColor))
                if (result.get("state")?.asString=="page_changed") {
                    currentProbe=null
                    navigated=true
                    documentReports.remove(page)
                    details += "page${index+1} state=page_changed"
                    continue
                }
                val insertUs=(System.nanoTime()-insertStart)/1000
                val visible=result.get("shown")?.asInt ?: 0
                val batch="found=$found fallback=$fallback invalidAmount=$invalidAmount converted=${rows.size()} visible=$visible "+
                    "unknown=$unknown ambiguous=$ambiguous sameCurrency=$same missingRate=$noRate cacheHits=$cacheHits "+
                    listOf("outsideArea","excluded","hidden","inactive","offscreen","clipped","unreadable","duplicate").joinToString(" ") { key ->
                        "source.$key=${domSkips?.get(key)?.asInt ?: 0}"
                    }+" "+ listOf("inserted","hidden","containerMissing","insertFailed","changed","clipped","overlap","removed").joinToString(" ") { key ->
                        "placement.$key=${result.get(key)?.asInt ?: 0}"
                    }+" eventMs=$eventMs inspectMs=$inspectMs recognizeUs=${recognizeNs/1000} convertUs=${convertNs/1000} insertUs=$insertUs"
                val processedAt=if (visible>0) java.time.Instant.now().toString() else documentReports[page]?.processedAt
                documentReports[page]=DocumentReport(doc,scanText,batch,processedAt,cacheHitsById)
                details += "$heading state=batch filtered=$found"
                details += scanText
                details += "lastProcessedAt=${processedAt ?: "-"} lastBatch=$batch"
            }
            lastRevision=revision
            SteamOutcome(when {navigated -> "page_changed"; ready>0 -> "connected"; else -> "no_public_app"},
                probe.detail+"\nsessions=$sessions pages=${probe.pages.size} batches=$batches\n"+
                    details.joinToString("\n")+"\nsource=${snapshot?.sourceId ?: "offline"} connectMs=$connectMs processingMs=${elapsed()-connectMs}")
        }.getOrElse { connected=false; currentProbe=null; documentReports.clear(); cdp.disconnect(); SteamOutcome("connection_lost",it.javaClass.simpleName) }
        val detail = if (prefs.active && !closed) answer.detail +
            "\njar=$runtimeJar previous=${prefs.previous} pricesHidden=${pricesHidden.value}\nlastLaunch=$launchMethod\nwindowsStartupEntry=$startup"
            else answer.detail
        return answer.copy(detail = detail, durationMs=elapsed()).also { status.value=it }
    }
    private fun cleanup(): SteamOutcome {
        connected=false
        currentProbe=null
        documentReports.clear()
        hiddenCleanup.clear()
        priceCache.clear()
        priceContext=null
        var failed=0
        for(page in visited) if (runCatching { cdp.evaluate(page,"remove").get("state")?.asString }.getOrNull() != "removed") failed++
        visited.clear()
        cdp.disconnect()
        return SteamOutcome(if(failed==0) "disabled" else "disabled_cleanup_pending")
    }
    fun close() { closed=true; synchronized(this) { cleanup() } }
}
