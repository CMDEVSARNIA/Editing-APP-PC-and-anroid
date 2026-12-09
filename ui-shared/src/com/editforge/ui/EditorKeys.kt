package com.editforge.ui

import androidx.compose.ui.input.key.Key

/** A key press the desktop window passes on, with its modifiers (Ctrl means Cmd on a Mac). */
class KeyPress(val key: Key, val ctrl: Boolean = false, val shift: Boolean = false, val alt: Boolean = false)

/**
 * Keyboard shortcuts the desktop window passes to the open editor (Compose only delivers keys to a
 * focused element, and nothing in the editor keeps focus).
 */
object EditorKeys {
    /** Play/pause from the playhead; null when no editor is open or nothing can play. */
    @Volatile var togglePlay: (() -> Unit)? = null
    /** Every other editing shortcut; true when the key did something. Null when no editor is open. */
    @Volatile var handle: ((KeyPress) -> Boolean)? = null
    /** True while a text field has focus, so keys type instead of editing. */
    @Volatile var typing: Boolean = false

    /** The shortcuts, for the help list and tooltips. */
    val HELP = listOf(
        "Space" to "Play / pause", "K / L" to "Pause / play",
        "← →" to "One frame back / forward (Shift: one second)", "↑ ↓" to "Previous / next cut", "Home / End" to "Start / end",
        "Ctrl+B or S" to "Split at the playhead", "Q / W" to "Cut before / after the playhead and close the gap",
        "Del" to "Delete", "Shift+Del" to "Ripple delete (close the gap)", "Ctrl+D" to "Duplicate",
        "Ctrl+T" to "Transition on the nearest cut",
        "Ctrl+Z / Ctrl+Y" to "Undo / redo", "Ctrl + wheel, Ctrl+= / Ctrl+-" to "Zoom the timeline", "Shift+Z" to "Fit the project",
        "Esc" to "Deselect",
    )
}
