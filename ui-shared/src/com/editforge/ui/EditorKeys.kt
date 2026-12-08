package com.editforge.ui

/**
 * Keyboard shortcuts the desktop window passes to the open editor (Compose only delivers keys to a
 * focused element, and nothing in the editor keeps focus).
 */
object EditorKeys {
    /** Play/pause from the playhead; null when no editor is open or nothing can play. */
    @Volatile var togglePlay: (() -> Unit)? = null
    /** True while a text field has focus, so Space types a space instead of playing. */
    @Volatile var typing: Boolean = false
}
