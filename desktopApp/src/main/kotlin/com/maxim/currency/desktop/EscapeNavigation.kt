package com.maxim.currency.desktop

import java.awt.Component
import java.awt.KeyEventDispatcher
import java.awt.Window
import java.awt.event.KeyEvent
import javax.swing.SwingUtilities

internal enum class EscapeAction { NONE, CANCEL_SHORTCUT, DISMISS_DIALOG, EDITOR_BACK, BACK_TO_SETTINGS, BACK_HOME }

internal fun escapeAction(screen: Screen, capturingShortcut: Boolean, dialogOpen: Boolean,
    editorOpen: Boolean): EscapeAction = when {
    capturingShortcut -> EscapeAction.CANCEL_SHORTCUT
    dialogOpen -> EscapeAction.DISMISS_DIALOG
    screen == Screen.HOME -> EscapeAction.NONE
    screen == Screen.SETTINGS && editorOpen -> EscapeAction.EDITOR_BACK
    screen == Screen.SETTINGS -> EscapeAction.BACK_HOME
    else -> EscapeAction.BACK_TO_SETTINGS
}

/** Handle window shortcuts before Compose focus dispatch. Other windows keep their keys. */
internal class ScopedEscapeDispatcher(private val mainWindow: () -> Window?,
    private val popupWindow: () -> Window?, private val mainEscape: () -> Boolean,
    private val popupEscape: () -> Boolean,
    private val mainKey: (KeyEvent) -> Boolean = { false }) : KeyEventDispatcher {
    private var held = false

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.VK_ESCAPE && event.id == KeyEvent.KEY_RELEASED) {
            held = false
            return false
        }
        val source = event.component as Component
        val target = if (source is Window) source else SwingUtilities.getWindowAncestor(source)
        if (target == null) return false
        if (event.keyCode != KeyEvent.VK_ESCAPE) {
            if (target != mainWindow() || !mainKey(event)) return false
            event.consume()
            return true
        }
        if (event.id != KeyEvent.KEY_PRESSED) return false
        val action = when (target) {
            popupWindow() -> popupEscape
            mainWindow() -> mainEscape
            else -> return false
        }
        if (held) { event.consume(); return true }
        if (!action()) return false
        held = true
        event.consume()
        return true
    }
}

/** Snapshot modifiers on press and finish the chord when its primary key is released. */
internal class ShortcutCapture {
    private var winDown = false
    private var pending: Pair<Int, String>? = null

    fun reset() {
        winDown = false
        pending = null
    }

    fun accept(event: KeyEvent): String? {
        val key = event.keyCode
        if (key == KeyEvent.VK_WINDOWS) {
            winDown = event.id == KeyEvent.KEY_PRESSED
            return null
        }
        if (event.id == KeyEvent.KEY_PRESSED && pending == null) {
            shortcutLabel(event, winDown)?.let { pending = key to it }
        }
        if (event.id != KeyEvent.KEY_RELEASED || pending?.first != key) return null
        val label = pending?.second
        pending = null
        return label
    }
}
