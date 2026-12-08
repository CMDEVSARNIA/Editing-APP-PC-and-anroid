package com.editforge.core.model

enum class BackgroundKind { NONE, COLOR, BLUR, IMAGE }

/**
 * What fills the canvas around a main-track clip that doesn't cover it (CapCut's "Canvas"): plain
 * black, a colour, the clip itself blurred and zoomed to fill, or a picture.
 */
data class Background(
    val kind: BackgroundKind,
    /** 0xRRGGBB, for [BackgroundKind.COLOR]. */
    val color: Int = 0,
    /** 0–1, for [BackgroundKind.BLUR]. */
    val blur: Double = 0.5,
    /** The picture, for [BackgroundKind.IMAGE]. */
    val mediaId: String? = null,
) {
    /**
     * Blur strength as a Gaussian sigma, in pixels of the quarter-size frame both renderers blur
     * (cheap on phones, and the same look on Windows and Android).
     */
    val sigma: Double get() = 2.0 + blur.coerceIn(0.0, 1.0) * 18.0

    fun encode(): String = when (kind) {
        BackgroundKind.NONE -> "none"
        BackgroundKind.COLOR -> "color:" + String.format("%06X", color and 0xFFFFFF)
        BackgroundKind.BLUR -> "blur:" + String.format(java.util.Locale.US, "%.3f", blur.coerceIn(0.0, 1.0))
        BackgroundKind.IMAGE -> "image:" + mediaId.orEmpty()
    }

    companion object {
        val NONE = Background(BackgroundKind.NONE)
        /** CapCut's default blur. */
        val BLUR = Background(BackgroundKind.BLUR, blur = 0.5)
        /** Swatches offered in the inspector. */
        val SWATCHES = listOf(0x000000, 0xFFFFFF, 0xF2501D, 0xFFB547, 0x3DD6C6, 0x2F6BFF, 0x8E4BFF, 0xFF4F9A, 0x1F7A4D, 0x2B303B)

        fun decode(s: String?): Background? {
            if (s.isNullOrBlank()) return null
            val kind = s.substringBefore(':'); val arg = s.substringAfter(':', "")
            return when (kind) {
                "none" -> NONE
                "color" -> arg.toIntOrNull(16)?.let { Background(BackgroundKind.COLOR, color = it and 0xFFFFFF) }
                "blur" -> Background(BackgroundKind.BLUR, blur = arg.toDoubleOrNull()?.coerceIn(0.0, 1.0) ?: 0.5)
                "image" -> arg.takeIf { it.isNotEmpty() }?.let { Background(BackgroundKind.IMAGE, mediaId = it) }
                else -> null
            }
        }
    }
}
