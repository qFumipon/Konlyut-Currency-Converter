package com.maxim.currency.desktop

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.CurrencyExchange
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.maxim.currency.data.*
import com.maxim.currency.domain.*
import com.maxim.currency.desktop.steam.SteamExperiment
import com.maxim.currency.desktop.steam.SteamOutcome
import com.maxim.currency.desktop.steam.SteamPreferences
import com.maxim.currency.desktop.steam.SteamStopPlan
import com.maxim.currency.desktop.steam.SteamStopState
import com.maxim.currency.desktop.steam.steamCurrencyLabel
import com.maxim.currency.desktop.steam.validSteamColor
import com.maxim.currency.desktop.steam.DEFAULT_STEAM_SHORTCUT
import com.maxim.currency.desktop.steam.migrateSteamShortcut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.Frame
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.KeyEvent as AwtKeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.MouseInfo
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.nio.file.Files
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

internal enum class Screen { HOME, SETTINGS, CURRENCIES, RATES, APPEARANCE, TEXT_CONVERSION, REMEMBERED, STEAM, ABOUT }

private data class ExternalResult(val amount: BigDecimal, val code: String, val values: List<Pair<String, String>>)
private data class CurrencyChoice(val amount: BigDecimal, val token: String, val codes: List<String>)
private data class TextConversionDiagnostic(val method: String, val outcome: String,
    val durationMs: Long, val details: String = "")

fun main() = launchDesktop { SteamExperiment(it) }

internal fun launchDesktop(createSteam: (DesktopController) -> SteamExperiment) {
    val instance = DesktopSingleInstance()
    if (!instance.acquired) { instance.notifyExisting(); instance.close(); return }
    try { application {
    val controller = remember { DesktopController() }
    val steamExperiment = remember(controller) { createSteam(controller) }
    var screen by remember { mutableStateOf(if (SteamBuild.testOption("SECOND_MONITOR") == "1")
        runCatching { Screen.valueOf(SteamBuild.testOption("SCREEN") ?: "HOME") }.getOrDefault(Screen.HOME)
        else Screen.HOME) }
    val settings by controller.settings.collectAsState()
    val input by controller.input.collectAsState()
    val rates by controller.rates.collectAsState()
    val options by steamExperiment.config.collectAsState()
    val hidden by steamExperiment.pricesHidden.collectAsState()
    var steamPaused by remember { mutableStateOf(false) }
    LaunchedEffect(options, rates.snapshot, hidden, steamPaused) {
        if (steamPaused) return@LaunchedEffect
        var pause = 5_000L
        do {
            val result = withContext(Dispatchers.IO) { steamExperiment.cycle() }
            if (!options.active) break
            pause = when (result.state) {
                "connected", "page_changed" -> 75L
                "prices_hidden" -> 2_000L
                "steam_exiting", "starting", "no_public_app" -> 3_000L
                "steam_not_running", "not_installed" -> 15_000L
                else -> (pause * 2).coerceAtMost(60_000L)
            }
            delay(pause)
        } while (true)
    }
    DisposableEffect(steamExperiment) { onDispose { steamExperiment.close() } }
    val desktop by controller.desktop.collectAsState()
    var nativeWindow by remember { mutableStateOf<java.awt.Window?>(null) }
    var popupWindow by remember { mutableStateOf<java.awt.Window?>(null) }
    var editorEscape by remember { mutableStateOf<(() -> Unit)?>(null) }
    SideEffect {
        instance.onOpen = { nativeWindow?.isVisible = true; nativeWindow?.toFront() }
    }
    var shortcutError by remember { mutableStateOf<String?>(null) }
    var externalError by remember { mutableStateOf<String?>(null) }
    var popup by remember { mutableStateOf<ExternalResult?>(
        if (SteamBuild.testOption("SECOND_MONITOR") == "1" &&
            SteamBuild.testOption("POPUP") == "1")
            ExternalResult(BigDecimal("218.0808"), "RUB", listOf("USD" to "2,63", "EUR" to "2,42",
                "RUB" to "218,08", "KZT" to "1 201,56")) else null) }
    var trayIcon by remember { mutableStateOf<TrayIcon?>(null) }
    val conversionGeneration = remember { ConversionRequestGate() }
    val updateService = remember { DesktopUpdates(SteamBuild.distribution) }
    val appScope = rememberCoroutineScope()
    var updateRelease by remember { mutableStateOf<ProductRelease?>(null) }
    var updateStatus by remember { mutableStateOf("") }
    var checkingUpdate by remember { mutableStateOf(false) }
    var exiting by remember { mutableStateOf(false) }
    var stopDialog by remember { mutableStateOf<SteamStopPlan?>(null) }
    var stopError by remember { mutableStateOf<String?>(null) }
    var stopForExit by remember { mutableStateOf(false) }
    var checkingSteamExit by remember { mutableStateOf(false) }
    var residualSteam by remember { mutableStateOf(false) }
    var acceptSteamRisk by remember { mutableStateOf(false) }

    fun showMainWindow() {
        (nativeWindow as? Frame)?.let { it.extendedState = it.extendedState and Frame.ICONIFIED.inv() }
        nativeWindow?.let { it.isVisible = true; it.toFront(); it.requestFocus() }
    }

    LaunchedEffect(steamExperiment) {
        if (steamExperiment.shouldCheckRemainingSessionAtStartup) {
            residualSteam = withContext(Dispatchers.IO) { steamExperiment.debugSessionRemaining() }
        }
    }

    fun finishExit() {
        steamPaused = true
        exiting = true
        appScope.launch {
            try { withContext(Dispatchers.IO) { steamExperiment.close() } }
            finally { exitApplication() }
        }
    }

    fun stopSteam(plan: SteamStopPlan, confirmed: Boolean) {
        steamPaused = true
        checkingSteamExit = true
        stopDialog = null
        appScope.launch {
            val result = withContext(Dispatchers.IO) { steamExperiment.stopSteam(plan, confirmed) }
            checkingSteamExit = false
            if (result == "steam_stopped") {
                residualSteam = false
                if (stopForExit) finishExit() else steamPaused = false
            } else {
                stopError = result
                showMainWindow()
            }
        }
    }

    fun prepareSteamStop(onExit: Boolean) {
        if (exiting || checkingSteamExit || stopDialog != null || stopError != null) return
        stopForExit = onExit
        checkingSteamExit = true
        appScope.launch {
            val plan = withContext(Dispatchers.IO) {
                if (!onExit) steamExperiment.cycle()
                // A clean profile has no Konlyut Steam session to manage.
                if (onExit && !options.acceptedWarning && !steamExperiment.shouldCheckRemainingSessionAtStartup)
                    SteamStopPlan(SteamStopState.NONE)
                else steamExperiment.stopPlan(onExit)
            }
            checkingSteamExit = false
            when (plan.state) {
                SteamStopState.NONE -> if (onExit) finishExit()
                SteamStopState.AUTOMATIC -> stopSteam(plan, false)
                else -> { stopDialog = plan; showMainWindow() }
            }
        }
    }

    fun quit() = prepareSteamStop(true)
    fun dismissSteamStop() {
        stopDialog = null
        stopError = null
        steamPaused = false
    }
    fun checkUpdates() {
        if (checkingUpdate) return
        checkingUpdate = true
        updateStatus = tr(settings.language == "ru" || settings.language == "system" && Locale.getDefault().language == "ru",
            "Проверка обновлений…", "Checking for updates…")
        appScope.launch {
            runCatching { updateService.latest() }.onSuccess { release ->
                updateRelease = release
                controller.edit { it.copy(lastUpdateCheck = Instant.now().epochSecond) }
                updateStatus = ""
            }.onFailure { updateStatus = tr(settings.language == "ru" || settings.language == "system" && Locale.getDefault().language == "ru",
                "Не удалось проверить релиз GitHub: ", "Could not check GitHub release: ") +
                (it.message ?: it.javaClass.simpleName).take(100) }
            checkingUpdate = false
        }
    }
    LaunchedEffect(settings.updateMode) {
        if (!SteamBuild.experimental && !SteamBuild.integratedTest && settings.updateMode == "auto" && (settings.lastUpdateCheck == 0L ||
            Instant.now().epochSecond - settings.lastUpdateCheck >= 86_400)) checkUpdates()
    }
    val conversionHistory = remember { mutableStateListOf<TextConversionDiagnostic>() }
    var pendingCurrency by remember { mutableStateOf<CurrencyChoice?>(null) }
    var popupChoice by remember { mutableStateOf<CurrencyChoice?>(
        if (SteamBuild.testOption("SECOND_MONITOR") == "1" &&
            SteamBuild.testOption("CHOICE") == "1")
            CurrencyChoice(BigDecimal("25999"), "руб.", listOf("BYN", "RUB")) else null) }
    var shortcutScreen by remember { mutableStateOf<Screen?>(null) }
    val capturingShortcut = shortcutScreen != null
    var steamShortcutError by remember { mutableStateOf<String?>(null) }
    var steamShortcutRegistered by remember { mutableStateOf(false) }
    var steamShortcutMigrationBlocked by remember { mutableStateOf(false) }
    val shortcutCapture = remember { ShortcutCapture() }
    var pendingShortcutWarning by remember { mutableStateOf<String?>(null) }
    fun conversionError(reason: String) {
        val isRussian = settings.language == "ru" || settings.language == "system" && Locale.getDefault().language == "ru"
        fun detail(code: String): String = when (code) {
            "uia_no_text_pattern" -> tr(isRussian, "UI Automation: TextPattern недоступен", "UI Automation: TextPattern unavailable")
            "uia_empty_selection" -> tr(isRussian, "UI Automation: выделение пустое", "UI Automation: empty selection")
            "uia_element_error", "uia_focus_error" -> tr(isRussian, "UI Automation: ошибка элемента", "UI Automation: element error")
            "clipboard_has_non_text_data" -> tr(isRussian, "Буфер содержит изображения или файлы; копирование пропущено для их сохранности", "Clipboard has images or files; copy skipped to preserve them")
            "clipboard_format_not_reproducible" -> tr(isRussian, "Формат буфера нельзя безопасно восстановить", "Clipboard format cannot be safely restored")
            "clipboard_changed_during_backup", "clipboard_changed_before_copy" -> tr(isRussian,
                "Буфер изменился во время подготовки; копирование отменено", "Clipboard changed while preparing; copy cancelled")
            "copied_without_text" -> tr(isRussian, "Ctrl+C изменил буфер, но текст не получен", "Ctrl+C changed the clipboard, but no text was available")
            "selection_not_copied" -> tr(isRussian, "Ctrl+C не изменил буфер", "Ctrl+C did not change the clipboard")
            "shortcut_keys_held" -> tr(isRussian, "Клавиши сочетания не отпущены вовремя", "Shortcut keys were not released in time")
            "foreground_changed", "own_window_focused" -> tr(isRussian, "Активное окно изменилось", "Foreground window changed")
            else -> code
        }
        val message = when (reason) {
            "selection_empty", "selection_not_copied" -> tr(russian = settings.language == "ru" || settings.language == "system" && Locale.getDefault().language == "ru",
                "Выделение отсутствует или не скопировано", "No selection was copied")
            "currency_missing" -> tr(settings.language == "ru" || settings.language == "system" && Locale.getDefault().language == "ru",
                "Валюта не распознана", "Currency was not recognized")
            "amount_missing" -> tr(settings.language == "ru" || settings.language == "system" && Locale.getDefault().language == "ru",
                "Денежная сумма не найдена", "No monetary amount found")
            "ambiguous" -> tr(settings.language == "ru" || settings.language == "system" && Locale.getDefault().language == "ru",
                "Выделение содержит несколько сумм или вариантов значения", "Selection contains multiple amounts or values")
            "rates_missing" -> tr(settings.language == "ru" || settings.language == "system" && Locale.getDefault().language == "ru",
                "Курс валюты недоступен", "Exchange rate is unavailable")
            "system_error", "selection_system_error", "clipboard_error", "uia_focus_error" -> tr(settings.language == "ru" || settings.language == "system" && Locale.getDefault().language == "ru",
                "Системная ошибка чтения выделения", "System error while reading selection")
            else -> if (reason.contains(',')) reason.split(',').joinToString("; ", transform = ::detail)
                else tr(isRussian, "Не удалось получить выделенный текст: ", "Could not read selection: ") + detail(reason)
        }
        externalError = message
        if (trayIcon != null) trayIcon?.displayMessage("Konlyut", message, TrayIcon.MessageType.WARNING)
        else { nativeWindow?.isVisible = true; nativeWindow?.toFront() }
    }
    fun presentExternal(amount: BigDecimal, code: String) {
        val ratesNow = controller.rates.value.snapshot?.rates.orEmpty()
        val language = controller.settings.value.language
        val localeNow = if (language == "ru" || language == "system" && Locale.getDefault().language == "ru")
            Locale.forLanguageTag("ru-RU") else Locale.US
        val values = controller.settings.value.selected.mapNotNull { target ->
            Conversion.convert(amount, code, target, ratesNow)?.let {
                target to displayAmount(it, localeNow)
            }
        }
        if (controller.rates.value.snapshot == null || values.none { it.first != code }) {
            conversionError("rates_missing")
            return
        }
        if (controller.settings.value.processMode == "main") {
            if (controller.applyRecognized(amount, code)) {
                nativeWindow?.isVisible = true; nativeWindow?.toFront(); screen = Screen.HOME
            }
        } else { popupChoice = null; popup = ExternalResult(amount, code, values) }
        externalError = null
    }
    val hotkey = remember { GlobalHotkey {
        val generation = conversionGeneration.begin()
        popup = null
        popupChoice = null
        pendingCurrency = null
        controller.scope.launch {
            val started = System.nanoTime()
            val selection = WindowsIntegration.selectedText(controller.desktop.value.hotkey)
            val text = selection.text
            val matches = text?.let { controller.recognition.recognize(it, controller.catalogByCode.keys) }.orEmpty()
            val money = matches.singleOrNull()?.money
            val amount = money?.amounts?.singleOrNull()
            val code = money?.let { CurrencyPreferences.resolve(controller.settings.value.currencyPreferences,
                controller.settings.value.currencyPreferenceGroups, it.token, it.currencies, controller.aliases) }
            SwingUtilities.invokeLater {
                if (!conversionGeneration.isCurrent(generation)) return@invokeLater
                val reason = when {
                    text == null -> selection.reason ?: "selection_empty"
                    matches.isEmpty() -> "amount_missing"
                    matches.size != 1 || amount == null -> "ambiguous"
                    money!!.currencies.isEmpty() -> "currency_missing"
                    else -> "ok"
                }
                conversionHistory.add(TextConversionDiagnostic(selection.method ?: "none", reason,
                    (System.nanoTime() - started) / 1_000_000, selection.diagnostics))
                if (conversionHistory.size > 20) conversionHistory.removeAt(0)
                if (reason != "ok") {
                    conversionError(reason)
                } else if (code != null) presentExternal(amount!!, code)
                else if (money!!.currencies.size > 1) {
                    val choice = CurrencyChoice(amount!!, money.token, money.currencies)
                    if (controller.settings.value.processMode == "popup") popupChoice = choice
                    else { pendingCurrency = choice; nativeWindow?.isVisible = true; nativeWindow?.toFront() }
                } else conversionError("currency_missing")
            }
        }
    } }
    val steamHotkey = remember(steamExperiment) { GlobalHotkey(steamExperiment::togglePrices) }
    fun finishShortcutCapture() {
        shortcutCapture.reset()
        shortcutScreen = null
        pendingShortcutWarning = null
    }
    fun restoreShortcuts(migrate: Boolean = false) {
        val text = controller.desktop.value
        shortcutError = hotkey.configure(text.hotkey.takeIf { text.hotkeyEnabled })
        val experiment = steamExperiment
        if (migrate) {
            val current = experiment.preferences
            val updated = migrateSteamShortcut(current, text, steamHotkey::configure)
            steamShortcutMigrationBlocked = updated.legacyShortcut
            experiment.configure(updated)
        }
        val steam = experiment.preferences
        steamShortcutError = if (conflictingShortcuts(steam.shortcut, steam.shortcutEnabled, text.hotkey, text.hotkeyEnabled)) {
            steamHotkey.configure(null)
            "Conflicting Konlyut shortcut"
        } else steamHotkey.configure(steam.shortcut.takeIf { steam.shortcutEnabled })
        steamShortcutRegistered = steam.shortcutEnabled && steamShortcutError == null
    }
    fun cancelShortcutCapture() {
        finishShortcutCapture()
        restoreShortcuts()
    }
    fun captureShortcut(enabled: Boolean) {
        if (!enabled) cancelShortcutCapture()
        else {
            shortcutError = null
            steamShortcutError = null
            pendingShortcutWarning = null
            shortcutCapture.reset()
            shortcutScreen = screen
            hotkey.close()
            steamHotkey.close()
            nativeWindow?.requestFocus()
        }
    }
    fun updateTextShortcut(label: String, enabled: Boolean) {
        val saved = controller.desktop.value
        val steam = steamExperiment.preferences
        val conflict = conflictingShortcuts(label, enabled, steam.shortcut, steam.shortcutEnabled)
        val error = if (conflict) "Conflicting Konlyut shortcut" else
            changeShortcut(saved, saved.copy(hotkey = label, hotkeyEnabled = enabled), hotkey::configure).error
        if (error == null) controller.editDesktop { it.copy(hotkey = label, hotkeyEnabled = enabled) }
        finishShortcutCapture()
        restoreShortcuts()
        if (error != null) shortcutError = error
    }
    fun updateSteamShortcut(label: String, enabled: Boolean, explicitChoice: Boolean = false) {
        val experiment = steamExperiment
        val saved = experiment.preferences
        val text = controller.desktop.value
        val error = if (conflictingShortcuts(label, enabled, text.hotkey, text.hotkeyEnabled)) "Conflicting Konlyut shortcut"
            else registerShortcutChange(saved.shortcut, saved.shortcutEnabled, label, enabled, steamHotkey::configure)
        if (error == null) {
            if (explicitChoice) steamShortcutMigrationBlocked = false
            experiment.configure(saved.copy(shortcut = label, shortcutEnabled = enabled,
                legacyShortcut = saved.legacyShortcut && !explicitChoice))
        }
        finishShortcutCapture()
        restoreShortcuts()
        if (error != null) steamShortcutError = error
    }
    fun assignShortcut(label: String) {
        if (shortcutScreen == Screen.STEAM) updateSteamShortcut(label, steamExperiment.preferences.shortcutEnabled, explicitChoice = true)
        else updateTextShortcut(label, controller.desktop.value.hotkeyEnabled)
    }
    fun enableShortcut(enabled: Boolean) = updateTextShortcut(controller.desktop.value.hotkey, enabled)
    val currentShortcutKey by rememberUpdatedState<(AwtKeyEvent) -> Boolean>({ event ->
        if (!capturingShortcut || pendingShortcutWarning != null) false
        else {
            shortcutCapture.accept(event)?.let { label ->
                if (Hotkey.needsTypingWarning(label)) pendingShortcutWarning = label
                else assignShortcut(label)
            }
            true
        }
    })
    DisposableEffect(hotkey, steamHotkey) { onDispose { hotkey.close(); steamHotkey.close() } }
    LaunchedEffect(hotkey, steamHotkey) { restoreShortcuts(migrate = true) }
    LaunchedEffect(screen) { if (shortcutScreen != null && shortcutScreen != screen) cancelShortcutCapture() }
    val russian = settings.language == "ru" || settings.language == "system" && Locale.getDefault().language == "ru"
    val locale = if (russian) Locale.forLanguageTag("ru-RU") else Locale.US
    var systemDark by remember { mutableStateOf(WindowsIntegration.systemDark()) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); systemDark = WindowsIntegration.systemDark() } }
    LaunchedEffect(desktop.autoStart) {
        if (desktop.autoStart && !SteamBuild.portable) WindowsIntegration.setAutoStart(true)
    }
    val mode = if (SteamBuild.testOption("SECOND_MONITOR") == "1" &&
        SteamBuild.testOption("LIGHT") == "1") "light"
        else if (settings.presetId != "default" && settings.preset.mode != "system") settings.preset.mode else settings.theme
    val palette = DesktopPalette(settings.preset, if (mode == "system") systemDark else mode == "dark")
    var themeEditorActive by remember { mutableStateOf(false) }
    val savedBounds = remember {
        val graphics = GraphicsEnvironment.getLocalGraphicsEnvironment()
        val screens = graphics.screenDevices.filter {
            SteamBuild.testOption("SECOND_MONITOR") != "1" || it != graphics.defaultScreenDevice
        }
        validatedWindowBounds(controller.desktop.value, screens.map { workArea(it.defaultConfiguration) })
    }
    val currentPalette by rememberUpdatedState(palette)
    val initialCompactSize = remember { if (SteamBuild.testOption("SECOND_MONITOR") == "1" &&
        SteamBuild.testOption("NARROW") == "1") DpSize(500.dp, 500.dp)
        else savedBounds?.let { DpSize(it.width.dp, it.height.dp) } ?: fitWindow(null, 550, 532).first }
    val windowState = rememberWindowState(width = initialCompactSize.width,
        height = initialCompactSize.height,
        position = savedBounds?.let { WindowPosition(it.x.dp,it.y.dp) } ?: initialWindowPosition())
    val screenForBounds by rememberUpdatedState(screen)
    var compactSize by remember { mutableStateOf(initialCompactSize) }
    var compactPosition by remember { mutableStateOf(windowState.position) }
    var autoExpanded by remember { mutableStateOf(false) }
    var editorExpanded by remember { mutableStateOf(false) }
    var beforeEditor by remember { mutableStateOf(initialCompactSize) }
    var beforeEditorPosition by remember { mutableStateOf(windowState.position) }
    fun handleMainEscape(): Boolean {
        when (escapeAction(screen, capturingShortcut,
            pendingCurrency != null || pendingShortcutWarning != null, editorEscape != null)) {
            EscapeAction.NONE -> return false
            EscapeAction.CANCEL_SHORTCUT -> cancelShortcutCapture()
            EscapeAction.DISMISS_DIALOG -> {
                if (pendingShortcutWarning != null) cancelShortcutCapture() else pendingCurrency = null
            }
            EscapeAction.EDITOR_BACK -> editorEscape?.invoke() ?: run { screen = Screen.SETTINGS }
            EscapeAction.BACK_TO_SETTINGS -> screen = Screen.SETTINGS
            EscapeAction.BACK_HOME -> screen = Screen.HOME
        }
        return true
    }
    val currentMainEscape by rememberUpdatedState(::handleMainEscape)
    DisposableEffect(controller) { onDispose { controller.close() } }
    LaunchedEffect(controller) {
        while (true) { controller.refresh(); delay(15 * 60 * 1000L) }
    }
    Window(
        onCloseRequest = {
            if (desktop.minimizeToTray && SystemTray.isSupported()) nativeWindow?.isVisible = false
            else quit()
        },
        title = SteamBuild.productName,
        state = windowState,
        icon = painterResource("icon.png")
    ) {
        nativeWindow = window
        LaunchedEffect(screen, themeEditorActive, desktop.expandSettings, window) {
            delay(100)
            if (themeEditorActive && !editorExpanded) {
                beforeEditor = windowState.size
                beforeEditorPosition = windowState.position
                val fitted = fitWindow(window, 900, 610)
                windowState.size = fitted.first; windowState.position = fitted.second
                window.setSize(fitted.first.width.value.toInt(), fitted.first.height.value.toInt())
                editorExpanded = true
            } else if (!themeEditorActive && editorExpanded) {
                windowState.size = beforeEditor
                windowState.position = beforeEditorPosition
                window.setSize(beforeEditor.width.value.toInt(), beforeEditor.height.value.toInt())
                editorExpanded = false
            } else if (screen != Screen.HOME && desktop.expandSettings && !autoExpanded) {
                compactSize = windowState.size
                compactPosition = windowState.position
                val fitted = fitWindow(window, 900, 560)
                windowState.size = fitted.first; windowState.position = fitted.second
                window.setSize(fitted.first.width.value.toInt(), fitted.first.height.value.toInt())
                autoExpanded = true
            } else if ((screen == Screen.HOME || !desktop.expandSettings) && autoExpanded) {
                windowState.size = compactSize
                windowState.position = compactPosition
                window.setSize(compactSize.width.value.toInt(), compactSize.height.value.toInt())
                autoExpanded = false
            }
        }
        window.minimumSize = Dimension(500, 360)
        SideEffect { window.isAlwaysOnTop = false }
        DisposableEffect(window, russian) {
            val focusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
            val dispatcher = ScopedEscapeDispatcher({ window }, { popupWindow },
                { currentMainEscape() }, { popup = null; popupChoice = null; true },
                { currentShortcutKey(it) })
            val shortcutFocus = object : WindowAdapter() {
                override fun windowLostFocus(event: WindowEvent) { shortcutCapture.reset() }
            }
            window.addWindowFocusListener(shortcutFocus)
            focusManager.addKeyEventDispatcher(dispatcher)
            val listener = object : ComponentAdapter() {
                override fun componentMoved(event: ComponentEvent) = save()
                override fun componentResized(event: ComponentEvent) = save()
                private fun save() {
                    if (screenForBounds != Screen.HOME || autoExpanded || editorExpanded || window.extendedState != Frame.NORMAL) return
                    val b = window.bounds
                    controller.editDesktop { it.copy(x = b.x, y = b.y, width = b.width, height = b.height) }
                }
            }
            window.addComponentListener(listener)
            val menu = TrayMenu()
            fun restore(destination: Screen) {
                menu.close()
                screen = destination
                window.extendedState = window.extendedState and Frame.ICONIFIED.inv()
                window.isVisible = true
                window.toFront()
                window.requestFocus()
            }
            val tray = if (SystemTray.isSupported()) runCatching {
                val image = ImageIO.read(requireNotNull(javaClass.getResourceAsStream("/icon.png")))
                TrayIcon(image, "Konlyut").also { icon ->
                    icon.isImageAutoSize = true
                    icon.addMouseListener(object : MouseAdapter() {
                        override fun mouseReleased(event: MouseEvent) {
                            if (SwingUtilities.isRightMouseButton(event)) {
                                val pointer = MouseInfo.getPointerInfo() ?: return
                                menu.show(pointer.location, pointer.device.defaultConfiguration,
                                    currentPalette.preset, currentPalette.dark, russian,
                                    { restore(Screen.HOME) }, { restore(Screen.SETTINGS) }, ::quit)
                            } else if (SwingUtilities.isLeftMouseButton(event) && event.clickCount == 1) {
                                restore(Screen.HOME)
                            }
                        }
                    })
                    SystemTray.getSystemTray().add(icon)
                    trayIcon = icon
                }
            }.getOrNull() else null
            onDispose {
                focusManager.removeKeyEventDispatcher(dispatcher)
                window.removeWindowFocusListener(shortcutFocus)
                window.removeComponentListener(listener)
                menu.close()
                tray?.let { SystemTray.getSystemTray().remove(it) }
                trayIcon = null
            }
        }
        DesktopTheme(palette) {
            Box(Modifier.fillMaxSize().background(palette[ColorRole.MAIN]), contentAlignment = Alignment.TopCenter) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val settingsNarrow = maxWidth < 680.dp
                    val body: @Composable ColumnScope.() -> Unit = {
                        when (screen) {
                        Screen.HOME -> Home(controller, settings, input, rates, desktop, russian, locale, palette,
                            openSettings = { screen = Screen.SETTINGS })
                        Screen.SETTINGS -> SettingsScreen(controller, settings, rates, russian, locale, palette,
                            ratesOnly = false)
                        Screen.CURRENCIES -> CurrenciesScreen(controller, settings, rates, russian, palette,
                            back = { screen = Screen.SETTINGS })
                        Screen.RATES -> SettingsScreen(controller, settings, rates, russian, locale, palette,
                            ratesOnly = true)
                        Screen.APPEARANCE -> AppearanceScreen(controller, settings, russian, palette,
                            back = { screen = Screen.SETTINGS }, editorActive = { themeEditorActive = it },
                            onEditorEscape = { editorEscape = it })
                        Screen.TEXT_CONVERSION -> TextConversionScreen(controller, settings, desktop, russian,
                            palette, shortcutError, externalError, conversionHistory, capturingShortcut,
                            capture = ::captureShortcut, enableShortcut = ::enableShortcut,
                            resetShortcut = { assignShortcut(DesktopPreferences().hotkey) },
                            back = { screen = Screen.SETTINGS })
                        Screen.REMEMBERED -> RememberedCurrenciesScreen(controller, settings, russian, palette)
                        Screen.STEAM -> SteamScreen(steamExperiment, controller, russian, palette, appScope,
                            shortcutScreen == Screen.STEAM, steamShortcutError, steamShortcutRegistered,
                            steamShortcutMigrationBlocked, ::captureShortcut,
                            { enabled -> updateSteamShortcut(steamExperiment.preferences.shortcut, enabled) },
                            { updateSteamShortcut(DEFAULT_STEAM_SHORTCUT, steamExperiment.preferences.shortcutEnabled,
                                explicitChoice = true) }, { acceptSteamRisk = true }, {
                                steamExperiment.setEnabled(false)
                                prepareSteamStop(false)
                            }, checkingSteamExit || steamPaused, residualSteam)
                        Screen.ABOUT -> AboutScreen(controller, settings, russian, palette, updateService,
                            updateRelease, updateStatus, checkingUpdate, ::checkUpdates)
                        }
                    }
                    if (screen == Screen.HOME) Column(Modifier.fillMaxSize()
                        .padding(horizontal = 14.dp), content = body)
                    else Row(Modifier.fillMaxSize()) {
                        Box(Modifier.width(if (themeEditorActive) 0.dp else if (settingsNarrow) 58.dp else 230.dp)
                            .fillMaxHeight()) {
                            if (!themeEditorActive) SettingsNavigation(screen, russian, palette,
                                Modifier.fillMaxSize(), compact = settingsNarrow) { screen = it }
                        }
                        Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 12.dp), content = body)
                    }
                }
            }
            if (acceptSteamRisk) SteamRiskDialog(russian, options.closeSteamOnExit, {
                acceptSteamRisk = false
                if (!options.acceptedWarning) steamExperiment.setEnabled(false)
            }) { closeSteam ->
                steamExperiment.acceptWarning(closeSteam)
                acceptSteamRisk = false
            }
            val stopPlan = stopDialog
            if (stopPlan != null || stopError != null) SteamStopDialog(russian, stopPlan, stopError,
                stopForExit, ::dismissSteamStop, { if (stopForExit) finishExit() else dismissSteamStop() },
                { if (stopPlan != null) stopSteam(stopPlan, true) },
                disableReminderAndExit = {
                    runCatching { steamExperiment.configure(steamExperiment.preferences.copy(remindOnExit = false)) }
                        .onSuccess { finishExit() }.isSuccess
                })
            if (checkingSteamExit && steamPaused) AlertDialog(onDismissRequest = {},
                title = { Text(tr(russian, "Завершение Steam", "Closing Steam")) },
                text = { Text(tr(russian, "Ожидаем штатного завершения и проверяем отладочный порт.",
                    "Waiting for Steam to exit and checking the debugging port.")) }, confirmButton = {})

            pendingCurrency?.let { choice ->
                AlertDialog(onDismissRequest = { pendingCurrency = null },
                    containerColor = palette[ColorRole.DIALOG],
                    title = { Text(tr(russian, "Выберите валюту", "Choose currency")) },
                    text = { CurrencyChoiceContent(choice, controller, russian, locale, palette,
                        cancel = { pendingCurrency = null }, confirm = { code, remember, group ->
                            if (remember) controller.rememberCurrency(choice.token, code, group)
                            pendingCurrency = null; presentExternal(choice.amount, code)
                        }) }, confirmButton = {})
            }
            pendingShortcutWarning?.let { label ->
                AlertDialog(onDismissRequest = ::cancelShortcutCapture,
                    containerColor = palette[ColorRole.DIALOG],
                    title = { Text(tr(russian, "Одиночная клавиша", "Single key")) },
                    text = { Text(tr(russian,
                        "Клавиша $label может быть перехвачена Konlyut и недоступна для обычного ввода в других приложениях.",
                        "$label may be intercepted by Konlyut and unavailable for normal typing in other apps.")) },
                    confirmButton = { TextButton({ assignShortcut(label) }) {
                        Text(tr(russian, "Использовать", "Use key")) } },
                    dismissButton = { TextButton(::cancelShortcutCapture) {
                        Text(tr(russian, "Отмена", "Cancel")) } })
            }
        }
    }
    if (popup != null || popupChoice != null) {
        val result = popup
        val choice = popupChoice
        val popupState = rememberWindowState(width = 310.dp,
            height = if (choice != null) 390.dp else (104 + minOf(result?.values?.size ?: 0, 6) * 38).dp,
            position = popupPosition())
        LaunchedEffect(result?.values?.size, choice != null) {
            popupState.size = DpSize(310.dp, if (choice != null) 390.dp else
                (104 + minOf(result?.values?.size ?: 0, 6) * 38).dp)
        }
        Window(onCloseRequest = { popup = null; popupChoice = null }, title = "Konlyut", icon = painterResource("icon.png"),
            state = popupState,
            onPreviewKeyEvent = { event ->
                if (event.type == KeyEventType.KeyDown &&
                    (event.nativeKeyEvent as? AwtKeyEvent)?.keyCode == AwtKeyEvent.VK_ESCAPE) {
                    popup = null; popupChoice = null; true
                } else false
            }) {
            SideEffect { popupWindow = window }
            DisposableEffect(window) { onDispose { popupWindow = null } }
            SideEffect { window.setAutoRequestFocus(false); window.isAlwaysOnTop = true }
            DesktopTheme(palette) {
                if (choice != null) CurrencyChoiceContent(choice, controller, russian, locale, palette,
                    cancel = { popupChoice = null }, confirm = { code, remember, group ->
                        if (remember) controller.rememberCurrency(choice.token, code, group)
                        presentExternal(choice.amount, code)
                    })
                else if (result != null)
                Column(Modifier.fillMaxSize().background(palette[ColorRole.DIALOG])
                    .padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text("${EditableAmount.format(result.amount.toPlainString(), locale)} ${result.code}",
                        Modifier.fillMaxWidth().padding(bottom = 5.dp),
                        color = palette[ColorRole.DIALOG_TEXT], fontWeight = FontWeight.Bold)
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        items(result.values) { (code, value) ->
                        Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
                            controller.catalogByCode[code]?.let { FlagIcon(it, 22.dp) }
                            Text(code, Modifier.weight(1f).padding(start = 4.dp),
                                color = palette[ColorRole.DIALOG_TEXT])
                            TextButton({ writeClipboard(value) }) { Text(value) }
                        }
                        }
                    }
                }
            }
        }
    }
    } } finally { instance.close() }
}

internal fun shortcutLabel(event: AwtKeyEvent, winDown: Boolean = false): String? {
    val key = when (event.keyCode) {
        in AwtKeyEvent.VK_A..AwtKeyEvent.VK_Z -> event.keyCode.toChar().toString()
        in AwtKeyEvent.VK_0..AwtKeyEvent.VK_9 -> event.keyCode.toChar().toString()
        in AwtKeyEvent.VK_F1..AwtKeyEvent.VK_F12 -> "F${event.keyCode - AwtKeyEvent.VK_F1 + 1}"
        in AwtKeyEvent.VK_F13..AwtKeyEvent.VK_F24 -> "F${event.keyCode - AwtKeyEvent.VK_F13 + 13}"
        in AwtKeyEvent.VK_NUMPAD0..AwtKeyEvent.VK_NUMPAD9 ->
            "NumPad ${event.keyCode - AwtKeyEvent.VK_NUMPAD0}"
        AwtKeyEvent.VK_INSERT -> "Insert"
        AwtKeyEvent.VK_DELETE -> "Delete"
        AwtKeyEvent.VK_HOME -> "Home"
        AwtKeyEvent.VK_END -> "End"
        AwtKeyEvent.VK_PAGE_UP -> "PageUp"
        AwtKeyEvent.VK_PAGE_DOWN -> "PageDown"
        else -> return null
    }
    return listOfNotNull("Ctrl".takeIf { event.isControlDown }, "Alt".takeIf { event.isAltDown },
        "Shift".takeIf { event.isShiftDown }, "Win".takeIf { winDown || event.isMetaDown }, key).joinToString("+")
}

private fun popupPosition(): WindowPosition = runCatching {
    if (SteamBuild.testOption("SECOND_MONITOR") == "1") {
        val graphics = GraphicsEnvironment.getLocalGraphicsEnvironment()
        val secondary = graphics.screenDevices.firstOrNull {
            it.getIDstring() != graphics.defaultScreenDevice.getIDstring()
        } ?: return WindowPosition.PlatformDefault
        val b = secondary.defaultConfiguration.bounds
        return WindowPosition((b.x + 780).dp, (b.y + 70).dp)
    }
    val point = MouseInfo.getPointerInfo().location
    val bounds = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        .map { it.defaultConfiguration.bounds }.firstOrNull { it.contains(point) }
        ?: return WindowPosition.PlatformDefault
    WindowPosition(point.x.coerceIn(bounds.x, bounds.x + bounds.width - 320).dp,
        point.y.coerceIn(bounds.y, bounds.y + bounds.height - 400).dp)
}.getOrDefault(WindowPosition.PlatformDefault)

private fun fitWindow(window: java.awt.Window?, width: Int, height: Int): Pair<DpSize, WindowPosition> {
    val graphics = GraphicsEnvironment.getLocalGraphicsEnvironment()
    val testSecondary = if (SteamBuild.testOption("SECOND_MONITOR") == "1")
        graphics.screenDevices.firstOrNull { it.getIDstring() != graphics.defaultScreenDevice.getIDstring() }
            ?.defaultConfiguration else null
    val config = testSecondary ?: graphics.screenDevices.firstOrNull { device ->
        val b = device.defaultConfiguration.bounds
        window != null && b.contains(window.x + window.width / 2, window.y + window.height / 2)
    }?.defaultConfiguration ?: graphics.defaultScreenDevice.defaultConfiguration
    val bounds = config.bounds
    val insets = Toolkit.getDefaultToolkit().getScreenInsets(config)
    val left = bounds.x + insets.left
    val top = bounds.y + insets.top
    val availableWidth = (bounds.width - insets.left - insets.right).coerceAtLeast(500)
    val availableHeight = (bounds.height - insets.top - insets.bottom).coerceAtLeast(360)
    val fittedWidth = width.coerceAtMost(availableWidth)
    val fittedHeight = height.coerceAtMost(availableHeight)
    val x = (window?.x ?: left).coerceIn(left, left + availableWidth - fittedWidth)
    val y = (window?.y ?: top).coerceIn(top, top + availableHeight - fittedHeight)
    return DpSize(fittedWidth.dp, fittedHeight.dp) to WindowPosition(x.dp, y.dp)
}

@Composable private fun CurrencyChoiceContent(choice: CurrencyChoice, controller: DesktopController,
    russian: Boolean, locale: Locale, p: DesktopPalette, cancel: () -> Unit,
    confirm: (String, Boolean, Boolean) -> Unit) {
    var selected by remember(choice) { mutableStateOf<String?>(null) }
    var rememberChoice by remember(choice) { mutableStateOf(false) }
    var allVariants by remember(choice) { mutableStateOf(false) }
    val canRemember = selected?.let { code ->
        val settings = controller.settings.value
        if (allVariants) CurrencyPreferences.putGroup(settings.currencyPreferenceGroups,
            settings.currencyPreferences, choice.token, code, controller.aliases) != null
        else CurrencyPreferences.putExact(settings.currencyPreferences,
            settings.currencyPreferenceGroups, choice.token, code, controller.aliases) != null
    } ?: true
    Column(Modifier.fillMaxSize().background(p[ColorRole.DIALOG]).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("${EditableAmount.format(choice.amount.toPlainString(), locale)} ${choice.token}",
            color = p[ColorRole.DIALOG_TEXT], fontWeight = FontWeight.Bold)
        Text(tr(russian, "Выберите валюту", "Choose currency"), color = p[ColorRole.DIALOG_TEXT])
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            choice.codes.forEach { code ->
                val info = controller.catalogByCode[code]
                Surface(onClick = { selected = code },
                    color = p[if (selected == code) ColorRole.SELECTED else ColorRole.DIALOG],
                    shape = RoundedCornerShape(8.dp)) {
                    Row(Modifier.fillMaxWidth().padding(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (info != null) FlagIcon(info, 22.dp)
                        Text("$code · ${info?.name(russian) ?: code}", Modifier.weight(1f).padding(start = 7.dp),
                            color = p[ColorRole.DIALOG_TEXT], style = MaterialTheme.typography.bodySmall)
                        RadioButton(selected == code, onClick = { selected = code }, Modifier.size(28.dp))
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(rememberChoice, { rememberChoice = it })
            Text(tr(russian, "Запомнить выбор для «${choice.token}»", "Remember “${choice.token}”"),
                color = p[ColorRole.DIALOG_TEXT], style = MaterialTheme.typography.bodySmall)
        }
        if (rememberChoice) Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(allVariants, { allVariants = it })
            Text(tr(russian, "Для всех вариантов обозначения", "For all related forms"),
                color = p[ColorRole.DIALOG_TEXT], style = MaterialTheme.typography.bodySmall)
        }
        if (rememberChoice && !canRemember) Text(tr(russian,
            "Правило конфликтует с сохранённым выбором. Измените его в настройках.",
            "This rule conflicts with a saved choice. Edit it in settings."),
            color = p[ColorRole.WARNING_TEXT], style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(cancel) { Text(tr(russian, "Отмена", "Cancel")) }
            TextButton({ selected?.let { confirm(it, rememberChoice && canRemember, allVariants) } }, enabled = selected != null) {
                Text(tr(russian, "Конвертировать", "Convert")) }
        }
    }
}

@Composable private fun ColumnScope.RememberedCurrenciesScreen(controller: DesktopController,
    settings: UserSettings, russian: Boolean, p: DesktopPalette) {
    var editing by remember { mutableStateOf<String?>(null) }
    var designation by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var code by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var form by remember { mutableStateOf(false) }
    var editingGroup by remember { mutableStateOf(false) }
    var allVariants by remember { mutableStateOf(false) }
    Header(tr(russian, "Запомненные валюты", "Remembered currencies"), {}, p)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (settings.currencyPreferences.isEmpty() && settings.currencyPreferenceGroups.isEmpty()) Text(tr(russian, "Сохранённых обозначений нет.",
            "No saved designations."), color = p[ColorRole.MUTED])
        val entries = (settings.currencyPreferences.map { Triple(it.key, it.value, false) } +
            settings.currencyPreferenceGroups.map { Triple(it.key, it.value, true) }).sortedBy { it.first }
        entries.forEach { (token, savedCode, grouped) ->
            val info = controller.catalogByCode[savedCode]
            Surface(shape = RoundedCornerShape(9.dp), color = p[ColorRole.ROW]) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.width(98.dp)) {
                        Text(token, maxLines = 1, overflow = TextOverflow.Ellipsis, color = p[ColorRole.TEXT])
                        if (grouped) Text(tr(russian, "Все варианты", "All forms"),
                            style = MaterialTheme.typography.labelSmall, color = p[ColorRole.MUTED])
                    }
                    Spacer(Modifier.width(10.dp))
                    if (info != null) FlagIcon(info, 22.dp)
                    Text("$savedCode · ${info?.name(russian) ?: savedCode}",
                        Modifier.weight(1f).padding(start = 8.dp), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, color = p[ColorRole.TEXT])
                    TextButton({ editing = token; editingGroup = grouped; allVariants = grouped;
                        designation = token; code = savedCode; form = true; error = null }) {
                        Text(tr(russian, "Изменить", "Edit")) }
                    TextButton({ controller.edit { if (grouped) it.copy(currencyPreferenceGroups =
                        it.currencyPreferenceGroups - token) else it.copy(currencyPreferences =
                        it.currencyPreferences - token) } }) { Text(tr(russian, "Удалить", "Delete")) }
                }
            }
        }
        if (!form) Action(tr(russian, "Добавить обозначение", "Add designation"), {
            editing = null; editingGroup = false; allVariants = false
            designation = ""; code = null; query = ""; error = null; form = true
        })
        if (form) {
            OutlinedTextField(designation, { designation = it.take(80); code = null },
                label = { Text(tr(russian, "Обозначение", "Designation")) }, singleLine = true)
            val candidates = CurrencyPreferences.candidates(designation, controller.aliases)
            if (candidates.size < 2) Text(tr(russian,
                "Укажите неоднозначное обозначение из каталога валют.",
                "Enter an ambiguous designation from the currency catalog."),
                color = p[ColorRole.MUTED], style = MaterialTheme.typography.bodySmall)
            else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(allVariants, { allVariants = it })
                    Text(tr(russian, "Для всех связанных вариантов", "For all related forms"),
                        color = p[ColorRole.TEXT])
                }
                OutlinedTextField(query, { query = it },
                    label = { Text(tr(russian, "Поиск валюты", "Find currency")) }, singleLine = true)
                candidates.mapNotNull(controller.catalogByCode::get).filter {
                    it.code.contains(query, true) || it.name(russian).contains(query, true)
                }.forEach { info ->
                    Surface(onClick = { code = info.code },
                        color = p[if (code == info.code) ColorRole.SELECTED else ColorRole.ROW],
                        shape = RoundedCornerShape(8.dp)) {
                        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            FlagIcon(info, 22.dp)
                            Text("${info.code} · ${info.name(russian)}", Modifier.padding(start = 7.dp),
                                color = p[ColorRole.TEXT])
                        }
                    }
                }
            }
            error?.let { Info(it, p, warning = true) }
            Row {
                TextButton({ form = false }) { Text(tr(russian, "Отмена", "Cancel")) }
                TextButton({
                    val key = CurrencyPreferences.token(designation)
                    when {
                        key != editing && (key in settings.currencyPreferences || key in settings.currencyPreferenceGroups) -> error = tr(russian,
                            "Обозначение уже сохранено. Измените существующую запись.",
                            "Designation exists. Edit the existing entry.")
                        code == null -> error = tr(russian, "Выберите валюту.", "Choose a currency.")
                        else -> {
                            val exact = settings.currencyPreferences - (if (editingGroup) "" else editing.orEmpty())
                            val groups = settings.currencyPreferenceGroups - (if (editingGroup) editing.orEmpty() else "")
                            val changed = if (allVariants) CurrencyPreferences.putGroup(groups, exact,
                                key, code!!, controller.aliases)?.let { exact to it }
                                else CurrencyPreferences.putExact(exact, groups, key, code!!,
                                    controller.aliases)?.let { it to groups }
                            if (changed == null) error = tr(russian,
                                "Обозначение конфликтует с существующим правилом или валютой.",
                                "Designation conflicts with an existing rule or currency.")
                            else { controller.edit { it.copy(currencyPreferences = changed.first,
                                currencyPreferenceGroups = changed.second) }; form = false }
                        }
                    }
                }) { Text(tr(russian, "Сохранить", "Save")) }
            }
        }
    }
}

@Composable private fun ColumnScope.AboutScreen(controller: DesktopController, settings: UserSettings,
    russian: Boolean, p: DesktopPalette, updates: DesktopUpdates, release: ProductRelease?,
    status: String, checking: Boolean, check: () -> Unit) {
    val scope = rememberCoroutineScope()
    var downloading by remember { mutableStateOf(false) }
    var downloadStatus by remember { mutableStateOf<String?>(null) }
    Header(tr(russian, "О приложении", "About"), {}, p)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Konlyut $productVersion", color = p[ColorRole.TEXT])
        Text(tr(russian, "Обновления приложения", "App updates"),
            style = MaterialTheme.typography.titleMedium, color = p[ColorRole.TEXT])
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(settings.updateMode == "auto", { controller.edit { it.copy(updateMode = "auto") } },
                label = { Text(tr(russian, "Автоматически", "Automatic")) })
            FilterChip(settings.updateMode == "manual", { controller.edit { it.copy(updateMode = "manual") } },
                label = { Text(tr(russian, "Вручную", "Manual")) })
        }
        Action(tr(russian, "Проверить обновления", "Check for updates"), check, enabled = !checking)
        if (status.isNotBlank()) Info(status, p, warning = true)
        if (release != null) {
            if (ReleaseCatalog.compare(release.version, productVersion) <= 0)
                Text(tr(russian, "Новых версий нет.", "No newer version."), color = p[ColorRole.MUTED])
            else {
                Text(tr(russian, "Опубликована версия ", "Published version ") + release.version,
                    color = p[ColorRole.TEXT])
                val compatible = updates.compatible(release)
                if (compatible == null) Info(tr(russian,
                    "Совместимое обновление для этой сборки Windows не опубликовано.",
                    "No compatible update has been published for this Windows build."), p)
                else {
                    Text(compatible.name, color = p[ColorRole.MUTED])
                    Text(if (SteamBuild.portable) tr(russian,
                        "Распакуйте обновление в новую папку. Закройте Konlyut и перенесите папку data рядом с новым Konlyut.exe.",
                        "Extract to a new folder. Close Konlyut and move the data folder next to the new Konlyut.exe.")
                    else tr(russian, "Закройте Konlyut и запустите скачанный установщик.",
                        "Close Konlyut and run the downloaded installer."), color = p[ColorRole.MUTED])
                    Action(tr(russian, "Скачать обновление", "Download update"), {
                        val picker = JFileChooser().apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY }
                        if (picker.showSaveDialog(KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow) ==
                            JFileChooser.APPROVE_OPTION) {
                            downloading = true
                            downloadStatus = null
                            scope.launch {
                                try {
                                    val ready = updates.downloadVerified(compatible, release, picker.selectedFile.toPath())
                                    downloadStatus = tr(russian, "Файл проверен и сохранён. ", "File verified and saved. ") + ready
                                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                                catch (_: Exception) {
                                    downloadStatus = tr(russian, "Не удалось скачать или проверить обновление.",
                                        "Could not download or verify the update.")
                                } finally { downloading = false }
                            }
                        }
                    }, enabled = !downloading)
                    downloadStatus?.let { Text(it, color = p[ColorRole.MUTED]) }
                }
            }
        }
    }
}

private fun tr(russian: Boolean, ru: String, en: String) = if (russian) ru else en

@Composable private fun ColumnScope.SteamScreen(experiment: SteamExperiment,
    controller: DesktopController, russian: Boolean, p: DesktopPalette, scope: kotlinx.coroutines.CoroutineScope,
    capturingShortcut: Boolean, shortcutError: String?, shortcutRegistered: Boolean,
    shortcutMigrationBlocked: Boolean, captureShortcut: (Boolean) -> Unit,
    enableShortcut: (Boolean) -> Unit, resetShortcut: () -> Unit,
    acceptRisk: () -> Unit, disableIntegration: () -> Unit, resolvingSteam: Boolean,
    residualSteam: Boolean) {
    val prefs by experiment.config.collectAsState()
    val outcome by experiment.status.collectAsState()
    val hidden by experiment.pricesHidden.collectAsState()
    var confirmRestart by remember { mutableStateOf(false) }
    var showRisks by remember { mutableStateOf(false) }
    var choose by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var details by remember { mutableStateOf(false) }
    var capturingPrices by remember { mutableStateOf(false) }
    var priceTraceCopied by remember { mutableStateOf<Boolean?>(null) }
    var launching by remember { mutableStateOf(false) }
    var restartError by remember { mutableStateOf<String?>(null) }
    var hex by remember(prefs.priceColor) { mutableStateOf(prefs.priceColor) }
    fun t(ru:String,en:String)=tr(russian,ru,en)
    fun start(restart: Boolean) {
        launching = true
        restartError = null
        scope.launch {
            val state = withContext(Dispatchers.IO) {
                runCatching { experiment.launchSteam(restart) }.getOrDefault("shutdown_failed")
            }
            if (state !in setOf("starting","already_available")) restartError = state
            else experiment.status.value = SteamOutcome(state)
            launching = false
        }
    }
    val registration = when {
        capturingShortcut -> "assigning"
        !prefs.shortcutEnabled -> "disabled"
        shortcutRegistered -> "registered"
        else -> "unavailable"
    }
    fun report() = outcome.report() + "\npricesHidden=$hidden steamShortcut=$registration"
    val integrationSection: @Composable () -> Unit = {
        SteamSection(t("Интеграция","Integration"), p) {
            SteamSetting(t("Автоматическая конвертация цен","Automatic price conversion"), p, compact=true) {
                Switch(prefs.active, { enabled ->
                    restartError = null
                    if (!enabled) disableIntegration()
                    else if (prefs.acceptedWarning) experiment.setEnabled(true)
                    else acceptRisk()
                }, enabled = !launching && !resolvingSteam)
            }
            if (confirmRestart) {
                AlertDialog(onDismissRequest = { confirmRestart = false },
                    title = { Text(t("Перезапустить Steam?", "Restart Steam?")) },
                    text = { Text(t(
                        "Konlyut штатно завершит Steam и запустит его в режиме отладки. Подтвердите, что игры закрыты, а загрузки и обновления завершились.",
                        "Konlyut will ask Steam to exit and relaunch in debug mode. Confirm that games are closed and downloads and updates have finished.")) },
                    confirmButton = { TextButton({ confirmRestart = false; start(true) }) {
                        Text(t("Перезапустить Steam", "Restart Steam"))
                    } },
                    dismissButton = { TextButton({ confirmRestart = false }) { Text(t("Отмена", "Cancel")) } })
            }
            val connectionState = when {
                launching -> "starting"
                !prefs.active -> "disabled"
                else -> restartError ?: if (outcome.state == "prices_hidden") "connected" else outcome.state
            }
            Text(steamStateText(connectionState, russian), color=p[ColorRole.TEXT], style=MaterialTheme.typography.bodyMedium)
            if (prefs.active) Text(
                if (hidden) t("Пересчитанные цены скрыты", "Converted prices are hidden")
                else t("Показ пересчитанных цен включён", "Converted prices are shown"),
                color=p[ColorRole.MUTED], style=MaterialTheme.typography.bodySmall)
            if(prefs.active && outcome.state=="debug_port_missing")
                TextButton({confirmRestart = true},enabled=!launching && !resolvingSteam){Text(t("Перезапустить Steam", "Restart Steam"))}
            if(prefs.active && outcome.state in setOf("steam_not_running","installation_unconfirmed"))
                TextButton({start(false)},enabled=!launching && !resolvingSteam){Text(t("Запустить Steam с конвертацией","Launch Steam with conversion"))}
            if(!prefs.active) Text(t("Если Steam был запущен с отладкой, порт останется открыт до выхода из Steam.",
                "If Steam was started with debugging, its port stays open until Steam exits."),color=p[ColorRole.MUTED])
            for(field in listOf("target","source")) {
                val label = if (field == "target") t("Показывать цены в", "Display prices in")
                    else t("Валюта при неоднозначной цене", "Currency for ambiguous prices")
                val code=if(field=="target") prefs.target else prefs.source
                SteamSetting(label, p, compact=true) {
                    TextButton({choose=if(choose==field) "" else field;query=""}) {
                        code?.let { controller.catalogByCode[it] }?.let { FlagIcon(it,22.dp); Spacer(Modifier.width(6.dp)) }
                        Text(code ?: t("Авто","Auto"))
                    }
                }
                if (field == "source") Text(
                    t("Используется, если не удалось однозначно определить валюту ценника Steam",
                        "Used when the currency of a Steam price cannot be uniquely identified"),
                    color = p[ColorRole.MUTED], style = MaterialTheme.typography.bodySmall)
                if(choose==field) {
                    OutlinedTextField(query,{query=it.take(60)},label={Text(t("Поиск валюты","Find currency"))},singleLine=true)
                    if(field=="source") TextButton({experiment.configure(prefs.copy(source=null));choose=""}){Text(t("Авто","Auto"))}
                    Column(Modifier.heightIn(max=180.dp).verticalScroll(rememberScrollState())) {
                        controller.catalog.filter { it.code.contains(query,true)||it.name(russian).contains(query,true) }.forEach { info ->
                            TextButton({experiment.configure(if(field=="target") prefs.copy(target=info.code) else prefs.copy(source=info.code));choose=""}){
                                FlagIcon(info,22.dp);Spacer(Modifier.width(6.dp));Text(info.code+" · "+info.name(russian))
                            }
                        }
                    }
                }
            }
        }
    }
    val shortcutSection: @Composable () -> Unit = {
        SteamSection(t("Горячая клавиша","Shortcut"), p) {
            SteamSetting(t("Использовать горячую клавишу","Use global shortcut"), p, compact=true) {
                Switch(prefs.shortcutEnabled, enableShortcut, enabled = !capturingShortcut)
            }
            Text(t("Показывает и скрывает пересчёт цен в Steam.", "Shows and hides converted prices in Steam."),
                color=p[ColorRole.MUTED], style=MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp), itemVerticalAlignment=Alignment.CenterVertically) {
                if (capturingShortcut) Text(t("Нажмите сочетание…","Press a shortcut…"),
                    style=MaterialTheme.typography.labelLarge)
                else {
                    Text(prefs.shortcut, Modifier.background(p[ColorRole.SELECTED], RoundedCornerShape(6.dp))
                        .padding(horizontal=10.dp, vertical=5.dp), color=p[ColorRole.SELECTED_TEXT],
                        style=MaterialTheme.typography.labelLarge)
                }
                TextButton({captureShortcut(!capturingShortcut)}) {
                    Text(if (capturingShortcut) t("Отмена","Cancel") else t("Изменить","Change"))
                }
                TextButton(resetShortcut, enabled=!capturingShortcut) { Text(t("Сбросить","Reset")) }
            }
            if (shortcutMigrationBlocked) Info(t(
                "Ctrl+Alt+X недоступно. Сохранено прежнее сочетание Steam.",
                "Ctrl+Alt+X is unavailable. The previous Steam shortcut was kept."), p, warning = true)
            shortcutError?.let { error ->
                Info(when(error) {
                    "Conflicting Konlyut shortcut" -> t("Сочетание используется для конвертации текста.", "This shortcut is assigned to text conversion.")
                    "Invalid shortcut" -> t("Недопустимое сочетание.", "Invalid shortcut.")
                    "Previous shortcut unavailable" -> t("Сохранённое сочетание сейчас недоступно.", "The saved shortcut is currently unavailable.")
                    else -> t("Сочетание занято или недоступно.", "The shortcut is already in use or unavailable.")
                }, p, warning = true)
            }
        }
    }
    Header("Steam", {}, p)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(8.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 740.dp) Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1.25f)) { integrationSection() }
                Box(Modifier.weight(1f)) { shortcutSection() }
            } else Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                integrationSection()
                shortcutSection()
            }
        }
        SteamSection(t("Оформление ценников","Price appearance"), p) {
            SteamSetting(t("Расположение цены","Price placement"), p) {
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    listOf(true to t("Рядом с ценой","Beside price"), false to t("Под ценой","Below price")).forEach { (beside,label) ->
                        FilterChip(prefs.beside==beside, { experiment.configure(prefs.copy(beside=beside)) }, label={Text(label)})
                    }
                }
            }
            SteamSetting(t("Обозначение валюты","Currency display"), p) {
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    FilterChip(!prefs.currencyCode, { experiment.configure(prefs.copy(currencyCode=false)) }, label={Text(t("Символ","Symbol"))})
                    FilterChip(prefs.currencyCode, { experiment.configure(prefs.copy(currencyCode=true)) }, label={Text(t("Международный код","Currency code"))})
                }
            }
            SteamSetting(t("Размер текста","Text size"), p) {
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    listOf("small" to t("Малый","Small"),"medium" to t("Средний","Medium"),"large" to t("Большой","Large")).forEach { (key,title) ->
                        FilterChip(prefs.size==key, { experiment.configure(prefs.copy(size=key)) }, label={Text(title)})
                    }
                }
            }
            SteamSetting(t("Цвет пересчёта","Converted price color"), p) {
                FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp), itemVerticalAlignment=Alignment.CenterVertically) {
                    OutlinedTextField(hex, { value ->
                        hex=value.take(7)
                        validSteamColor(hex)?.let { experiment.configure(prefs.copy(priceColor=it)) }
                    }, modifier=Modifier.width(118.dp), label={Text("HEX")}, singleLine=true,
                        isError=validSteamColor(hex)==null)
                    TextButton({
                        val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
                        val color = javax.swing.JColorChooser.showDialog(owner,t("Цвет пересчёта","Converted price color"),
                            java.awt.Color.decode(prefs.priceColor))
                        if (color!=null) experiment.configure(prefs.copy(priceColor="#%06X".format(color.rgb and 0xFFFFFF)))
                    }) {
                        Box(Modifier.size(16.dp).border(1.dp,p[ColorRole.BORDER],RoundedCornerShape(3.dp))
                            .background(Color(0xFF000000 or prefs.priceColor.drop(1).toLong(16)),RoundedCornerShape(3.dp)))
                        Spacer(Modifier.width(6.dp))
                        Text(t("Выбрать","Pick color"))
                    }
                    TextButton({hex="#FFFFFF";experiment.configure(prefs.copy(priceColor="#FFFFFF"))}) { Text(t("Сбросить","Reset")) }
                }
            }
            SteamSetting(t("Конвертировать цены до скидки","Convert original prices before discounts"), p, compact=true) {
                Switch(prefs.previous,{experiment.configure(prefs.copy(previous=it))})
            }
        }
        SteamPricePreview(prefs, steamCurrencyLabel(prefs.target, controller.catalogByCode[prefs.target]?.country,
            prefs.currencyCode), russian, p)
        SteamSection(t("Безопасность", "Security"), p) {
            SteamSetting(t("Закрывать Steam при выходе из Konlyut", "Close Steam when Konlyut exits"), p, compact = true) {
                Switch(prefs.closeSteamOnExit, { experiment.configure(prefs.copy(closeSteamOnExit = it)) },
                    enabled = !resolvingSteam)
            }
            Text(t("Автоматически завершает отладочный сеанс Steam при полном выходе из приложения.",
                "Ends the Steam debug session when you fully exit the app."),
                color = p[ColorRole.MUTED], style = MaterialTheme.typography.bodySmall)
            SteamSetting(t("Напоминать об отладочном сеансе при выходе",
                "Remind about active debugging when exiting"), p, compact = true) {
                Switch(prefs.remindOnExit, { experiment.configure(prefs.copy(remindOnExit = it)) },
                    enabled = !resolvingSteam)
            }
            if (residualSteam && outcome.state !in setOf("steam_not_running", "not_installed", "debug_port_missing")) {
                Text(steamStillDebugging(russian), color = p[ColorRole.MUTED],
                    style = MaterialTheme.typography.bodySmall)
            }
            TextButton({ showRisks = true }) { Text(t("О рисках режима отладки", "About debug mode risks")) }
        }
        if (showRisks) SteamRiskDialog(russian, prefs.closeSteamOnExit, { showRisks = false })
        TextButton({details=!details}) {
            Text(t("Диагностика","Diagnostics") + if (details) "  ▴" else "  ▾")
        }
        if(details){
            Text(report());TextButton({writeClipboard(report())}){Text(t("Копировать","Copy"))}
            TextButton({
                capturingPrices = true
                priceTraceCopied = null
                scope.launch {
                    try {
                        val report = withContext(Dispatchers.IO) { experiment.capturePriceTrace() + "\nsteamShortcut=$registration" }
                        priceTraceCopied = writeClipboard(report)
                    } finally {
                        capturingPrices = false
                    }
                }
            }, enabled = prefs.active && !capturingPrices) {
                Text(t("Скопировать диагностику видимых ценников", "Copy visible price diagnostics"))
            }
            when (priceTraceCopied) {
                true -> Text(t("Диагностика ценников скопирована", "Price diagnostics copied"))
                false -> Text(t("Не удалось скопировать диагностику ценников", "Could not copy price diagnostics"))
                null -> Unit
            }
            TextButton({
                val picker=JFileChooser().apply {selectedFile=java.io.File("konlyut-steam.md")}
                if(picker.showSaveDialog(KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow)==JFileChooser.APPROVE_OPTION) runCatching { Files.writeString(picker.selectedFile.toPath(),report().prependIndent("    ")) }
            }){Text(t("Сохранить отчёт","Save report"))}
        }
    }
}

@Composable private fun SteamSection(title: String, p: DesktopPalette, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(p[ColorRole.ROW], RoundedCornerShape(10.dp)).padding(12.dp),
        verticalArrangement=Arrangement.spacedBy(3.dp)) {
        Text(title, color=p[ColorRole.TEXT], style=MaterialTheme.typography.titleSmall)
        HorizontalDivider(Modifier.padding(vertical=3.dp), color=p[ColorRole.DIVIDER])
        content()
    }
}

@Composable private fun SteamSetting(label: String, p: DesktopPalette, compact: Boolean = false, control: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val style = MaterialTheme.typography.bodyMedium
        val controlWidth = maxWidth * 0.68f
        if (compact || maxWidth >= 520.dp) Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            Text(label, Modifier.weight(1f), color=p[ColorRole.TEXT], style=style)
            Box(Modifier.widthIn(max=controlWidth)) { control() }
        } else Column {
            Text(label, color=p[ColorRole.TEXT], style=style)
            control()
        }
    }
}

internal fun steamPreviewRate(target: String): Pair<String, BigDecimal> = when (target) {
    "KZT" -> "RUB" to BigDecimal("5.5")
    "RUB" -> "KZT" to BigDecimal("0.18")
    "USD" -> "EUR" to BigDecimal("1.1")
    else -> "USD" to BigDecimal("1.25")
}

@Composable private fun SteamPricePreview(prefs: SteamPreferences, currency: String, russian: Boolean, p: DesktopPalette) {
    val ink = Color(0xFF000000 or prefs.priceColor.drop(1).toLong(16))
    val font = when (prefs.size) { "large" -> 15.sp; "medium" -> 13.sp; else -> 11.sp }
    val sample = DesktopPalette(p.preset, true)
    val (source, rate) = steamPreviewRate(prefs.target)
    val locale = if (russian) Locale.forLanguageTag("ru-RU") else Locale.US
    val unit = steamCurrencyLabel(source, null, false)
    SteamSection(tr(russian, "Предпросмотр", "Preview"), p) {
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
            val amounts = if (source == "KZT") listOf(23499, 17499, 4125) else listOf(499, 349, 99)
            val titles = if (russian) listOf("Обычная покупка","Со скидкой","Карточка магазина")
                else listOf("Standard purchase","Discounted purchase","Store card")
            for ((index, title) in titles.withIndex()) {
                Column(Modifier.widthIn(max=300.dp).background(sample[ColorRole.ROW], RoundedCornerShape(6.dp)).padding(7.dp),
                    verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(title, color=sample[ColorRole.MUTED], style=MaterialTheme.typography.labelSmall)
                    Row(verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        if (index>0) Text("−50%", Modifier.background(sample[ColorRole.SELECTED],RoundedCornerShape(4.dp))
                            .padding(horizontal=5.dp, vertical=3.dp), color=sample[ColorRole.SELECTED_TEXT],
                            fontWeight=FontWeight.SemiBold)
                        Column(Modifier.weight(1f, fill=false), horizontalAlignment=Alignment.End) {
                            for (old in if (index>0) listOf(true,false) else listOf(false)) {
                                val amount = BigDecimal.valueOf(amounts[index].toLong() * if (old) 2 else 1)
                                SteamPreviewAmount("${Conversion.display(amount,locale)} $unit",
                                    "≈ ${Conversion.display(amount*rate,locale)} $currency", prefs, ink, font, sample, old)
                            }
                        }
                    }
                }
            }
        }
        Text(tr(russian,"Демонстрационный курс","Sample rate") +
            "  1 $source = ${Conversion.display(rate,locale)} ${prefs.target}",
            color=p[ColorRole.MUTED], style=MaterialTheme.typography.bodySmall)
    }
}

@Composable private fun SteamPreviewAmount(amount: String, converted: String, prefs: SteamPreferences,
    ink: Color, font: androidx.compose.ui.unit.TextUnit, p: DesktopPalette, previous: Boolean) {
    val decoration = if (previous) androidx.compose.ui.text.style.TextDecoration.LineThrough
        else androidx.compose.ui.text.style.TextDecoration.None
    val original = p[if (previous) ColorRole.MUTED else ColorRole.TEXT]
    val originalSize = if (previous) 11.sp else 14.sp
    val show = !previous || prefs.previous
    if (prefs.beside) FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(amount, color = original, fontSize = originalSize, textDecoration = decoration)
        if (show) Text(converted, color = ink, fontSize = font, textDecoration = decoration)
    } else Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(amount, color = original, fontSize = originalSize, textDecoration = decoration)
        if (show) Text(converted, color = ink, fontSize = font, textDecoration = decoration)
    }
}

private fun steamStateText(state: String, russian: Boolean): String = when (state) {
    "disabled" -> tr(russian, "Функция отключена", "Disabled")
    "steam_exiting" -> tr(russian, "Steam завершает работу", "Steam is exiting")
    "steam_busy" -> tr(russian, "Обнаружена активность Steam. Завершите игру, загрузку или обновление и повторите.", "Steam is busy. Finish the game, download, or update and retry.")
    "shutdown_timeout", "shutdown_failed" -> tr(russian, "Steam не завершился штатно. Повторный запуск отменён.", "Steam did not exit cleanly. Relaunch cancelled.")
    "idle", "starting" -> tr(russian, "Подготовка подключения", "Preparing connection")
    "not_installed" -> tr(russian, "Steam не обнаружен", "Steam installation not found")
    "installation_unconfirmed" -> tr(russian, "Не удалось подтвердить установку Steam", "Steam installation could not be verified")
    "steam_not_running" -> tr(russian, "Ожидание запуска Steam", "Waiting for Steam to start")
    "debug_port_missing" -> tr(russian, "Отладочный порт 8080 не найден", "Debug port 8080 was not found")
    "port_other_process" -> tr(russian, "Порт 8080 принадлежит другому процессу", "Port 8080 belongs to another process")
    "port_external_address" -> tr(russian, "Порт 8080 доступен не только локально; подключение запрещено", "Port 8080 is not loopback-only; connection rejected")
    "port_multiple_listeners" -> tr(russian, "У порта 8080 несколько неподтверждённых слушателей", "Port 8080 has multiple unverified listeners")
    "process_info_unavailable" -> tr(russian, "Не удалось получить сведения о процессе порта", "Could not read the port owner's process information")
    "owner_not_steam" -> tr(russian, "Не подтверждена принадлежность процесса каталогу Steam", "Process location could not be tied to Steam")
    "debug_flag_unconfirmed" -> tr(russian, "Параметр отладки процесса не подтверждён", "Process debugging flag was not confirmed")
    "steam_parent_unconfirmed" -> tr(russian, "Родительский процесс Steam не подтверждён", "Steam parent process was not confirmed")
    "diagnostic_command_failed" -> tr(russian, "Не удалось выполнить диагностику порта", "Port diagnostic command failed")
    "diagnostic_timeout" -> tr(russian, "Проверка порта превысила время ожидания", "Port check timed out")
    "cdp_unavailable" -> tr(russian, "Интерфейс CDP не отвечает", "CDP endpoint is unavailable")
    "cdp_incompatible_response" -> tr(russian, "Ответ CDP несовместим с прототипом", "CDP response is incompatible with the prototype")
    "security_rejected" -> tr(russian, "Подключение отклонено: не подтверждён локальный процесс Steam", "Rejected: local Steam process not verified")
    "connected" -> tr(russian, "Steam подключён", "Steam connected")
    "no_public_app", "unsupported_page" -> tr(russian, "Ожидание страницы магазина", "Waiting for a store page")
    "price_missing" -> tr(russian, "Основной ценник не найден", "Main price not found")
    "price_changed" -> tr(russian, "Цена изменилась во время обработки; повторите попытку", "Price changed; retry")
    "currency_unknown" -> tr(russian, "Исходная валюта не определена", "Source currency unknown")
    "currency_ambiguous" -> tr(russian, "Исходная валюта неоднозначна", "Source currency ambiguous")
    "rate_missing" -> tr(russian, "Курс валюты недоступен", "Exchange rate unavailable")
    "shown" -> tr(russian, "Пересчитанная цена добавлена", "Converted price shown")
    "removed" -> tr(russian, "Элементы Konlyut удалены", "Konlyut elements removed")
    "disabled_cleanup_pending" -> tr(russian, "Отключено; удаление не подтверждено — обновите страницу Steam", "Disabled; removal unconfirmed — reload Steam page")
    else -> tr(russian, "Соединение потеряно или произошла ошибка", "Connection lost or error")
}

@Composable private fun SettingsNavigation(current: Screen, russian: Boolean, p: DesktopPalette,
    modifier: Modifier, compact: Boolean, navigate: (Screen) -> Unit) {
    val links = listOf(
        Triple(Screen.SETTINGS, tr(russian, "Общие", "General"), Icons.Default.Settings),
        Triple(Screen.CURRENCIES, tr(russian, "Мои валюты", "Currencies"), Icons.Default.List),
        Triple(Screen.RATES, tr(russian, "Курсы валют", "Exchange rates"), Icons.Default.CurrencyExchange),
        Triple(Screen.APPEARANCE, tr(russian, "Оформление", "Appearance"), Icons.Default.Palette),
        Triple(Screen.TEXT_CONVERSION, tr(russian, "Конвертация текста", "Text conversion"), Icons.Default.Keyboard),
        Triple(Screen.REMEMBERED, tr(russian, "Запомненные валюты", "Remembered currencies"), Icons.Default.List),
        Triple(Screen.ABOUT, tr(russian, "О приложении", "About"), Icons.Default.Info),
        Triple(Screen.STEAM, "Steam", Icons.Default.Storefront))
    Column(modifier.background(p[ColorRole.SECONDARY]).verticalScroll(rememberScrollState())
        .padding(if (compact) 5.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        NavigationItem(tr(russian, "Конвертер", "Converter"), Icons.Default.Home,
            false, p, compact) { navigate(Screen.HOME) }
        if (!compact) Text(tr(russian, "Настройки", "Settings"), Modifier.padding(vertical = 9.dp),
            color = p[ColorRole.TEXT], style = MaterialTheme.typography.titleMedium)
        links.forEach { (target, label, icon) ->
            NavigationItem(label, icon, target == current, p, compact) { navigate(target) }
        }
    }
}

@Composable private fun NavigationItem(label: String, icon: ImageVector, selected: Boolean,
    p: DesktopPalette, compact: Boolean, action: () -> Unit) {
    Surface(onClick = action, shape = RoundedCornerShape(10.dp),
        color = p[if (selected) ColorRole.SELECTED else ColorRole.SECONDARY]) {
        Row(Modifier.fillMaxWidth().padding(horizontal = if (compact) 10.dp else 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val color = p[if (selected) ColorRole.SELECTED_TEXT else ColorRole.TEXT]
            Icon(icon, label, Modifier.size(16.dp), tint = color)
            if (!compact) Text(label, Modifier.padding(start = 9.dp), color = color,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable internal fun FlagIcon(info: CurrencyInfo, width: Dp) {
    val country = info.country.lowercase(Locale.ROOT)
    val resource = remember(country) {
        if (country.matches(Regex("[a-z]{2}")) &&
            CurrencyInfo::class.java.getResource("/flags/$country.svg") != null)
            "flags/$country.svg" else null
    }
    Box(Modifier.width(width).height(width * .75f), contentAlignment = Alignment.Center) {
        if (resource != null) Image(painterResource(resource), null,
            Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        else Text(info.flag, fontSize = (width.value * .75f).sp)
    }
}

private fun initialWindowPosition(): WindowPosition {
    if (SteamBuild.testOption("SECOND_MONITOR") != "1") return WindowPosition.PlatformDefault
    return runCatching {
        val graphics = GraphicsEnvironment.getLocalGraphicsEnvironment()
        val secondary = graphics.screenDevices.firstOrNull {
            it.getIDstring() != graphics.defaultScreenDevice.getIDstring()
        }
            ?: return WindowPosition.PlatformDefault
        val bounds = secondary.defaultConfiguration.bounds
        WindowPosition((bounds.x + 60).dp, (bounds.y + 60).dp)
    }.getOrDefault(WindowPosition.PlatformDefault)
}

private class DesktopPalette(val preset: ThemePreset, val dark: Boolean) {
    operator fun get(role: ColorRole): Color = Color(0xFF000000 or preset.hex(role, dark).toLong(16))
}

@Composable private fun DesktopTheme(p: DesktopPalette, content: @Composable () -> Unit) {
    val base = if (p.dark) darkColorScheme() else lightColorScheme()
    MaterialTheme(colorScheme = base.copy(
        primary = p[ColorRole.BUTTON], onPrimary = p[ColorRole.ON_BUTTON],
        primaryContainer = p[ColorRole.SELECTED], onPrimaryContainer = p[ColorRole.SELECTED_TEXT],
        secondary = p[ColorRole.BUTTON], onSecondary = p[ColorRole.ON_BUTTON],
        secondaryContainer = p[ColorRole.SELECTED], onSecondaryContainer = p[ColorRole.SELECTED_TEXT],
        tertiary = p[ColorRole.BUTTON], onTertiary = p[ColorRole.ON_BUTTON],
        tertiaryContainer = p[ColorRole.SELECTED], onTertiaryContainer = p[ColorRole.SELECTED_TEXT],
        surfaceTint = p[ColorRole.BUTTON], inversePrimary = p[ColorRole.BUTTON],
        background = p[ColorRole.MAIN], onBackground = p[ColorRole.TEXT],
        surface = p[ColorRole.ROW], onSurface = p[ColorRole.TEXT],
        surfaceVariant = p[ColorRole.INPUT], onSurfaceVariant = p[ColorRole.MUTED],
        outline = p[ColorRole.BORDER], outlineVariant = p[ColorRole.DIVIDER],
        error = p[ColorRole.ERROR_TEXT], errorContainer = p[ColorRole.ERROR]
    )) {
        CompositionLocalProvider(LocalContentColor provides p[ColorRole.TEXT]) { content() }
    }
}

@Composable private fun Action(label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    secondary: Boolean = false, enabled: Boolean = true) {
    val p = MaterialTheme.colorScheme
    Button(onClick, modifier.heightIn(min = 44.dp), enabled = enabled,
        shape = RoundedCornerShape(15.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (secondary) p.primaryContainer else p.primary,
            contentColor = if (secondary) p.onPrimaryContainer else p.onPrimary)) { Text(label) }
}

@Composable private fun Header(title: String, back: () -> Unit, p: DesktopPalette) {
    Text(title, Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 16.dp),
        style = MaterialTheme.typography.titleMedium, color = p[ColorRole.TEXT])
}

@Composable private fun ColumnScope.Home(controller: DesktopController, settings: UserSettings, input: InputState,
    rates: RateState, desktop: DesktopPreferences, russian: Boolean, locale: Locale, p: DesktopPalette,
    openSettings: () -> Unit) {
    var pasteError by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    val snapshot = rates.snapshot
    val rateDate = snapshot?.let { rateTime(it, locale) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (rates.refreshing) tr(russian, "Обновление…", "Updating…") else
            rateDate?.let { tr(russian, "Курсы: ", "Rates: ") + it } ?: tr(russian, "Нет курсов", "No rates"),
            Modifier.weight(1f), color = p[ColorRole.MUTED], style = MaterialTheme.typography.labelSmall)
        IconButton({ controller.refreshAsync(true) }, Modifier.size(32.dp), enabled = !rates.refreshing) {
            Icon(Icons.Default.Refresh, tr(russian, "Обновить курсы", "Refresh rates"),
                Modifier.size(18.dp), tint = p[ColorRole.ICON])
        }
        IconButton(openSettings, Modifier.size(32.dp)) { Icon(Icons.Default.Settings,
            tr(russian, "Настройки", "Settings"), Modifier.size(18.dp), tint = p[ColorRole.ICON]) }
    }
    TextButton(onClick = {
        pasteError = !controller.paste(readClipboard().orEmpty())
    }) { Icon(Icons.Default.ContentPaste, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp));
        Text(tr(russian, "Вставить сумму", "Paste amount"), style = MaterialTheme.typography.labelMedium) }
    if (pasteError) Info(tr(russian, "Не удалось распознать одну сумму в буфере обмена.",
        "Could not recognize one amount in the clipboard."), p, warning = true)
    if (unavailable) Info(tr(russian, "Для смены валюты сначала загрузите её курс.",
        "Download this currency's rate before changing the source."), p, warning = true)
    if (snapshot == null) Info(tr(russian, "Курсы ещё не загружены. Ввод суммы доступен.",
        "No saved rates yet. You can still enter an amount."), p, warning = true)
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(settings.selected, key = { it }) { code ->
            val info = controller.catalogByCode[code] ?: CurrencyInfo(code, code, code, "")
            val value = Conversion.convert(input.basisRaw.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                input.basisCode, code, snapshot?.rates.orEmpty())
            val shown = value?.let { displayAmount(it, locale) } ?: "—"
            Surface(onClick = { if (code != input.code) unavailable = !controller.choose(code) },
                color = p[if (code == input.code) ColorRole.SELECTED else ColorRole.ROW],
                shape = RoundedCornerShape(12.dp),
                border = if (code == input.code) BorderStroke(1.dp, p[ColorRole.CURSOR]) else null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FlagIcon(info, 24.dp)
                    Column(Modifier.weight(.85f)) {
                        Text(code, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                            color = p[if (code == input.code) ColorRole.SELECTED_TEXT else ColorRole.TEXT])
                        Text(info.name(russian), fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            color = p[if (code == input.code) ColorRole.SELECTED_TEXT else ColorRole.MUTED])
                    }
                    if (code == input.code) EditableAmountField(input, locale, controller, p,
                        Modifier.weight(1.15f))
                    else Text(shown, Modifier.weight(1.15f), textAlign = TextAlign.End, fontSize = 18.sp,
                        fontWeight = FontWeight.Medium, maxLines = 2, color = p[ColorRole.TEXT])
                }
            }
        }
    }
}

@Composable private fun EditableAmountField(input: InputState, locale: Locale,
    controller: DesktopController, p: DesktopPalette, modifier: Modifier = Modifier) {
    val focus = remember { FocusRequester() }
    var field by remember(input.code) { mutableStateOf(TextFieldValue(input.raw,
        TextRange(if (input.replace) 0 else input.raw.length, input.raw.length))) }
    LaunchedEffect(input.code) { focus.requestFocus() }
    LaunchedEffect(input.raw) {
        if (field.text != input.raw) field = field.copy(text = input.raw,
            selection = TextRange(field.selection.start.coerceAtMost(input.raw.length)))
    }
    BasicTextField(field, { updated ->
        val raw = normalizeAmountEdit(updated.text) ?: return@BasicTextField
        val selection = normalizedAmountSelection(updated.text, updated.selection, raw)
        val changed = raw != field.text
        field = updated.copy(text = raw, selection = selection)
        if (changed) controller.setAmount(raw)
    }, modifier.focusRequester(focus), singleLine = true,
        visualTransformation = remember(locale) { AmountVisualTransformation(locale) },
        cursorBrush = SolidColor(p[ColorRole.CURSOR]),
        textStyle = TextStyle(color = p[ColorRole.SELECTED_TEXT], fontSize = 18.sp,
            fontWeight = FontWeight.Medium, textAlign = TextAlign.End))
}

@Composable private fun SettingsScreen(controller: DesktopController, settings: UserSettings, rates: RateState,
    russian: Boolean, locale: Locale, p: DesktopPalette, ratesOnly: Boolean) {
    val desktop by controller.desktop.collectAsState()
    val attempts by controller.rateAttempts.collectAsState()
    var autoStartError by remember { mutableStateOf<String?>(null) }
    Header(if (ratesOnly) tr(russian, "Курсы валют", "Exchange rates")
        else tr(russian, "Общие", "General"), {}, p)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
        if (!ratesOnly) {
        item {
            Text(tr(russian, "Язык приложения", "Application language"),
                style = MaterialTheme.typography.bodySmall, color = p[ColorRole.MUTED])
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("system" to tr(russian, "Как в системе", "System"), "ru" to "Русский", "en" to "English").forEach { (id, label) ->
                    FilterChip(settings.language == id, { controller.edit { it.copy(language = id) } },
                        label = { Text(label) })
                }
            }
        }
        item { HorizontalDivider(Modifier.padding(vertical = 10.dp), color = p[ColorRole.DIVIDER]) }
        item { Text(tr(russian, "Поведение приложения", "Application behavior"),
            style = MaterialTheme.typography.titleMedium) }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(russian, "Запускать вместе с Windows", "Start with Windows"), Modifier.weight(1f))
                Switch(desktop.autoStart, { checked ->
                    autoStartError = WindowsIntegration.setAutoStart(checked)
                    if (autoStartError == null) controller.editDesktop { it.copy(autoStart = checked) }
                })
            }
            if (SteamBuild.portable) Text(tr(russian,
                "Запись автозагрузки привязана к папке. Перед переносом выключите автозагрузку и включите её из новой папки.",
                "The startup entry uses the current folder. Turn it off before moving the folder, then enable it from the new location."),
                style = MaterialTheme.typography.bodySmall, color = p[ColorRole.MUTED])
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(russian, "Сворачивать в трей", "Minimize to tray"), Modifier.weight(1f))
                Switch(desktop.minimizeToTray,
                    { checked -> controller.editDesktop { it.copy(minimizeToTray = checked) } })
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(russian, "Расширять окно при открытии настроек", "Expand window for settings"),
                    Modifier.weight(1f))
                Switch(desktop.expandSettings,
                    { checked -> controller.editDesktop { it.copy(expandSettings = checked) } })
            }
            autoStartError?.let { Info(it, p, warning = true) }
        }
        }
        if (ratesOnly) {
        item { Text(tr(russian, "Источник курсов", "Rate source"), style = MaterialTheme.typography.titleMedium) }
        items(RateSources.all, key = { it.id }) { source ->
            Surface(onClick = { controller.edit { it.copy(rateSourceId = source.id) } },
                color = p[if (settings.rateSourceId == source.id) ColorRole.SELECTED else ColorRole.ROW],
                shape = RoundedCornerShape(12.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(source.name)
                        Text(if (source.periodSeconds == 3600L) tr(russian, "Заявлено: каждый час", "Advertised: hourly")
                            else tr(russian, "Заявлено: раз в сутки", "Advertised: daily"),
                            style = MaterialTheme.typography.bodySmall, color = p[ColorRole.MUTED])
                    }
                    RadioButton(settings.rateSourceId == source.id,
                        onClick = { controller.edit { it.copy(rateSourceId = source.id) } })
                }
            }
        }
        item {
            val snapshot = rates.snapshot
            if (snapshot != null) {
                Text(tr(russian, "Курсы: ", "Rates: ") + rateTime(snapshot, locale), color = p[ColorRole.MUTED])
                Text(tr(russian, "Загружены: ", "Downloaded: ") +
                    DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.systemDefault())
                        .format(Instant.ofEpochSecond(snapshot.fetchedAt)),
                    style = MaterialTheme.typography.bodySmall, color = p[ColorRole.MUTED])
                if (snapshot.sourceId != settings.rateSourceId)
                    Info(tr(russian, "Используется резервный источник: ", "Using fallback source: ") +
                        RateSources.source(snapshot.sourceId).name, p, warning = true)
                Text(if (RateSources.source(snapshot.sourceId).attribution) "Rates By Exchange Rate API" else
                    "Rates by ${RateSources.source(snapshot.sourceId).name}",
                    style = MaterialTheme.typography.bodySmall, color = p[ColorRole.MUTED])
            } else Info(tr(russian, "Нет сохранённых курсов", "No saved rates"), p, warning = true)
            rates.error?.let { Info(tr(russian, "Источник недоступен или вернул неверные данные. Сохранённые курсы не удалены.",
                "Source unavailable or returned invalid data. Saved rates were kept."), p, warning = true) }
        }
        item { Action(if (rates.refreshing) tr(russian, "Загрузка…", "Updating…") else tr(russian, "Обновить курсы", "Refresh rates"),
            { controller.refreshAsync(true) }, Modifier.fillMaxWidth(), enabled = !rates.refreshing) }
        item {
            Text(tr(russian, "Последние запросы", "Recent requests"), style = MaterialTheme.typography.titleMedium)
            attempts.takeLast(8).asReversed().forEach { attempt ->
                val requested = DateTimeFormatter.ofPattern("dd.MM HH:mm:ss")
                    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(attempt.requestedAt))
                val sourceTime = attempt.rateTime?.let { rateTime(RateSnapshot(emptyMap(), it,
                    it + 3600, attempt.requestedAt, attempt.sourceId,
                    if (attempt.sourceId == RateSources.CURRENCY_API) "date" else "instant"), locale) }
                Text("$requested · ${RateSources.source(attempt.sourceId).name}: " +
                    "HTTP ${attempt.httpStatus ?: "—"}, ${attempt.durationMs} ms, ${attempt.outcome}" +
                    (sourceTime?.let { " · $it" } ?: ""),
                    color = p[ColorRole.MUTED], style = MaterialTheme.typography.bodySmall)
            }
        }
        }
        item { Text("Konlyut $productVersion", color = p[ColorRole.MUTED], style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable private fun TextConversionScreen(controller: DesktopController, settings: UserSettings,
    desktop: DesktopPreferences, russian: Boolean, p: DesktopPalette, shortcutError: String?,
    externalError: String?, history: List<TextConversionDiagnostic>,
    capturing: Boolean, capture: (Boolean) -> Unit, enableShortcut: (Boolean) -> Unit,
    resetShortcut: () -> Unit, back: () -> Unit) {
    val captureFocus = remember { FocusRequester() }
    LaunchedEffect(capturing) { if (capturing) captureFocus.requestFocus() }
    Header(tr(russian, "Конвертация текста", "Text conversion"), back, p)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(tr(russian, "Глобальная горячая клавиша", "Global shortcut"), Modifier.weight(1f),
                color = p[ColorRole.TEXT])
            Switch(desktop.hotkeyEnabled, enableShortcut)
        }
        Text(tr(russian, "После нажатия сочетания используется Windows UI Automation; при необходимости — безопасное копирование текста.",
            "After the shortcut, Windows UI Automation is tried first, then a guarded text copy if needed."),
            style = MaterialTheme.typography.bodySmall, color = p[ColorRole.MUTED])
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Action(if (capturing) tr(russian, "Нажмите сочетание…", "Press a shortcut…") else desktop.hotkey,
                { capture(!capturing) }, Modifier.focusRequester(captureFocus), secondary = true)
            if (capturing) TextButton({ capture(false) }) {
                Text(tr(russian, "Отмена", "Cancel")) }
            TextButton(resetShortcut) {
                Text(tr(russian, "Сброс", "Reset"))
            }
        }
        shortcutError?.let { reason -> Info(when (reason) {
            "Invalid shortcut" -> tr(russian, "Недопустимое сочетание клавиш", "Invalid shortcut")
            "Shortcut is already used or unavailable" -> tr(russian,
                "Сочетание занято или недоступно", "Shortcut is already used or unavailable")
            "Conflicting Konlyut shortcut" -> tr(russian, "Сочетание используется для цен Steam", "This shortcut is assigned to Steam prices")
            "Previous shortcut unavailable" -> tr(russian,
                "Прежнее сочетание тоже занято. Оно сохранено, но сейчас недоступно.",
                "The saved shortcut is also in use and currently unavailable.")
            else -> reason
        }, p, warning = true) }
        externalError?.let { Info(it, p, warning = true) }
        Text(tr(russian, "Результат конвертации", "Conversion result"),
            style = MaterialTheme.typography.titleMedium, color = p[ColorRole.TEXT])
        listOf("popup" to tr(russian, "Всплывающее окно", "Popup"),
            "main" to tr(russian, "Главное окно", "Main window")).forEach { (mode, label) ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(settings.processMode == mode,
                    onClick = { controller.edit { it.copy(processMode = mode) } })
                Text(label, color = p[ColorRole.TEXT])
            }
        }
        Text(tr(russian, "Диагностика последних вызовов", "Recent conversion diagnostics"),
            style = MaterialTheme.typography.titleSmall, color = p[ColorRole.TEXT])
        history.takeLast(5).asReversed().forEach { record ->
            Text("${record.method}: ${record.outcome} · ${record.durationMs} ms",
                style = MaterialTheme.typography.bodySmall, color = p[ColorRole.MUTED])
            if (record.details.isNotBlank()) Text(record.details,
                style = MaterialTheme.typography.labelSmall, color = p[ColorRole.MUTED])
        }
    }
}

@Composable private fun CurrenciesScreen(controller: DesktopController, settings: UserSettings,
    rates: RateState, russian: Boolean, p: DesktopPalette, back: () -> Unit) {
    var search by remember { mutableStateOf("") }
    var removalUnavailable by remember { mutableStateOf(false) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var dragScroll by remember { mutableIntStateOf(0) }
    val listEdges = remember { FloatArray(2) }
    val dragScrollStep = with(LocalDensity.current) { 14.dp.toPx() }
    LaunchedEffect(dragScroll) {
        while (dragScroll != 0) {
            listState.scrollBy(dragScroll * dragScrollStep)
            delay(24)
        }
    }
    Header(tr(russian, "Мои валюты", "My currencies"), back, p)
    if (removalUnavailable) Info(tr(russian,
        "Для удаления активной валюты сначала загрузите курс другой валюты.",
        "Download another currency's rate before removing the active currency."), p, warning = true)
    OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(),
        label = { Text(tr(russian, "Код или название валюты", "Currency code or name")) }, singleLine = true)
    val selected = settings.selected.filter { code ->
        val info = controller.catalogByCode[code]
        code.contains(search, true) || info?.name(russian)?.contains(search, true) == true
    }
    val available = controller.catalog.filter { info ->
        info.code !in settings.selected && (rates.snapshot == null || info.code in rates.snapshot!!.rates) &&
            (info.code.contains(search, true) || info.name(russian).contains(search, true))
    }
    LazyColumn(Modifier.fillMaxSize().onGloballyPositioned { coordinates ->
        listEdges[0] = coordinates.positionInWindow().y
        listEdges[1] = listEdges[0] + coordinates.size.height
    }, state = listState, contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text(tr(russian, "ВЫБРАНО", "SELECTED"), color = p[ColorRole.MUTED]) }
        items(selected, key = { it }) { code ->
            val info = controller.catalogByCode[code] ?: CurrencyInfo(code, code, code, "")
            Surface(color = p[ColorRole.ROW], shape = RoundedCornerShape(16.dp)) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FlagIcon(info, 24.dp)
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text(code, fontWeight = FontWeight.Bold)
                        Text(info.name(russian), style = MaterialTheme.typography.bodySmall, color = p[ColorRole.MUTED])
                    }
                    var dragOffset by remember(code) { mutableFloatStateOf(0f) }
                    var handleTop by remember(code) { mutableFloatStateOf(0f) }
                    Icon(Icons.Default.DragHandle, tr(russian, "Перетащить валюту", "Drag currency"),
                        Modifier.padding(8.dp).onGloballyPositioned {
                            handleTop = it.positionInWindow().y
                        }.pointerInput(code) {
                            detectDragGestures(onDragEnd = { dragOffset = 0f; dragScroll = 0 },
                                onDragCancel = { dragOffset = 0f; dragScroll = 0 }) { change, distance ->
                                change.consume()
                                dragOffset += distance.y
                                val threshold = 45.dp.toPx()
                                val edge = 50.dp.toPx()
                                val pointerY = handleTop + change.position.y
                                dragScroll = when {
                                    pointerY < listEdges[0] + edge -> -1
                                    pointerY > listEdges[1] - edge -> 1
                                    else -> 0
                                }
                                if (dragOffset > threshold && controller.moveCurrency(code, 1))
                                    dragOffset -= threshold
                                if (dragOffset < -threshold && controller.moveCurrency(code, -1))
                                    dragOffset += threshold
                            }
                        }, tint = p[ColorRole.ICON])
                    TextButton({ removalUnavailable = !controller.removeCurrency(code) },
                        enabled = settings.selected.size > 1) { Text("×") }
                }
            }
        }
        item { Text(tr(russian, "ДОБАВИТЬ ВАЛЮТУ", "ADD CURRENCY"),
            Modifier.padding(top = 16.dp), color = p[ColorRole.MUTED]) }
        items(available, key = { it.code }) { info ->
            Surface(onClick = { controller.edit { it.copy(selected = it.selected + info.code) } },
                color = p[ColorRole.ROW], shape = RoundedCornerShape(16.dp)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    FlagIcon(info, 24.dp)
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text(info.code, fontWeight = FontWeight.Bold)
                        Text(info.name(russian), style = MaterialTheme.typography.bodySmall, color = p[ColorRole.MUTED])
                    }
                    Text("+", fontSize = 24.sp)
                }
            }
        }
    }
}

@Composable private fun Info(message: String, p: DesktopPalette, warning: Boolean = false) {
    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp),
        color = p[if (warning) ColorRole.WARNING else ColorRole.INFO], shape = RoundedCornerShape(16.dp)) {
        Text(message, Modifier.padding(12.dp), color = p[if (warning) ColorRole.WARNING_TEXT else ColorRole.INFO_TEXT],
            style = MaterialTheme.typography.bodySmall)
    }
}

private fun rateTime(snapshot: RateSnapshot, locale: Locale): String =
    if (snapshot.timestampPrecision == "date") DateTimeFormatter.ofPattern("dd.MM.yyyy", locale)
        .format(LocalDate.ofEpochDay(snapshot.rateTime / 86_400))
    else DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm", locale).withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochSecond(snapshot.rateTime))

private fun readClipboard(): String? = runCatching {
    Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as String
}.getOrNull()
private fun writeClipboard(value: String) = runCatching {
    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(value), null)
}.isSuccess

@Composable private fun AppearanceScreen(controller: DesktopController, settings: UserSettings,
    russian: Boolean, p: DesktopPalette, back: () -> Unit,
    editorActive: (Boolean) -> Unit, onEditorEscape: ((() -> Unit)?) -> Unit) {
    val editorSmoke = SteamBuild.testOption("SECOND_MONITOR") == "1" &&
        SteamBuild.testOption("THEME_EDITOR") == "1"
    val smokePreset = remember(editorSmoke) {
        if (editorSmoke) ThemePreset(id = "smoke-preview", name = "Preview") else null
    }
    var draft by remember { mutableStateOf<ThemePreset?>(smokePreset) }
    var name by remember { mutableStateOf(smokePreset?.name.orEmpty()) }
    var darkEditor by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<ThemePreset?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var initialDraft by remember { mutableStateOf<ThemePreset?>(smokePreset) }
    var initialName by remember { mutableStateOf(smokePreset?.name.orEmpty()) }
    LaunchedEffect(draft != null) { editorActive(draft != null) }
    DisposableEffect(Unit) { onDispose { editorActive(false) } }
    fun leaveEditor() {
        if (draft == null) back()
        else if (draft == initialDraft && name == initialName) draft = null
        else confirmDiscard = true
    }
    if (draft == null) Header(tr(russian, "Оформление", "Appearance"), ::leaveEditor, p)
    if (draft == null) {
        LazyColumn(Modifier.fillMaxSize().onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown &&
                (event.nativeKeyEvent as? AwtKeyEvent)?.keyCode == AwtKeyEvent.VK_ESCAPE) {
                leaveEditor(); true
            } else false
        }, verticalArrangement = Arrangement.spacedBy(9.dp),
            contentPadding = PaddingValues(bottom = 20.dp)) {
            item {
                Text(tr(russian, "Стандартная тема", "Standard theme"), style = MaterialTheme.typography.titleLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("system" to tr(russian, "Системная", "System"),
                        "light" to tr(russian, "Светлая", "Light"), "dark" to tr(russian, "Тёмная", "Dark")).forEach { (id, label) ->
                        FilterChip(settings.presetId == "default" && settings.theme == id,
                            { controller.edit { it.copy(presetId = "default", theme = id) } }, label = { Text(label) })
                    }
                }
            }
            item {
                Text(tr(russian, "Пользовательские темы", "Custom themes"), style = MaterialTheme.typography.titleLarge)
                Action(tr(russian, "Создать тему", "Create theme"), {
                    val basis = settings.preset
                    val light = ColorRole.entries.associate { it.name to basis.hex(it, false) }
                    val dark = ColorRole.entries.associate { it.name to basis.hex(it, true) }
                    draft = basis.copy(id = UUID.randomUUID().toString(),
                        name = tr(russian, "Новая тема", "New theme"),
                        light = light, dark = dark, baseLight = light, baseDark = dark,
                        mode = if (settings.presetId == "default") settings.theme else basis.mode)
                    name = draft!!.name
                    initialDraft = draft; initialName = name
                }, Modifier.fillMaxWidth())
            }
            items(settings.presets.filter { it.id != "default" }, key = { it.id }) { theme ->
                Surface(color = p[if (settings.presetId == theme.id) ColorRole.SELECTED else ColorRole.ROW],
                    shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            listOf(ColorRole.MAIN, ColorRole.BUTTON, ColorRole.SELECTED).forEach { role ->
                                Box(Modifier.padding(end = 4.dp).size(16.dp)
                                    .background(Color(0xFF000000 or theme.hex(role, p.dark).toLong(16)), RoundedCornerShape(5.dp)))
                            }
                            Text(theme.name, Modifier.weight(1f).padding(start = 8.dp),
                                style = MaterialTheme.typography.titleSmall, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            if (settings.presetId != theme.id)
                                TextButton({ controller.edit { it.copy(presetId = theme.id) } }) {
                                    Text(tr(russian, "Применить", "Apply"))
                                }
                            TextButton({ draft = theme; name = theme.name; initialDraft = theme; initialName = name }) {
                                Text(tr(russian, "Изменить", "Edit"))
                            }
                            TextButton({ exportTheme(theme)?.let { error = it } }) {
                                Text(tr(russian, "Экспорт", "Export"))
                            }
                            TextButton({ deleting = theme }) { Text(tr(russian, "Удалить", "Delete")) }
                        }
                    }
                }
            }
            item {
                Action(tr(russian, "Импортировать тему из файла", "Import theme from file"), {
                    val result = importTheme()
                    if (result == null) return@Action
                    when (result) {
                        is StyleFileCodec.DecodeResult.Success -> controller.edit { settingsNow ->
                            val imported = result.preset.copy(id = UUID.randomUUID().toString())
                            settingsNow.copy(presets = settingsNow.presets + imported, presetId = imported.id)
                        }
                        is StyleFileCodec.DecodeResult.Failure -> error = tr(russian,
                            "Файл темы повреждён или не поддерживается.", "The theme file is damaged or unsupported.")
                    }
                }, Modifier.fillMaxWidth(), secondary = true)
                error?.let { Info(it, p, warning = true) }
            }
        }
    } else {
        val current = draft!!
        ThemeEditor(current, name, darkEditor, russian,
            onName = { name = it }, onDark = { darkEditor = it }, onPreset = { draft = it },
            onCancel = ::leaveEditor, onEscapeHandler = onEditorEscape, onSave = {
                val updated = current.copy(name = name.trim())
                controller.edit { old ->
                    val others = old.presets.filter { it.id != updated.id }
                    old.copy(presets = others + updated, presetId = updated.id)
                }
                draft = null
            })
    }
    if (confirmDiscard) AlertDialog(onDismissRequest = { confirmDiscard = false },
        title = { Text(tr(russian, "Отменить изменения?", "Discard changes?")) },
        text = { Text(tr(russian, "Несохранённые изменения темы будут потеряны.",
            "Unsaved theme changes will be lost.")) },
        confirmButton = { TextButton({ draft = null; confirmDiscard = false }) {
            Text(tr(russian, "Отменить изменения", "Discard")) } },
        dismissButton = { TextButton({ confirmDiscard = false }) {
            Text(tr(russian, "Продолжить", "Keep editing")) } })
    deleting?.let { theme ->
        AlertDialog(onDismissRequest = { deleting = null },
            title = { Text(tr(russian, "Удалить тему?", "Delete theme?")) }, text = { Text(theme.name) },
            confirmButton = { TextButton({
                controller.edit { it.copy(presets = it.presets.filterNot { preset -> preset.id == theme.id },
                    presetId = if (it.presetId == theme.id) "default" else it.presetId) }
                deleting = null
            }) { Text(tr(russian, "Удалить", "Delete")) } },
            dismissButton = { TextButton({ deleting = null }) { Text(tr(russian, "Отмена", "Cancel")) } })
    }
}

private fun exportTheme(theme: ThemePreset): String? = runCatching {
    val chooser = JFileChooser().apply {
        selectedFile = java.io.File(StyleFileCodec.suggestedFileName(theme.name))
        fileFilter = FileNameExtensionFilter("Konlyut theme (*${StyleFileCodec.EXTENSION})", "json")
    }
    if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
        Files.write(chooser.selectedFile.toPath(), StyleFileCodec.encode(theme))
    }
}.exceptionOrNull()?.message

private fun importTheme(): StyleFileCodec.DecodeResult? {
    val chooser = JFileChooser().apply {
        fileFilter = FileNameExtensionFilter("Konlyut theme (*${StyleFileCodec.EXTENSION})", "json")
    }
    if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return null
    return runCatching { Files.newInputStream(chooser.selectedFile.toPath()).use(StyleFileCodec::decode) }
        .getOrElse { StyleFileCodec.DecodeResult.Failure(StyleFileCodec.Error.INVALID) }
}
