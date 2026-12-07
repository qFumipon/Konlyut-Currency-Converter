package com.maxim.currency.desktop

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.SmartButton
import androidx.compose.material.icons.filled.Input
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.maxim.currency.domain.ColorRole
import com.maxim.currency.domain.ThemePreset
import com.maxim.currency.data.CurrencyInfo
import java.awt.Color as AwtColor
import java.awt.event.KeyEvent as AwtKeyEvent

private data class ColorGroup(val ru: String, val en: String, val icon: ImageVector,
    val roles: List<ColorRole>)
private val colorGroups = listOf(
    ColorGroup("Основные цвета", "Basic colors", Icons.Default.Palette,
        listOf(ColorRole.MAIN, ColorRole.SECONDARY,
        ColorRole.STATUS, ColorRole.NAVIGATION, ColorRole.DIVIDER)),
    ColorGroup("Карточки валют", "Currency cards", Icons.Default.CreditCard,
        listOf(ColorRole.ROW, ColorRole.SELECTED,
        ColorRole.SELECTED_TEXT, ColorRole.BORDER)),
    ColorGroup("Текст и иконки", "Text and icons", Icons.Default.TextFields,
        listOf(ColorRole.TEXT, ColorRole.MUTED,
        ColorRole.ICON, ColorRole.DISABLED_TEXT)),
    ColorGroup("Кнопки", "Buttons", Icons.Default.SmartButton,
        listOf(ColorRole.BUTTON, ColorRole.ON_BUTTON, ColorRole.PRESSED, ColorRole.DISABLED)),
    ColorGroup("Поля ввода", "Input fields", Icons.Default.Input,
        listOf(ColorRole.INPUT, ColorRole.INPUT_TEXT, ColorRole.CURSOR)),
    ColorGroup("Окна и уведомления", "Windows and messages", Icons.Default.Notifications,
        listOf(ColorRole.DIALOG,
        ColorRole.DIALOG_TEXT, ColorRole.INFO, ColorRole.INFO_TEXT, ColorRole.WARNING,
        ColorRole.WARNING_TEXT, ColorRole.ERROR, ColorRole.ERROR_TEXT, ColorRole.SCRIM)),
    ColorGroup("Клавиатура Android", "Android keypad", Icons.Default.Input,
        listOf(ColorRole.KEYPAD, ColorRole.KEY,
            ColorRole.KEY_TEXT, ColorRole.KEY_ACTION, ColorRole.KEY_ACTION_TEXT)))

private fun t(ru: Boolean, a: String, b: String) = if (ru) a else b
private fun color(hex: String): Color = Color(0xFF000000 or hex.toLong(16))
internal fun contrastRatio(first: String, second: String): Float {
    val a = color(first).luminance()
    val b = color(second).luminance()
    return (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
}
internal fun paletteCoordinates(point: Offset, width: Int, height: Int): Pair<Float, Float> =
    (point.x / width.coerceAtLeast(1)).coerceIn(0f, 1f) to
        (1f - point.y / height.coerceAtLeast(1)).coerceIn(0f, 1f)

@Composable internal fun ThemeEditor(preset: ThemePreset, name: String, dark: Boolean, russian: Boolean,
    onName: (String) -> Unit, onDark: (Boolean) -> Unit, onPreset: (ThemePreset) -> Unit,
    onCancel: () -> Unit, onEscapeHandler: ((() -> Unit)?) -> Unit, onSave: () -> Unit) {
    var expanded by remember(preset.id) { mutableStateOf(emptySet<Int>()) }
    val panelSmoke = System.getenv("KONLYUT_TEST_SECOND_MONITOR") == "1" &&
        System.getenv("KONLYUT_TEST_COLOR_PANEL") == "1"
    var selected by remember(preset.id) { mutableStateOf(if (panelSmoke) ColorRole.BUTTON else null) }
    var colorBeforeEdit by remember(preset.id) {
        mutableStateOf(if (panelSmoke) preset.hex(ColorRole.BUTTON, dark) else "")
    }
    val undo = remember(preset.id) { mutableStateListOf<ThemePreset>() }
    val redo = remember(preset.id) { mutableStateListOf<ThemePreset>() }
    fun change(next: ThemePreset) {
        if (next == preset) return
        undo.add(preset)
        if (undo.size > 80) undo.removeAt(0)
        redo.clear()
        onPreset(next)
    }
    fun undoAction() { if (undo.isNotEmpty()) { redo.add(preset); onPreset(undo.removeAt(undo.lastIndex)) } }
    fun redoAction() { if (redo.isNotEmpty()) { undo.add(preset); onPreset(redo.removeAt(redo.lastIndex)) } }
    fun dismissColor() {
        selected?.let { onPreset(preset.withColor(it, dark, colorBeforeEdit)) }
        selected = null
    }
    val currentEscape by rememberUpdatedState<() -> Unit>({
        if (selected != null) dismissColor() else onCancel()
    })
    DisposableEffect(Unit) {
        onEscapeHandler { currentEscape() }
        onDispose { onEscapeHandler(null) }
    }
    Column(Modifier.fillMaxSize().onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) false
        else if ((event.nativeKeyEvent as? AwtKeyEvent)?.keyCode == AwtKeyEvent.VK_ESCAPE) false
        else if (!event.isCtrlPressed) false else when (
            (event.nativeKeyEvent as? AwtKeyEvent)?.keyCode) {
            AwtKeyEvent.VK_Z -> { undoAction(); true }
            AwtKeyEvent.VK_Y -> { redoAction(); true }
            else -> false
        }
    }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(t(russian, "Редактор темы", "Theme editor"), Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium)
            TextButton({ change(preset.copy(light = preset.baseLight, dark = preset.baseDark)) }) {
                Text(t(russian, "Сбросить цвета", "Reset colors")) }
            TextButton(::undoAction, enabled = undo.isNotEmpty()) { Text("↶") }
            TextButton(::redoAction, enabled = redo.isNotEmpty()) { Text("↷") }
            TextButton(onCancel) { Text(t(russian, "Отмена", "Cancel")) }
            Button(onSave, enabled = name.isNotBlank() && name.length <= 50) {
                Text(t(russian, "Сохранить", "Save")) }
        }
        OutlinedTextField(name, { onName(it.take(50)) }, Modifier.fillMaxWidth(),
            label = { Text(t(russian, "Название темы", "Theme name")) }, singleLine = true)
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically) {
            listOf("system" to t(russian, "Системная", "System"),
                "light" to t(russian, "Светлая", "Light"),
                "dark" to t(russian, "Тёмная", "Dark")).forEach { (mode, label) ->
                FilterChip(preset.mode == mode, { change(preset.copy(mode = mode)) }, label = { Text(label) })
            }
            Spacer(Modifier.weight(1f))
            FilterChip(!dark, { onDark(false) }, label = { Text(t(russian, "Светлые", "Light colors")) })
            FilterChip(dark, { onDark(true) }, label = { Text(t(russian, "Тёмные", "Dark colors")) })
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth >= 600.dp) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (selected == null) ColorGroupList(preset, dark, russian, expanded, { expanded = it },
                    { selected = it; colorBeforeEdit = preset.hex(it, dark) },
                    Modifier.weight(1f).fillMaxHeight())
                else ColorPicker(selected!!, colorBeforeEdit,
                    (if (dark) preset.baseDark else preset.baseLight)[selected!!.name]
                        ?: if (dark) selected!!.dark else selected!!.light,
                    russian, Modifier.weight(1f).fillMaxHeight(),
                    preview = { onPreset(preset.withColor(selected!!, dark, it)) },
                    dismiss = ::dismissColor,
                    apply = { hex ->
                        if (hex != colorBeforeEdit) {
                            undo.add(preset.withColor(selected!!, dark, colorBeforeEdit))
                            if (undo.size > 80) undo.removeAt(0)
                            redo.clear()
                        }
                        selected = null
                    })
                ThemeLivePreview(preset, dark, russian, Modifier.weight(.9f)
                    .verticalScroll(rememberScrollState()))
            } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                if (selected == null) ColorGroupList(preset, dark, russian, expanded, { expanded = it },
                    { selected = it; colorBeforeEdit = preset.hex(it, dark) },
                    Modifier.fillMaxWidth().height(330.dp))
                else ColorPicker(selected!!, colorBeforeEdit,
                    (if (dark) preset.baseDark else preset.baseLight)[selected!!.name]
                        ?: if (dark) selected!!.dark else selected!!.light,
                    russian, Modifier.fillMaxWidth().height(450.dp),
                    preview = { onPreset(preset.withColor(selected!!, dark, it)) },
                    dismiss = ::dismissColor,
                    apply = { hex ->
                        if (hex != colorBeforeEdit) { undo.add(preset.withColor(selected!!, dark, colorBeforeEdit)); redo.clear() }
                        selected = null
                    })
                ThemeLivePreview(preset, dark, russian, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable private fun ColorGroupList(preset: ThemePreset, dark: Boolean, russian: Boolean,
    expanded: Set<Int>, onExpanded: (Set<Int>) -> Unit, onColor: (ColorRole) -> Unit,
    modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row {
            TextButton({ onExpanded(colorGroups.indices.toSet()) }) {
                Text(t(russian, "Развернуть все", "Expand all")) }
            TextButton({ onExpanded(emptySet()) }) {
                Text(t(russian, "Свернуть все", "Collapse all")) }
        }
        colorGroups.forEachIndexed { index, group ->
            Surface(onClick = { onExpanded(if (index in expanded) expanded - index else expanded + index) },
                shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surface) {
                Row(Modifier.fillMaxWidth().padding(9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(group.icon, null, Modifier.size(16.dp))
                    Text(if (russian) group.ru else group.en, Modifier.weight(1f).padding(start = 9.dp),
                        style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    Text(if (index in expanded) "⌄" else "›")
                }
            }
            if (index in expanded) group.roles.forEach { role ->
                Surface(onClick = { onColor(role) }, shape = RoundedCornerShape(9.dp),
                    color = MaterialTheme.colorScheme.surface) {
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(25.dp).background(color(preset.hex(role, dark)), RoundedCornerShape(5.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(5.dp)))
                        Text(if (russian) role.ru else role.en,
                            Modifier.weight(1f).padding(horizontal = 8.dp),
                            style = MaterialTheme.typography.bodySmall)
                        Text("#${preset.hex(role, dark)}", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable private fun ThemeLivePreview(preset: ThemePreset, dark: Boolean, russian: Boolean,
    modifier: Modifier) {
    fun c(role: ColorRole) = color(preset.hex(role, dark))
    Column(modifier.background(c(ColorRole.MAIN), RoundedCornerShape(14.dp))
        .border(1.dp, c(ColorRole.BORDER), RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(t(russian, "Предпросмотр в реальном времени", "Live preview"),
            color = c(ColorRole.MUTED), style = MaterialTheme.typography.bodySmall)
        if (contrastRatio(preset.hex(ColorRole.TEXT, dark), preset.hex(ColorRole.MAIN, dark)) < 4.5f ||
            contrastRatio(preset.hex(ColorRole.SELECTED_TEXT, dark), preset.hex(ColorRole.SELECTED, dark)) < 4.5f)
            Text(t(russian, "Низкий контраст текста", "Low text contrast"),
                color = c(ColorRole.WARNING_TEXT), modifier = Modifier.background(c(ColorRole.WARNING))
                    .padding(6.dp), style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(t(russian, "Курсы: 19:00", "Rates: 19:00"), Modifier.weight(1f),
                color = c(ColorRole.MUTED), style = MaterialTheme.typography.labelSmall)
            Icon(Icons.Default.Refresh, null, Modifier.size(15.dp), tint = c(ColorRole.ICON))
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Default.Settings, null, Modifier.size(15.dp), tint = c(ColorRole.ICON))
        }
        listOf(Triple("USD", "us", "1 000"), Triple("EUR", "eu", "917,75"),
            Triple("RUB", "ru", "82 869,71"), Triple("KZT", "kz", "457 821,30"))
            .forEachIndexed { index, (code, country, amount) ->
            val active = index == 0
            val textColor = c(if (active) ColorRole.SELECTED_TEXT else ColorRole.TEXT)
            Row(Modifier.fillMaxWidth().background(c(if (active) ColorRole.SELECTED else ColorRole.ROW),
                RoundedCornerShape(9.dp)).padding(horizontal = 8.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically) {
                FlagIcon(CurrencyInfo(code, code, code, country), 18.dp)
                Text(code, Modifier.weight(1f).padding(start = 7.dp), color = textColor,
                    style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                Text(amount, color = textColor, style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.background(c(ColorRole.BUTTON), RoundedCornerShape(9.dp)).padding(8.dp)) {
                Text(t(russian, "Кнопка", "Button"), color = c(ColorRole.ON_BUTTON))
            }
            Box(Modifier.background(c(ColorRole.INPUT), RoundedCornerShape(9.dp))
                .border(1.dp, c(ColorRole.BORDER), RoundedCornerShape(9.dp)).padding(8.dp)) {
                Text(t(russian, "Поле", "Input"), color = c(ColorRole.INPUT_TEXT))
            }
        }
        listOf(ColorRole.INFO to ColorRole.INFO_TEXT, ColorRole.WARNING to ColorRole.WARNING_TEXT,
            ColorRole.ERROR to ColorRole.ERROR_TEXT).forEach { (background, foreground) ->
            Text(if (russian) background.ru else background.en,
                Modifier.fillMaxWidth().background(c(background), RoundedCornerShape(8.dp)).padding(7.dp),
                color = c(foreground), style = MaterialTheme.typography.bodySmall)
        }
        Box(Modifier.fillMaxWidth().background(c(ColorRole.DIALOG), RoundedCornerShape(8.dp))
            .padding(8.dp)) { Text(t(russian, "Всплывающее окно", "Popup window"),
            color = c(ColorRole.DIALOG_TEXT)) }
    }
}

@Composable private fun ColorPicker(role: ColorRole, initial: String, base: String, russian: Boolean,
    modifier: Modifier, preview: (String) -> Unit, dismiss: () -> Unit, apply: (String) -> Unit) {
    var hex by remember(role, initial) { mutableStateOf(initial) }
    var hsv by remember(role, initial) { mutableStateOf(HsvColor.fromHex(initial)) }
    var rgb by remember(role, initial) { mutableStateOf(listOf(
        initial.substring(0,2).toInt(16).toString(), initial.substring(2,4).toInt(16).toString(),
        initial.substring(4,6).toInt(16).toString())) }
    fun update(next: String) {
        hex = next
        if (next.matches(Regex("[0-9A-F]{6}"))) {
            preview(next)
            val values = listOf(next.substring(0,2), next.substring(2,4), next.substring(4,6))
                .map { it.toInt(16) }
            rgb = values.map(Int::toString)
            hsv = HsvColor.fromHex(next, hsv)
        }
    }
    fun updateHsv(h: Float, s: Float, v: Float) {
        hsv = HsvColor(h.coerceIn(0f, 1f), s.coerceIn(0f, 1f), v.coerceIn(0f, 1f))
        hex = hsv.hex()
        rgb = (0..2).map { hex.substring(it * 2, it * 2 + 2).toInt(16).toString() }
        preview(hex)
    }
    val currentHue by rememberUpdatedState(hsv.hue)
    LaunchedEffect(role, initial) {
        if (System.getenv("KONLYUT_TEST_SECOND_MONITOR") == "1" &&
            System.getenv("KONLYUT_TEST_COLOR_PREVIEW") == "1") update("A02762")
    }
    Column(modifier.verticalScroll(rememberScrollState()).padding(end = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (russian) role.ru else role.en, Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium)
                    TextButton(dismiss) { Text(t(russian, "К группам", "Back to groups")) }
                }
                Text(t(russian, "Насыщенность и яркость", "Saturation and brightness"))
                Canvas(Modifier.fillMaxWidth().height(135.dp)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            fun move(point: Offset) {
                                val (saturation, brightness) = paletteCoordinates(point, size.width, size.height)
                                updateHsv(currentHue, saturation, brightness)
                            }
                            move(down.position)
                            down.consume()
                            do {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                    ?: break
                                move(change.position)
                                change.consume()
                            } while (change.pressed)
                        }
                    }) {
                    drawRect(Brush.horizontalGradient(listOf(Color.White,
                        Color(AwtColor.HSBtoRGB(hsv.hue,1f,1f)))))
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                    drawCircle(Color.White, 6.dp.toPx(), Offset(hsv.saturation*size.width,
                        (1-hsv.value)*size.height), style = Stroke(2.dp.toPx()))
                }
                Text(t(russian, "Оттенок", "Hue"))
                Slider(hsv.hue, { updateHsv(it, hsv.saturation, hsv.value) }, valueRange = 0f..1f,
                    modifier = Modifier.background(Brush.horizontalGradient(listOf(Color.Red,
                        Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)),
                        RoundedCornerShape(12.dp)))
                OutlinedTextField(hex, { update(it.removePrefix("#").uppercase().take(6)) },
                    label = { Text("HEX") }, prefix = { Text("#") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("R", "G", "B").forEachIndexed { index, label ->
                        OutlinedTextField(rgb[index], { input ->
                            val changed = input.filter(Char::isDigit).take(3)
                            rgb = rgb.toMutableList().apply { set(index, changed) }
                            val numbers = rgb.map(String::toIntOrNull)
                            if (numbers.all { it != null && it in 0..255 })
                                update(numbers.joinToString("") { "%02X".format(it) })
                        }, Modifier.weight(1f), label = { Text(label) }, singleLine = true)
                    }
                }
                if (hex.matches(Regex("[0-9A-F]{6}"))) Box(Modifier.fillMaxWidth().height(30.dp)
                    .background(color(hex), RoundedCornerShape(8.dp)))
                else Text(t(russian, "Некорректный цвет", "Invalid color"),
                    color = MaterialTheme.colorScheme.error)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton({ update(base) }) { Text(t(russian, "Сброс", "Reset")) }
                    TextButton(dismiss) { Text(t(russian, "Отмена", "Cancel")) }
                    TextButton({ apply(hex) }, enabled = hex.matches(Regex("[0-9A-F]{6}"))) {
                        Text(t(russian, "Применить", "Apply")) }
                }
    }
}
