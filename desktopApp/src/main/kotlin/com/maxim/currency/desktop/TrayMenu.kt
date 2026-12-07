package com.maxim.currency.desktop

import com.maxim.currency.domain.ColorRole
import com.maxim.currency.domain.ThemePreset
import java.awt.*
import java.awt.event.*
import java.awt.geom.RoundRectangle2D
import javax.swing.*

internal fun workArea(config: GraphicsConfiguration): Rectangle {
    val r = config.bounds
    val insets = Toolkit.getDefaultToolkit().getScreenInsets(config)
    return Rectangle(r.x + insets.left, r.y + insets.top,
        r.width - insets.left - insets.right, r.height - insets.top - insets.bottom)
}

internal fun trayMenuPosition(anchor: Point, size: Dimension, area: Rectangle): Point {
    val left = if (anchor.x + size.width <= area.x + area.width) anchor.x else anchor.x - size.width
    val top = if (anchor.y + size.height + 4 <= area.y + area.height) anchor.y + 4 else anchor.y - size.height - 4
    return Point(left.coerceIn(area.x, maxOf(area.x, area.x + area.width - size.width)),
        top.coerceIn(area.y, maxOf(area.y, area.y + area.height - size.height)))
}

/** Keep the native notification icon. The menu window exists only while it is open. */
internal class TrayMenu {
    private var dialog: JDialog? = null

    fun close() {
        dialog?.dispose()
        dialog = null
    }

    fun show(anchor: Point, config: GraphicsConfiguration, preset: ThemePreset, dark: Boolean, russian: Boolean,
        home: () -> Unit, settings: () -> Unit, exit: () -> Unit) {
        close()
        val popup = JDialog(null as Frame?, "", false, config)
        dialog = popup
        popup.isUndecorated = true
        popup.isAlwaysOnTop = true
        popup.type = Window.Type.POPUP
        popup.contentPane = trayMenuContent(preset, dark, russian) { index ->
            close()
            when (index) { 0 -> home(); 1 -> settings(); 2 -> exit() }
        }
        popup.rootPane.registerKeyboardAction({ close() }, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW)
        popup.addWindowFocusListener(object : WindowAdapter() {
            override fun windowLostFocus(e: WindowEvent) { if (dialog === popup) close() }
        })
        popup.pack()
        if (config.device.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSPARENT)) {
            popup.shape = RoundRectangle2D.Float(0f, 0f, popup.width.toFloat(), popup.height.toFloat(), 16f, 16f)
        }
        popup.location = trayMenuPosition(anchor, popup.size, workArea(config))
        popup.isVisible = true
        popup.requestFocus()
    }
}

internal fun trayMenuContent(preset: ThemePreset, dark: Boolean, russian: Boolean, action: (Int) -> Unit): JPanel {
    fun color(role: ColorRole) = Color(preset.hex(role, dark).toInt(16))
    val panel = JPanel()
    panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)
    panel.background = color(ColorRole.DIALOG)
    panel.border = BorderFactory.createEmptyBorder(5, 5, 5, 5)
    val labels = if (russian) listOf("Открыть конвертер", "Настройки", "Выход") else
        listOf("Open converter", "Settings", "Exit")
    val glyphs = listOf("\uE80F", "\uE713", "\uE8BB")
    for ((index, label) in labels.withIndex()) {
        if (index == 2) {
            panel.add(Box.createVerticalStrut(3))
            panel.add(JSeparator().apply {
                foreground = color(ColorRole.DIVIDER)
                maximumSize = Dimension(Int.MAX_VALUE, 1)
            })
            panel.add(Box.createVerticalStrut(3))
        }
        val button = object : JButton() {
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                if (model.isRollover || isFocusOwner || model.isPressed) {
                    g2.color = color(if (model.isPressed) ColorRole.PRESSED else ColorRole.SELECTED)
                    g2.fillRoundRect(0, 0, width, height, 9, 9)
                }
                g2.dispose()
                super.paintComponent(g)
            }
        }
        button.apply {
            layout = BorderLayout(12, 0)
            isOpaque = false
            isContentAreaFilled = false
            isFocusPainted = false
            isRolloverEnabled = true
            border = BorderFactory.createEmptyBorder(0, 11, 0, 12)
            preferredSize = Dimension(192, 34)
            maximumSize = preferredSize
            accessibleContext.accessibleName = label
            add(JLabel(glyphs[index]).apply {
                font = Font("Segoe MDL2 Assets", Font.PLAIN, 15)
                foreground = color(ColorRole.ICON)
            }, BorderLayout.WEST)
            add(JLabel(label).apply {
                font = Font("Segoe UI", Font.PLAIN, 13)
                foreground = color(ColorRole.DIALOG_TEXT)
            })
            addActionListener { action(index) }
        }
        panel.add(button)
    }
    return panel
}
