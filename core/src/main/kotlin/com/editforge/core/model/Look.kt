package com.editforge.core.model

import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * A colour grade on gamma-encoded RGB (0–1), the space both renderers hand frames over in (FFmpeg's
 * RGB formats; Media3's default SDR working space). Filters and the Adjust sliders are both tones.
 */
data class Tone(
    val exposure: Double = 0.0,
    val temperature: Double = 0.0,
    val tint: Double = 0.0,
    val brightness: Double = 0.0,
    val contrast: Double = 0.0,
    val highlights: Double = 0.0,
    val shadows: Double = 0.0,
    val saturation: Double = 0.0,
    val fade: Double = 0.0,
    val sepia: Double = 0.0,
    /** Colour added to the shadows / highlights (split toning), as RGB offsets. */
    val shadowTint: Triple<Double, Double, Double>? = null,
    val highlightTint: Triple<Double, Double, Double>? = null,
) {
    val isNeutral: Boolean get() = this == Tone()

    /** Applies the tone to [c] (r, g, b) in place. */
    fun apply(c: DoubleArray) {
        if (exposure != 0.0) { val k = 2.0.pow(exposure); for (i in 0..2) c[i] *= k }
        if (temperature != 0.0) { c[0] *= 1 + 0.25 * temperature; c[1] *= 1 + 0.04 * temperature; c[2] *= 1 - 0.25 * temperature }
        if (tint != 0.0) { c[1] *= 1 - 0.14 * tint; c[0] *= 1 + 0.03 * tint; c[2] *= 1 + 0.03 * tint }
        if (brightness != 0.0) { val g = 2.0.pow(-0.8 * brightness); for (i in 0..2) c[i] = c[i].coerceIn(0.0, 1.0).pow(g) }
        if (contrast != 0.0) { val k = 1 + contrast * (if (contrast > 0) 0.8 else 0.6); for (i in 0..2) c[i] = 0.5 + (c[i] - 0.5) * k }
        if (highlights != 0.0 || shadows != 0.0 || shadowTint != null || highlightTint != null) {
            val l = luma(c).coerceIn(0.0, 1.0)
            val hw = smoothstep(0.45, 1.0, l); val sw = 1 - smoothstep(0.0, 0.55, l)
            for (i in 0..2) c[i] += highlights * 0.22 * hw + shadows * 0.22 * sw
            shadowTint?.let { t -> c[0] += t.first * (1 - l); c[1] += t.second * (1 - l); c[2] += t.third * (1 - l) }
            highlightTint?.let { t -> c[0] += t.first * l; c[1] += t.second * l; c[2] += t.third * l }
        }
        if (sepia != 0.0) {
            val r = 0.393 * c[0] + 0.769 * c[1] + 0.189 * c[2]
            val g = 0.349 * c[0] + 0.686 * c[1] + 0.168 * c[2]
            val b = 0.272 * c[0] + 0.534 * c[1] + 0.131 * c[2]
            c[0] += (r - c[0]) * sepia; c[1] += (g - c[1]) * sepia; c[2] += (b - c[2]) * sepia
        }
        if (saturation != 0.0) { val l = luma(c); for (i in 0..2) c[i] = l + (c[i] - l) * (1 + saturation) }
        if (fade != 0.0) for (i in 0..2) c[i] = c[i] * (1 - 0.22 * fade) + 0.14 * fade
    }

    private companion object {
        fun luma(c: DoubleArray) = 0.299 * c[0] + 0.587 * c[1] + 0.114 * c[2]
        fun smoothstep(a: Double, b: Double, x: Double): Double { val t = ((x - a) / (b - a)).coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }
    }
}

/** One-tap colour filters, applied at a strength from 0 to 1. */
enum class FilterPreset(val label: String, val tone: Tone) {
    VIVID("Vivid", Tone(saturation = 0.35, contrast = 0.15)),
    WARM("Warm", Tone(temperature = 0.45, saturation = 0.08)),
    COOL("Cool", Tone(temperature = -0.45, tint = -0.05)),
    BW("B&W", Tone(saturation = -1.0, contrast = 0.15)),
    NOIR("Noir", Tone(saturation = -1.0, contrast = 0.5, exposure = -0.15, shadows = -0.2)),
    VINTAGE("Vintage", Tone(sepia = 0.45, fade = 0.45, contrast = -0.1, temperature = 0.2)),
    FILM("Film", Tone(fade = 0.25, saturation = -0.1, shadowTint = Triple(-0.03, 0.02, 0.06), highlightTint = Triple(0.06, 0.03, -0.04))),
    TEAL_ORANGE("Cinematic", Tone(saturation = 0.15, contrast = 0.1, shadowTint = Triple(-0.08, 0.03, 0.1), highlightTint = Triple(0.1, 0.04, -0.08))),
    PASTEL("Pastel", Tone(saturation = -0.35, brightness = 0.25, fade = 0.3)),
    MOODY("Moody", Tone(exposure = -0.25, saturation = -0.3, contrast = 0.2, temperature = -0.2, shadows = -0.1)),
    GOLDEN("Golden", Tone(temperature = 0.35, highlights = 0.25, saturation = 0.15, tint = 0.05)),
    FADED("Faded", Tone(fade = 0.6, saturation = -0.25)),
}

/** The Adjust sliders: −1…1 (0 = unchanged), except fade, vignette and sharpen (0…1). */
data class Adjust(
    val brightness: Double = 0.0,
    val contrast: Double = 0.0,
    val saturation: Double = 0.0,
    val exposure: Double = 0.0,
    val temperature: Double = 0.0,
    val tint: Double = 0.0,
    val highlights: Double = 0.0,
    val shadows: Double = 0.0,
    val fade: Double = 0.0,
    val vignette: Double = 0.0,
    val sharpen: Double = 0.0,
) {
    val tone: Tone get() = Tone(exposure, temperature, tint, brightness, contrast, highlights, shadows, saturation, fade)
    internal val values: List<Double> get() = listOf(brightness, contrast, saturation, exposure, temperature, tint, highlights, shadows, fade, vignette, sharpen)

    companion object {
        val NONE = Adjust()
        internal fun of(v: List<Double>): Adjust {
            fun s(i: Int) = v.getOrElse(i) { 0.0 }.coerceIn(-1.0, 1.0)
            fun u(i: Int) = v.getOrElse(i) { 0.0 }.coerceIn(0.0, 1.0)
            return Adjust(s(0), s(1), s(2), s(3), s(4), s(5), s(6), s(7), u(8), u(9), u(10))
        }
    }
}

/** Video effects (CapCut's "Effects" tab), each with an amount 0–1 unless [hasAmount] is false. */
enum class EffectKind(val label: String, val hasAmount: Boolean = true, val defaultAmount: Double = 0.5,
                      /** Changes over time (runs on the clip's own clock; these are what an Effects-track clip offers). */
                      val moving: Boolean = false, val hint: String = "",
                      /**
                       * Drawn over the picture ([Overlays]) rather than changing it: only on the Effects
                       * track, where it covers the whole canvas.
                       */
                      val overlay: Boolean = false,
                      /**
                       * Needs the person found in the clip ([com.editforge.core.person.PersonFx]): works on the
                       * clip's own picture, so not on the Effects track.
                       */
                      val person: Boolean = false) {
    MIRROR("Mirror", hasAmount = false, defaultAmount = 1.0, hint = "Left half mirrored onto the right"),
    PIXELATE("Pixelate", defaultAmount = 0.4, hint = "Big square pixels"),
    BLUR("Blur", defaultAmount = 0.4, hint = "Soft focus"),
    RGB_SPLIT("RGB split", defaultAmount = 0.4, hint = "Colour fringes"),
    GRAIN("Grain", defaultAmount = 0.4, hint = "Film noise"),
    GLOW("Glow", hint = "Bright parts bloom into a soft, dreamy glow"),
    FISHEYE("Fisheye", hint = "Lens bulge: the middle swells, the edges curve"),
    SPLIT("Split screen", defaultAmount = 0.25, hint = "The picture tiled 2×2, 3×3 or 4×4"),
    EDGE_GLOW("Edge glow", hint = "Outlines light up in neon"),
    NEGATIVE("Negative", hasAmount = false, defaultAmount = 1.0, hint = "Colours inverted, like a film negative"),
    SHAKE("Shake", moving = true, hint = "Handheld camera shake"),
    ZOOM_PULSE("Zoom pulse", moving = true, hint = "Punches in on a beat, about every ¾ s"),
    FLASH("Flash", moving = true, hint = "A white flash every second"),
    GLITCH("Glitch", moving = true, hint = "Bursts of jitter and colour tearing"),
    VHS("VHS", moving = true, hint = "Old tape: soft, washed out, colour bleed, scanlines, noise"),
    OLD_FILM("Old film", moving = true, hint = "Sepia, flicker and heavy grain"),
    STROBE("Strobe", moving = true, hint = "Blinks dark six times a second"),
    SWING("Swing", moving = true, hint = "The camera rocks side to side"),
    RAINBOW("Rainbow", moving = true, hint = "A spectrum of colour sweeps across"),
    LIGHT_LEAK("Light leak", moving = true, hint = "Warm light drifts across, like film leaking light"),
    ECHO("Echo", moving = true, hint = "Motion leaves fading trails"),
    SNOW("Snow", moving = true, overlay = true, hint = "Snowflakes drift down"),
    SPARKLE("Sparkles", moving = true, overlay = true, hint = "Stars twinkle across the picture"),
    HEARTS("Hearts", moving = true, overlay = true, hint = "Hearts float up"),
    FIREWORKS("Fireworks", moving = true, overlay = true, hint = "A burst of sparks every second"),
    LIGHTNING("Lightning", moving = true, overlay = true, hint = "A bolt strikes every 1.5 s, with a flash"),
    /** Drawn last, over everything else (moving effects included), so the bars stay put. */
    BARS("Cinematic bars", hint = "Black bars top and bottom, widescreen style"),
    CLONES("Clones", person = true, hint = "Two copies of the person, either side of them"),
    BLUR_BG("Blur background", person = true, hint = "The background blurred, the person sharp"),
    OUTLINE("Outline", defaultAmount = 0.3, person = true, hint = "A white stroke around the person"),
    CUTOUT("Remove background", hasAmount = false, defaultAmount = 1.0, person = true,
        hint = "Only the person stays: lower tracks show through"),
}

data class VideoEffect(val kind: EffectKind, val amount: Double)

/**
 * A clip's look: filter, adjustments, effects. Both renderers apply it in the same order: mirror,
 * pixelate, blur, colour (one 3D LUT made by [cube] from filter + adjustments), sharpen, RGB split,
 * vignette, grain. Sizes are fractions of the frame, so the look is the same at any resolution.
 */
data class Look(
    val filter: FilterPreset? = null,
    val strength: Double = 1.0,
    val adjust: Adjust = Adjust.NONE,
    /** At most one of each kind, in [EffectKind] order. */
    val effects: List<VideoEffect> = emptyList(),
) {
    val isEmpty: Boolean get() = !hasColor && adjust.vignette == 0.0 && adjust.sharpen == 0.0 && effects.isEmpty()

    /** Whether the colour LUT changes anything. */
    val hasColor: Boolean get() = (filter != null && strength > 0.0) || !adjust.tone.isNeutral

    fun effect(kind: EffectKind): VideoEffect? = effects.firstOrNull { it.kind == kind }

    fun withEffect(kind: EffectKind, amount: Double?): Look =
        copy(effects = (effects.filter { it.kind != kind } + listOfNotNull(amount?.let { VideoEffect(kind, it.coerceIn(0.0, 1.0)) }))
            .sortedBy { it.kind.ordinal })

    /** The colour of (r, g, b) after the filter (at [strength]) and the adjustments, clamped to 0–1. */
    fun color(r: Double, g: Double, b: Double): DoubleArray {
        val c = doubleArrayOf(r, g, b)
        filter?.let { f ->
            val o = c.copyOf(); f.tone.apply(o)
            for (i in 0..2) c[i] += (o[i] - c[i]) * strength
        }
        adjust.tone.apply(c)
        for (i in 0..2) c[i] = c[i].coerceIn(0.0, 1.0)
        return c
    }

    /**
     * The colour grade as an [n]³ lookup table, red slowest then green then blue: entry
     * ((r·n + g)·n + b) holds 3 values. Windows writes it as a .cube for FFmpeg's lut3d, Android hands
     * it to Media3's SingleColorLut, so both grade with exactly the same table.
     */
    fun cube(n: Int = LUT_SIZE): FloatArray {
        val out = FloatArray(n * n * n * 3)
        var k = 0
        for (r in 0 until n) for (g in 0 until n) for (b in 0 until n) {
            val c = color(r / (n - 1.0), g / (n - 1.0), b / (n - 1.0))
            out[k++] = c[0].toFloat(); out[k++] = c[1].toFloat(); out[k++] = c[2].toFloat()
        }
        return out
    }

    fun encode(): String = "1|" + (filter?.name ?: "-") + "|" + num(strength) + "|" +
        adjust.values.joinToString(",") { num(it) } + "|" + effects.joinToString(";") { it.kind.name + ":" + num(it.amount) }

    companion object {
        val NONE = Look()
        const val LUT_SIZE = 33

        private fun num(v: Double) = String.format(Locale.US, "%.3f", v)

        fun decode(s: String?): Look? {
            val p = s?.split('|') ?: return null
            if (p.size < 5 || p[0] != "1") return null
            return runCatching {
                Look(
                    filter = p[1].takeIf { it != "-" }?.let { n -> FilterPreset.entries.firstOrNull { it.name == n } },
                    strength = p[2].toDouble().coerceIn(0.0, 1.0),
                    adjust = Adjust.of(p[3].split(',').mapNotNull { it.toDoubleOrNull() }),
                    effects = p[4].split(';').filter { it.isNotBlank() }.mapNotNull { e ->
                        val (k, a) = e.split(':').let { it[0] to it.getOrNull(1)?.toDoubleOrNull() }
                        EffectKind.entries.firstOrNull { it.name == k }?.let { VideoEffect(it, (a ?: it.defaultAmount).coerceIn(0.0, 1.0)) }
                    }.distinctBy { it.kind }.sortedBy { it.kind.ordinal },
                )
            }.getOrNull()
        }

        // Effect sizes, shared by both renderers so they match. [w]/[h] are the frame's pixels.
        fun blurSigma(amount: Double, h: Int) = amount * 0.025 * h
        fun pixelBlock(amount: Double, h: Int) = (h * (0.008 + 0.06 * amount)).roundToInt().coerceAtLeast(2)
        fun rgbShift(amount: Double, w: Int) = (w * 0.015 * amount).roundToInt().coerceAtLeast(1)
        /** Grain: uniform noise added to brightness, ± this many 8-bit levels / 2 (FFmpeg `noise` strength). */
        fun grainStrength(amount: Double) = (amount * 48).roundToInt().coerceIn(1, 100)

        /**
         * Sharpen as a 3×3 kernel over 64 (identity + a·(identity − [1 2 1] blur)), a in quarter steps
         * so the kernel is whole numbers for FFmpeg's `convolution`. Row-major.
         */
        fun sharpenKernel(amount: Double): IntArray {
            val q = (amount * 6).roundToInt().coerceIn(0, 6)
            return intArrayOf(-q, -2 * q, -q, -2 * q, 64 + 12 * q, -2 * q, -q, -2 * q, -q)
        }

        /** Vignette: brightness factor cos⁴(angle·d), d = distance from the centre over the half-diagonal. */
        fun vignetteAngle(amount: Double) = amount * 0.95
        fun vignetteFactor(amount: Double, x: Double, y: Double, w: Double, h: Double): Double {
            val d = hypot(x - w / 2, y - h / 2) / hypot(w / 2, h / 2)
            return cos(min(vignetteAngle(amount) * d, PI / 2)).pow(4)
        }
    }
}
