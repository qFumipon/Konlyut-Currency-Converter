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
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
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

internal enum class PricePlacement(val wire:String) {
    AUTO("auto"), BESIDE("beside"), BELOW("below")
}

internal data class SteamPreferences(val enabled: Boolean = false, val target: String = "USD",
    val source: String? = null, val placement: PricePlacement = PricePlacement.AUTO, val size: String = "small", val previous: Boolean = false,
    val priceColor: String = "#FFFFFF", val currencyCode: Boolean = false,
    val shortcutEnabled: Boolean = false, val shortcut: String = DEFAULT_STEAM_SHORTCUT,
    val legacyShortcut: Boolean = false, val closeSteamOnExit: Boolean = true,
    val warningVersion: Int = 0, val remindOnExit: Boolean = true, val fullPage: Boolean = true) {
    val acceptedWarning get() = warningVersion >= STEAM_WARNING_VERSION
    val active get() = enabled && acceptedWarning
    fun encode(): String = JsonObject().apply {
        addProperty("closeSteamOnExit", closeSteamOnExit)
        addProperty("remindOnExit", remindOnExit)
        addProperty("fullPage", fullPage)
        addProperty("warningVersion", warningVersion)
        addProperty("auto", enabled); addProperty("target", target); addProperty("source", source)
        addProperty("shortcutEnabled", shortcutEnabled); addProperty("shortcut", shortcut)
        addProperty("shortcutVersion", if (legacyShortcut) 1 else 2)
        addProperty("currencyCode", currencyCode); addProperty("priceColor", priceColor); addProperty("placement", placement.wire); addProperty("size", size); addProperty("previous", previous)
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
                field("source")?.takeIf { it in supported }, when {
                    root.has("placement") -> PricePlacement.entries.firstOrNull { it.wire==field("placement") } ?: PricePlacement.AUTO
                    root.get("beside")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }==true ->
                        if(root["beside"].asBoolean) PricePlacement.BESIDE else PricePlacement.BELOW
                    else -> PricePlacement.AUTO
                },
                field("size")?.takeIf { it in setOf("small","medium","large") } ?: "small", field("previous") == "true", validSteamColor(field("priceColor")) ?: "#FFFFFF",
                field("currencyCode") == "true", field("shortcutEnabled") == "true",
                shortcut, legacyShortcut, field("closeSteamOnExit") != "false",
                field("warningVersion")?.toIntOrNull() ?: 0, field("remindOnExit") != "false", field("fullPage")?.toBoolean() ?: true)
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

internal data class SteamOutcome(val state: String, val detail: String = "", val durationMs: Long = 0,
    val morePrices: Boolean = false) {
    fun report() = "state=$state\n$detail\ndurationMs=$durationMs"
}

internal enum class SteamStopState { NONE, UNVERIFIED, LEAVE_RUNNING, BUSY, CONFIRM, AUTOMATIC }
internal data class SteamStopPlan(val state: SteamStopState, val session: SteamDebugSession? = null)

internal class SteamExperiment(private val controller: DesktopController,
    private val storage: DesktopStorage = DesktopStorage(), private val cdp: StoreConnection = SteamCdp(),
    private val host: SteamHost = SteamInstallation, private val probeIntervalSeconds: Long = 8,
    private val formatLocale: Locale = Locale.getDefault(Locale.Category.FORMAT),
    private val nowMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    val recoveryLog: SteamRecoveryLog? = null) {
    val shouldCheckRemainingSessionAtStartup: Boolean
    val config: MutableStateFlow<SteamPreferences>

    init {
        var needsTarget = false
        val supported = controller.catalogByCode.keys
        val raw = storage.read("steam.json")
        val saved = SteamPreferences.decode(raw, supported) {
            needsTarget = true
            defaultSteamCurrency(formatLocale, supported)
        }
        shouldCheckRemainingSessionAtStartup = saved.acceptedWarning || saved.enabled
        val simple = migrateSteamAppearance(storage,raw,saved)
        val effective = simple.copy(enabled = saved.active)
        // Keep the in-memory consent gate closed even if the profile cannot be written.
        if (needsTarget || effective != saved) runCatching { storage.write("steam.json", effective.encode()) }
        config = MutableStateFlow(effective)
        recoveryLog?.record(0, "mechanism", "started")
        recoveryLog?.record(0, "price_mode", if (effective.fullPage) "full" else "viewport")
        recoveryLog?.record(0, "integration", if (effective.active) "enabled" else "disabled")
    }
    val preferences get() = config.value
    val status = MutableStateFlow(SteamOutcome(if (preferences.active) "idle" else "disabled"))
    private val hiddenPrices = MutableStateFlow(false)
    val pricesHidden = hiddenPrices.asStateFlow()
    private val hiddenCleanup = mutableSetOf<SteamTarget>()
    private val visited = mutableSetOf<SteamTarget>()
    @Volatile private var closed = false
    // Invalidate in-flight work without waiting for the cycle/launch monitor on the UI thread.
    @Volatile private var launchToken: Any? = Any()
    private var sampledToken: Any? = null
    private val recovery = SteamRecovery(nowMs, recoveryLog)
    private val discovery = SteamStartDetection(host)
    private var observedClient: ProcessImage? = null
    private var prepareUntil = Long.MIN_VALUE
    private val pageLock = Any()
    private val wakeups = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.CONFLATED)
    @Volatile private var currentProbe: SteamProbe? = null
    @Volatile private var refreshRequested: SteamProbe? = null
    @Volatile private var pageCycle = 0L
    @Volatile private var pageGeneration = 0L
    private var renderGeneration = 0L
    private var conversionLogged = false
    private var nextSample = Long.MIN_VALUE
    private var nextNoticeProbe = Long.MIN_VALUE
    private var nextInstallCheck = Long.MIN_VALUE
    private var installed = false
    private var lastHint: Set<ListenerHint>? = null
    @Volatile private var fastPollUntil = Long.MIN_VALUE
    private var rapidPollUntil = Long.MIN_VALUE
    private var nextProbe = Long.MIN_VALUE
    private var lastRevision = ""
    private var documentRevision = ""
    @Volatile private var startup = "unknown"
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
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String,String?>, PriceResult>?): Boolean = size > 4096
    }
    private data class DocumentReport(val doc: String, val scan: String, val batch: String, val processedAt: String?, val cacheHitsById: Map<String,Boolean>)
    private val documentReports = mutableMapOf<SteamTarget, DocumentReport>()
    private class PriceScan(val revision: String, val reason: String, val started: Long) {
        var found = 0L
        var processed = 0L
        var skipped = 0L
        var updated = 0L
        var operations = 0L
    }
    private val scans = mutableMapOf<SteamTarget,PriceScan>()
    private var lastMetric = 0L
    private val scanFields = listOf("areas","known","regions","fallbackVisited","accepted","seedOutside","seedOffscreen",
        "seedHidden","seedInactive","seedClipped","seedExcluded","indexed","reindexed","discoveryUs")
    private val readinessStates = setOf("loading","interactive","complete")
    private val scanReasons = setOf("document","mutation","scroll","resize","visibilitychange","pageshow","popstate",
        "hashchange","slide","settings","viewport","retry","loading","hidden","unchanged","continuation")
    private var lastOwner: Long? = null
    @Volatile private var launchMethod = "external"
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
        val changed = preferences.active != value.active
        if (preferences.fullPage != value.fullPage)
            recoveryLog?.record(0, "price_mode", if (value.fullPage) "full" else "viewport")
        config.value = value
        if (changed) recoveryLog?.record(0, "integration", if (value.active) "enabled" else "disabled")
        if (!value.active && launchToken != null) launchToken = Any()
    }

    fun pauseLaunches() {
        launchToken = null
        recoveryLog?.record(0, "permission", "exit_requested", "SKIPPED")
    }
    fun resumeLaunches() {
        if (!closed) launchToken = Any()
        recoveryLog?.record(0, "permission", "exit_cancelled")
    }

    private fun allowed(token: Any) = (!closed && preferences.active && launchToken === token).also { permitted ->
        if (!permitted) recoveryTrace?.event("cancel", when {
            closed -> "closed"
            !preferences.active -> "disabled"
            launchToken == null -> "exit_requested"
            else -> "permission_replaced"
        }, "FAIL")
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
    @Synchronized fun debugSessionRemaining(): Boolean {
        fun checkRemaining() = runCatching { cdp.debugListener().session != null }.getOrDefault(false)
        return recoveryLog?.auxiliary("startup_listener", ::checkRemaining) ?: checkRemaining()
    }

    @Synchronized fun stopPlan(exiting: Boolean): SteamStopPlan {
        val listener = runCatching {
            var check = cdp.debugListener()
            // An exit can arrive just after ProcessBuilder.start(), before the port opens.
            if (exiting && launchedSteam != null && check.state in noDebugListener && prepareUntil > nowMs()) {
                repeat(8) {
                    if (check.state !in noDebugListener || host.launchedClient() != launchedSteam) return@runCatching check
                    Thread.sleep(1_000)
                    check = cdp.debugListener()
                }
                if (check.state in noDebugListener && host.launchedClient() == launchedSteam)
                    return@runCatching SteamListenerCheck("launch_unverified")
            }
            check
        }.getOrNull()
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
    @Synchronized fun check(): SteamOutcome = if (closed || !preferences.active) SteamOutcome("disabled") else
        cdp.probe().let { SteamOutcome(it.state,it.detail) }

    fun capturePriceTrace(): String = synchronized(pageLock) {
        recoveryLog?.auxiliary("manual_price_trace", ::readPriceTrace) ?: readPriceTrace()
    }

    private fun readPriceTrace(): String {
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
        val token = launchToken ?: return "disabled"
        if (!allowed(token)) return "disabled"
        if (restart && prepareUntil > nowMs() && launchedSteam != null && launchedSteam == host.launchedClient())
            return "starting"
        recovery.interrupt("manual_launch")
        recoveryLog?.record(0, "manual", if (restart) "restart_request" else "launch_request")
        val allowed = { allowed(token) }
        val state = host.withLaunchLock {
            if (restart) {
                val probe = cdp.probe()
                if (probe.state == "debug_port_missing") host.restartWithDebugging(allowed)
                else if (probe.state == "connected" || probe.state == "no_public_app") "already_available"
                else probe.state
            } else host.startWithDebugging(allowed)
        } ?: "launch_cancelled"
        if (state == "starting") {
            recordLaunch(if (restart) "confirmed_restart" else "user_button")
            wakeups.trySend("after_launch")
        }
        return state
    }

    private fun recordLaunch(method: String) {
        launchedSteam = host.launchedClient()
        recovery.launched(launchedSteam, method == "automatic_restart")
        launchMethod = method
        recoveryLog?.record(recoveryTrace?.id ?: 0, "launch", method, "PASS", "pid" to (launchedSteam?.pid ?: -1L))
        prepareUntil = nowMs() + 8_000 // exit ownership and duplicate manual launch only
        fastPollUntil = nowMs() + 20_000
        rapidPollUntil = nowMs() + 3_000
        resetConnection()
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

    // The watcher is independent of page IO, exchange rates, presentation and hotkeys.
    suspend fun watch() = kotlinx.coroutines.coroutineScope {
        val events = launch(kotlinx.coroutines.Dispatchers.IO) {
            while (isActive && preferences.active && !closed && launchToken != null) {
                try {
                    host.watchChanges { if (isActive) wakeups.trySend("active_process_change") }
                    break
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val code = (failure as? com.sun.jna.platform.win32.Win32Exception)?.errorCode ?: 0
                    recoveryLog?.record(0, "start_source", "registry_unavailable", "UNKNOWN", "win32" to code.toLong())
                    kotlinx.coroutines.delay(30_000)
                } catch (_: LinkageError) {
                    recoveryLog?.record(0, "start_source", "registry_unsupported", "UNKNOWN")
                    break
                }
            }
        }
        try {
            var delayMs = 0L
            var wake = "startup"
            var lastWait: String? = null
            while (isActive && !closed && launchToken != null) {
                val result = monitor(wake, delayMs)
                if (!preferences.active || closed || launchToken == null) break
                delayMs = nextDelay(result.state)
                val wait = when {
                    delayMs == 0L -> "immediate_probe"
                    delayMs == 100L && result.state == "starting" -> "rapid_tcp_poll"
                    result.state == "debug_port_missing" -> recovery.diagnostic()
                    else -> safeSteamState(result.state)
                }
                if (wait != lastWait) recoveryLog?.schedulerWait(wait, delayMs)
                lastWait = wait
                wake = if (delayMs == 0L) "after_launch" else
                    kotlinx.coroutines.withTimeoutOrNull(delayMs) { wakeups.receive() } ?: "timer"
            }
        } finally { events.cancel() }
    }

    internal fun nextDelay(state: String): Long = when {
        state == "starting" && currentProbe == null -> 0L
        state == "starting" && nowMs() < rapidPollUntil && lastHint?.isEmpty() == true -> 100L
        awaitingPort() -> 500L
        state == "steam_not_running" || state == "not_installed" -> 500L
        state == "debug_port_missing" && !recovery.observing -> 500L
        // An early wake must not push the next stability observation out by a full tick.
        state == "debug_port_missing" -> (nextSample - nowMs()).coerceIn(1L, 1_000L)
        else -> 1_000L
    }

    private fun awaitingPort() = nowMs() < fastPollUntil

    // Synchronous entry for explicit cleanup and deterministic tests.
    fun cycle(trigger: String = "direct", plannedDelayMs: Long = 0, dispatchMs: Long = 0): SteamOutcome {
        val outcome = monitor(trigger, plannedDelayMs, dispatchMs)
        return renderPrices() ?: outcome
    }

    internal fun monitor(trigger: String, plannedDelayMs: Long = 0, dispatchMs: Long = 0): SteamOutcome {
        val requested = System.nanoTime()
        synchronized(this) {
            val trace = recoveryLog?.begin(trigger, requested, plannedDelayMs, dispatchMs) ?: return cycleLocked(trigger)
            RecoveryTrace.scope.set(trace)
            try {
                return cycleLocked(trigger).also(trace::finish)
            } finally { RecoveryTrace.scope.remove() }
        }
    }

    private fun resetConnection() {
        currentProbe = null
        refreshRequested = null
        pageGeneration++
        cdp.disconnect()
    }

    private fun cycleLocked(trigger: String): SteamOutcome {
        val trace = recoveryTrace
        val prefs = preferences
        val start = System.nanoTime()
        fun elapsed() = (System.nanoTime() - start) / 1_000_000
        val answer = runCatching {
            if (closed || !prefs.active) {
                trace?.event("permission", if (closed) "closed" else "disabled", "SKIPPED")
                return@runCatching cleanup()
            }
            val token = launchToken ?: return@runCatching SteamOutcome("idle")
            if (sampledToken !== token) {
                recovery.interrupt("permission_changed")
                currentProbe = null
                observedClient = null
                sampledToken = token
            }
            val now = nowMs()
            val old = currentProbe
            val client = old?.debugClient
            val same = client != null && host.stillRunning(client) && old.debugHelper?.let(host::stillRunning) != false
            val notified = trigger == "active_process_change"
            val presence = if (same && !notified) SteamPresence(true, client)
                else discovery.discover(now, notified || client != null || old == null && trigger == "startup")
            if (notified || observedClient != presence.client)
                trace?.event("discovery", if (notified) "registry_wake" else "instance_change", "PASS",
                    "durationMs" to elapsed())
            val instance = presence.client
            val replaced = observedClient != instance
            val previous = observedClient
            observedClient = instance
            trace?.log?.presence(trace.id, presence.running)
            if (!presence.running) {
                if (presence.sampled) recovery.absent()
                if (old != null) resetConnection()
                lastHint = null
                if (now >= nextInstallCheck || probeIntervalSeconds == 0L || old != null) {
                    installed = host.paths().isNotEmpty()
                    nextInstallCheck = now + 30_000
                }
                return@runCatching SteamOutcome(if (installed) "steam_not_running" else "not_installed",
                    "discoveryMs=${elapsed()}")
            }
            val hintAt = System.nanoTime()
            val hint = cdp.listenerHint()
            val hintUs = (System.nanoTime() - hintAt) / 1000
            val changed = hint != lastHint || (client != null && !same) || replaced
            if (replaced && instance != null) {
                trace?.log?.process(trace.id, false, instance.pid, instance.start.toEpochMilli())
                if (previous != null) trace?.event("changed", "client_identity")
            }
            if (changed || old == null) {
                trace?.event("listener_hint", when {
                    hint == null -> "unavailable"
                    hint.isEmpty() -> "port_absent"
                    else -> "port_present"
                }, if (hint == null) "UNKNOWN" else "PASS", "discoveryMs" to elapsed(), "durationUs" to hintUs)
                if (changed && old != null) {
                    resetConnection()
                    recovery.interrupt("listener_or_process_changed")
                }
            }
            lastHint = hint
            val missing = old?.state == "debug_port_missing"
            val refresh = old != null && refreshRequested === old
            // A registry write can bring login forward even without a native TCP hint.
            // Coalesce bursts when the fallback incurs a full netstat invocation.
            val noticeProbe = notified && !recovery.observing && (hint != null || now >= nextNoticeProbe)
            val sampleDue = now >= nextSample || noticeProbe
            if (missing && noticeProbe && hint == null) nextNoticeProbe = now + 450L
            val due = old == null || changed || refresh || now >= nextProbe || old.state == "steam_not_running" ||
                (recovery.needsConfirmation && now >= nextSample) ||
                (missing && hint == null && sampleDue)
            val detected = elapsed()
            val probe = if (due) {
                trace?.log?.discovery(trace.id)
                startup = timedSteamCheck("startup_registration") { host.startupRegistration() }
                val checked = timedSteamCheck("cdp_probe") { cdp.probe() }
                val fresh = if (checked.state == "debug_port_missing" && hint?.isNotEmpty() == true) {
                    trace?.event("listener_hint", "conflicting_listener", "UNKNOWN")
                    SteamProbe("diagnostic_command_failed")
                } else checked
                trace?.log?.probe(trace.id, fresh, elapsed() - detected)
                nextProbe = nowMs() + minOf(probeIntervalSeconds * 1000, when (fresh.state) {
                    "process_info_unavailable", "steam_parent_unconfirmed", "debug_flag_unconfirmed" ->
                        if (awaitingPort()) 1_000L else 8_000L
                    "cdp_unavailable", "cdp_incompatible_response" -> if (awaitingPort()) 500L else 1_500L
                    "connection_lost", "diagnostic_command_failed" -> 1_500L
                    "no_public_app" -> 3_000L
                    else -> 8_000L
                })
                if (fresh.pages.isEmpty() && old?.pages?.isNotEmpty() == true) resetConnection()
                fresh
            } else {
                trace?.event("probe", "cached", "SKIPPED", "remainingMs" to nextProbe - now)
                checkNotNull(old)
            }
            // A fresh negative TCP snapshot can advance observation, never authorize
            // shutdown. The final gate always re-reads the authoritative listener.
            if (due || (missing && hint?.isEmpty() == true && sampleDue)) {
                if (probe.state == "connected" || probe.state == "no_public_app") fastPollUntil = Long.MIN_VALUE
                val result = recovery.observe(probe, host, cdp) { allowed(token) }
                val sampled = nowMs()
                nextSample = when {
                    recovery.observing -> recovery.nextObservation(sampled)
                    awaitingPort() -> sampled + 450L
                    else -> sampled + 900L
                }
                if (result != null) {
                    currentProbe = null
                    if (result == "starting") recordLaunch("automatic_restart")
                    if (!allowed(token)) return@runCatching cleanup()
                    return@runCatching SteamOutcome(result, "recovery=$result")
                }
                if (!allowed(token)) return@runCatching cleanup()
            }
            if (due) {
                pageCycle = trace?.id ?: 0
                refreshRequested = null
                currentProbe = probe.copy(detail = probe.detail +
                    "\ndiscoveryMs=$detected probeMs=${elapsed()-detected}")
            }
            val info = if (probe.state == "debug_port_missing") "\nrecovery=" + recovery.diagnostic() else ""
            SteamOutcome(if (awaitingPort() && probe.state == "debug_port_missing") "starting" else probe.state,
                currentProbe!!.detail + info)
        }.getOrElse {
            trace?.event("cycle_error", steamFailure(it), "UNKNOWN", "durationMs" to elapsed())
            recovery.interrupt("cycle_error")
            resetConnection()
            SteamOutcome("connection_lost", it.javaClass.simpleName)
        }
        val result = describe(answer, elapsed())
        if (currentProbe?.pages.isNullOrEmpty()) status.value = result
        return result
    }

    private fun describe(answer: SteamOutcome, elapsed: Long): SteamOutcome {
        val prefs = preferences
        val detail = if (prefs.active && !closed) answer.detail +
            "\njar=$runtimeJar previous=${prefs.previous} pricesHidden=${pricesHidden.value}\nlastLaunch=$launchMethod\nwindowsStartupEntry=$startup"
            else answer.detail
        return answer.copy(detail = detail, durationMs = elapsed)
    }

    private fun refresh(probe: SteamProbe, reason: String) {
        if (currentProbe !== probe) return
        refreshRequested = probe
        wakeups.trySend(reason)
    }

    fun renderPrices(): SteamOutcome? = synchronized(pageLock) {
        val prefs = preferences
        val probe = currentProbe ?: return null
        if (!prefs.active || closed || launchToken == null || probe.pages.isEmpty() || refreshRequested === probe) return null
        if (renderGeneration != pageGeneration) {
            renderGeneration = pageGeneration
            if (scans.isNotEmpty()) recoveryLog?.record(pageCycle,"price_cancel","connection_changed","SKIPPED")
            scans.clear()
            visited.clear()
            documentReports.clear()
            hiddenCleanup.clear()
            connected = false
            conversionLogged = false
        }
        val cycle = pageCycle
        val start = System.nanoTime()
        fun elapsed() = (System.nanoTime() - start) / 1_000_000
        val result = runCatching {
            val connectMs = elapsed()
            if (!connected || lastOwner != probe.target?.pid) sessions++
            lastOwner = probe.target?.pid
            connected=true
            if (pricesHidden.value) {
                scans.clear()
                val pages = probe.pages.toSet()
                hiddenCleanup.retainAll(pages)
                visited.retainAll(pages)
                documentReports.clear()
                for (page in pages - hiddenCleanup) {
                    when (cdp.evaluate(page, "remove").get("state")?.asString) {
                        "removed" -> { hiddenCleanup.add(page); visited.remove(page) }
                        "page_changed" -> refresh(probe, "navigation")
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
            var morePrices=false
            val details = mutableListOf<String>()
            val present = probe.pages.toSet()
            visited.retainAll(present)
            documentReports.keys.retainAll(present)
            scans.keys.retainAll(present)
            fun stale() = closed || currentProbe !== probe || launchToken == null || pricesHidden.value ||
                preferences !== prefs || controller.rates.value.snapshot != snapshot || controller.settings.value.language != language
            for ((index,page) in probe.pages.withIndex()) {
                if (stale()) break
                val inspectStart = elapsed()
                val observed=cdp.evaluate(page,"inspect",
                    listOf(documentRevision,prefs.previous.toString(),(index==0 && revision==lastRevision && probe.pages.size==1).toString(),
                        prefs.fullPage.toString()))
                val pageState=observed.get("state")?.asString
                if (pageState=="page_changed") {
                    scans.remove(page)
                    recoveryLog?.record(cycle,"price_cancel","navigation","SKIPPED")
                    refresh(probe, "navigation")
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
                val build = observed.get("scriptBuild")?.asString?.takeIf { it == STEAM_PRICE_SCRIPT } ?: "unknown"
                val retired = observed.get("retired")?.asInt?.coerceIn(0, 9) ?: 0
                val heading = "page${index+1} kind=$kind generation=$tag ready=$readiness reason=$reason script=$build retired=$retired"
                if (documentReports[page]?.doc != doc && documentReports.remove(page) != null) {
                    scans.remove(page)
                    recoveryLog?.record(cycle,"price_document","changed")
                }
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
                if (scans[page]?.revision != documentRevision && scans.remove(page) != null)
                    recoveryLog?.record(cycle,"price_cancel","revision","SKIPPED")
                val totals=scans.getOrPut(page) {
                    if (reason=="document" || reason=="settings") recoveryLog?.record(cycle,"price_scan_start",reason,
                        "PASS","inspectMs" to inspectMs)
                    PriceScan(documentRevision,reason,start+inspectStart*1_000_000)
                }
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
                            addProperty("label",price.label(symbol,locale))
                        })
                    }
                }
                if (stale()) {
                    scans.remove(page)
                    recoveryLog?.record(cycle,"price_cancel","stale_batch","SKIPPED")
                    break
                }
                val insertStart = System.nanoTime()
                val result=cdp.evaluate(page,"insert",listOf(doc,rows.toString(),
                    prefs.placement.wire,prefs.size,prefs.priceColor,
                    observed.get("ticket")?.asString.orEmpty().take(36)))
                if (result.get("state")?.asString=="page_changed") {
                    scans.remove(page)
                    recoveryLog?.record(cycle,"price_cancel","navigation","SKIPPED")
                    refresh(probe, "navigation")
                    navigated=true
                    documentReports.remove(page)
                    details += "page${index+1} state=page_changed"
                    continue
                }
                val insertUs=(System.nanoTime()-insertStart)/1000
                val retained=result.get("shown")?.asInt ?: 0
                val visible=result.get("visible")?.asInt ?: retained
                val more=prefs.fullPage && result.get("more")?.asBoolean==true
                morePrices=morePrices || more
                totals.operations+=2
                totals.found+=found
                totals.processed+=rows.size()
                totals.updated+=result.get("updated")?.asInt ?: 0
                totals.skipped+=found-rows.size() + (domSkips?.entrySet()?.sumOf { it.value.asInt } ?: 0) +
                    listOf("hidden","containerMissing","insertFailed","changed","clipped","overlap").sumOf { result.get(it)?.asInt ?: 0 }
                if (!more) {
                    scans.remove(page)
                    val now=System.nanoTime()
                    if (totals.reason in setOf("document","settings") || now-lastMetric>=5_000_000_000L) {
                        lastMetric=now
                        recoveryLog?.record(cycle,"price_scan",totals.reason,"PASS","durationMs" to (now-totals.started)/1_000_000,
                            "found" to totals.found,"processed" to totals.processed,"updated" to totals.updated,
                            "skipped" to totals.skipped,"cdpOps" to totals.operations)
                    }
                }
                if (retained > 0 && !conversionLogged && currentProbe === probe) {
                    recoveryLog?.record(cycle, "price_conversion", if(prefs.fullPage) "first_rendered" else "first_visible", "PASS",
                        "durationMs" to elapsed(), "visible" to visible.toLong(), "retained" to retained.toLong())
                    conversionLogged = true
                }
                val batch="found=$found fallback=$fallback invalidAmount=$invalidAmount converted=${rows.size()} visible=$visible "+
                    "unknown=$unknown ambiguous=$ambiguous sameCurrency=$same missingRate=$noRate cacheHits=$cacheHits "+
                    listOf("outsideArea","excluded","hidden","inactive","offscreen","clipped","unreadable","duplicate").joinToString(" ") { key ->
                        "source.$key=${domSkips?.get(key)?.asInt ?: 0}"
                    }+" placement.retained=$retained "+
                    listOf("inserted","created","updated","hidden","containerMissing","insertFailed","changed","clipped","overlap","removed").joinToString(" ") { key ->
                        "placement.$key=${result.get(key)?.asInt ?: 0}"
                    }+" eventMs=$eventMs inspectMs=$inspectMs recognizeUs=${recognizeNs/1000} convertUs=${convertNs/1000} insertUs=$insertUs"
                val processedAt=if (retained>0) java.time.Instant.now().toString() else documentReports[page]?.processedAt
                documentReports[page]=DocumentReport(doc,scanText,batch,processedAt,cacheHitsById)
                details += "$heading state=batch filtered=$found"
                details += scanText
                details += "lastProcessedAt=${processedAt ?: "-"} lastBatch=$batch"
            }
            lastRevision=revision
            SteamOutcome(when {navigated -> "page_changed"; ready>0 -> "connected"; else -> "no_public_app"},
                probe.detail+"\nsessions=$sessions pages=${probe.pages.size} batches=$batches\n"+
                    details.joinToString("\n")+"\nsource=${snapshot?.sourceId ?: "offline"} connectMs=$connectMs processingMs=${elapsed()-connectMs}",
                morePrices=morePrices && !navigated)
        }.getOrElse {
            scans.clear()
            recoveryLog?.record(cycle, "page_error", steamFailure(it), "UNKNOWN", "durationMs" to elapsed())
            refresh(probe, "page_error")
            SteamOutcome("connection_lost", it.javaClass.simpleName)
        }
        describe(result, elapsed()).also { if (currentProbe === probe) status.value = it }
    }

    private fun cleanup(): SteamOutcome = synchronized(pageLock) {
        recovery.interrupt(if (closed) "closed" else if (!preferences.active) "disabled" else "cleanup")
        connected=false
        currentProbe=null
        refreshRequested=null
        documentReports.clear()
        scans.clear()
        hiddenCleanup.clear()
        priceCache.clear()
        priceContext=null
        var failed=0
        for(page in visited) if (runCatching { cdp.evaluate(page,"remove").get("state")?.asString }.getOrNull() != "removed") failed++
        visited.clear()
        cdp.disconnect()
        return SteamOutcome(if(failed==0) "disabled" else "disabled_cleanup_pending")
    }
    fun close() {
        closed=true
        pauseLaunches()
        try {
            synchronized(this) { cleanup() }
        }
        finally {
            recoveryLog?.record(0, "mechanism", "stopped")
            recoveryLog?.close()
        }
    }
}
