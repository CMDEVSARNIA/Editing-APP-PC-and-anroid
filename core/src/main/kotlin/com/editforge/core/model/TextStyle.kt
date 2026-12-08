package com.editforge.core.model

import java.util.Locale

/** Fonts bundled with both apps (SIL OFL 1.1, Permanent Marker Apache 2.0). [file] is the same name on both. */
enum class TextFont(val label: String, val file: String) {
    CLEAN("Clean", "Outfit-Bold.ttf"),
    IMPACT("Impact", "Anton.ttf"),
    HEADLINE("Headline", "BebasNeue.ttf"),
    ELEGANT("Elegant", "PlayfairDisplay-Bold.ttf"),
    SCRIPT("Script", "Pacifico.ttf"),
    MARKER("Marker", "PermanentMarker.ttf"),
    COMIC("Comic", "Bangers.ttf"),
}

enum class TextAlign { LEFT, CENTER, RIGHT }

/**
 * How a text clip looks. Sizes are relative to the canvas ([LayerGeometry.fontPx] × [size]); the
 * outline and shadow are relative to the font size, so a style looks the same at any resolution.
 */
data class TextStyle(
    val font: TextFont = TextFont.CLEAN,
    val size: Double = 1.0,
    val color: Int = 0xFFFFFF,
    /** Outline width as a fraction of the font size; 0 = none. */
    val outline: Double = 0.1,
    val outlineColor: Int = 0x000000,
    val outlineOpacity: Double = 0.55,
    /** A box behind the text (a label/caption bar). */
    val box: Boolean = false,
    val boxColor: Int = 0x000000,
    val boxOpacity: Double = 0.7,
    val shadow: Boolean = false,
    val align: TextAlign = TextAlign.CENTER,
) {
    fun encode(): String = String.format(Locale.US, "1|%s|%.3f|%06X|%.3f|%06X|%.3f|%d|%06X|%.3f|%d|%s",
        font.name, size, color and 0xFFFFFF, outline, outlineColor and 0xFFFFFF, outlineOpacity,
        if (box) 1 else 0, boxColor and 0xFFFFFF, boxOpacity, if (shadow) 1 else 0, align.name)

    companion object {
        val DEFAULT = TextStyle()

        fun decode(s: String?): TextStyle? {
            val p = s?.split('|') ?: return null
            if (p.size < 12 || p[0] != "1") return null
            return runCatching {
                TextStyle(
                    TextFont.valueOf(p[1]), p[2].toDouble().coerceIn(0.2, 6.0), p[3].toInt(16), p[4].toDouble().coerceIn(0.0, 0.5),
                    p[5].toInt(16), p[6].toDouble().coerceIn(0.0, 1.0), p[7] == "1", p[8].toInt(16), p[9].toDouble().coerceIn(0.0, 1.0),
                    p[10] == "1", TextAlign.valueOf(p[11]),
                )
            }.getOrNull()
        }

        /** One-tap looks, like CapCut's text styles. */
        val PRESETS: List<Pair<String, TextStyle>> = listOf(
            "Classic" to DEFAULT,
            "Bold" to TextStyle(TextFont.IMPACT, size = 1.2, outline = 0.16, outlineOpacity = 1.0),
            "Caption" to TextStyle(color = 0xFFE14D, outline = 0.14, outlineOpacity = 1.0),
            "Label" to TextStyle(outline = 0.0, box = true, boxColor = 0x000000, boxOpacity = 0.75),
            "Light label" to TextStyle(color = 0x101318, outline = 0.0, box = true, boxColor = 0xFFFFFF, boxOpacity = 0.95),
            "Ember" to TextStyle(TextFont.HEADLINE, size = 1.4, color = 0xFFF6D6, outline = 0.0, box = true, boxColor = 0xF2501D, boxOpacity = 1.0),
            "Neon" to TextStyle(TextFont.HEADLINE, size = 1.4, color = 0x3DFFF0, outline = 0.08, outlineColor = 0xFF2BD6, outlineOpacity = 1.0),
            "Headline" to TextStyle(TextFont.HEADLINE, size = 1.6, outline = 0.0, shadow = true),
            "Elegant" to TextStyle(TextFont.ELEGANT, size = 1.1, outline = 0.0, shadow = true),
            "Script" to TextStyle(TextFont.SCRIPT, size = 1.2, outline = 0.0, shadow = true),
            "Comic" to TextStyle(TextFont.COMIC, size = 1.3, color = 0xFFD400, outline = 0.18, outlineOpacity = 1.0),
            "Marker" to TextStyle(TextFont.MARKER, size = 1.1, outline = 0.0, box = true, boxColor = 0x101318, boxOpacity = 0.6),
        )

        val COLORS = listOf(0xFFFFFF, 0x101318, 0xFFE14D, 0xFFB547, 0xF2501D, 0xFF4F9A, 0x8E4BFF, 0x2F6BFF, 0x3DD6C6, 0x3DD66B)
    }
}
