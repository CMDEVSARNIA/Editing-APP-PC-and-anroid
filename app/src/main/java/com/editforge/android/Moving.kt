package com.editforge.android

import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.UnstableApi
import com.editforge.core.model.ClipSpan
import com.editforge.core.model.EffectKind
import com.editforge.core.model.Look
import com.editforge.core.model.Motion
import com.editforge.core.model.TransitionKind
import java.nio.ByteBuffer
import java.nio.ByteOrder

/*
 * The phone's moving effects, transitions and sound ramps. The numbers come from [Motion] (core), the
 * same formulas the Windows renderer gives FFmpeg, so a project looks and sounds alike on both.
 * Frame times here are timeline times (what Media3 gives the effects of a composition's items).
 */

/** Seconds on an effect's own clock ([clockUs] = its start) at timeline time [tUs]. */
private fun local(tUs: Long, clockUs: Long) = (tUs - clockUs) / 1_000_000.0

/** A different number for every frame (30 a second), the same on every layer, for noise and jitter. */
private fun frameSeed(tUs: Long) = ((tUs / 33_333) % 997).toFloat() * 1.37f

/** A repeatable 0..1 random number per frame (the glitch's jump), the same on every layer. */
internal fun frameRandom(tUs: Long): Double {
    var x = (tUs / 33_333) * 0x9E3779B97F4A7C15uL.toLong()
    x = x xor (x ushr 31); x *= -0x40a7b892e31b1a47L; x = x xor (x ushr 29)
    return ((x ushr 11).toDouble() / (1L shl 53).toDouble())
}

/**
 * The look's moving effects (shake, zoom pulse, flash, glitch, VHS, old film), in the look's order,
 * as the Windows renderer chains them after the rest of the look. [on] turns them off outside an
 * Effects-track clip's time.
 */
@UnstableApi
fun movingEffects(look: Look, clockUs: Long, on: (Long) -> Boolean): List<Effect> {
    val fx = mutableListOf<Effect>()
    fun crop(window: (Double, Long) -> Motion.Window) = ShaderEffect(CROP, on) { p, t, _, _ ->
        val w = window(local(t, clockUs), t)
        p.setFloatsUniform("uWin", floatArrayOf(w.x.toFloat(), w.y.toFloat(), w.w.toFloat(), w.h.toFloat()))
    }
    for (e in look.effects.filter { it.kind.moving && it.amount > 0 }) {
        val a = e.amount
        when (e.kind) {
            EffectKind.SHAKE -> fx += crop { s, _ -> Motion.shake(a, s) }
            EffectKind.ZOOM_PULSE -> fx += crop { s, _ -> Motion.zoomWindow(a, s) }
            EffectKind.FLASH -> fx += grade(on) { p, t, _, _ -> p.setFloatUniform("uAdd", Motion.flash(a, local(t, clockUs)).toFloat()) }
            EffectKind.GLITCH -> {
                fx += crop { s, t -> Motion.glitchWindow(s, frameRandom(t)) }
                fx += ShaderEffect(RGB_SPLIT, on) { p, t, w, _ ->
                    p.setFloatUniform("uShift", if (Motion.glitchBurst(local(t, clockUs))) Motion.glitchShift(a, w).toFloat() else 0f)
                }
                fx += grade(on) { p, t, _, _ ->
                    p.setFloatUniform("uSat", if (Motion.glitchBurst(local(t, clockUs))) Motion.GLITCH_SATURATION.toFloat() else 1f)
                }
            }
            EffectKind.VHS -> {
                fx += ShaderEffect(RGB_SPLIT, on) { p, _, w, _ -> p.setFloatUniform("uShift", Motion.vhsShift(a, w).toFloat()) }
                // Saturation is linear in RGB, so it can come after the blur (Windows: before) with the same result.
                for (horizontal in listOf(true, false)) fx += ShaderEffect(BLUR, on) { p, _, w, h ->
                    val sigma = Motion.vhsSigma(a, h).toFloat()
                    p.setFloatsUniform("uStep", if (horizontal) floatArrayOf(1f / w, 0f) else floatArrayOf(0f, 1f / h))
                    p.setFloatUniform("uSigma", sigma)
                }
                fx += grade(on) { p, t, w, h ->
                    p.setFloatUniform("uSat", Motion.vhsSaturation(a).toFloat())
                    noise(p, t, w, h, Motion.vhsNoise(a))
                    p.setFloatUniform("uPeriod", Motion.vhsLinePeriod(h).toFloat())
                    p.setFloatUniform("uDark", Motion.vhsLineDarkness(a).toFloat())
                }
            }
            EffectKind.OLD_FILM -> fx += grade(on) { p, t, w, h ->
                val m = Motion.sepia(a)
                p.setFloatsUniform("uR", floatArrayOf(m[0].toFloat(), m[1].toFloat(), m[2].toFloat()))
                p.setFloatsUniform("uG", floatArrayOf(m[3].toFloat(), m[4].toFloat(), m[5].toFloat()))
                p.setFloatsUniform("uB", floatArrayOf(m[6].toFloat(), m[7].toFloat(), m[8].toFloat()))
                p.setFloatUniform("uAdd", Motion.filmFlicker(a, local(t, clockUs)).toFloat())
                noise(p, t, w, h, Motion.filmNoise(a))
            }
            else -> movingExtra(e.kind, a, on) { t -> local(t, clockUs) }?.let { fx += it }
        }
    }
    return fx
}

private fun noise(p: GlProgram, t: Long, w: Int, h: Int, strength: Int) {
    p.setFloatUniform("uNoise", Motion.noiseAmplitude(strength).toFloat())
    p.setFloatUniform("uSeed", frameSeed(t))
    p.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat()))
}

/** The [GRADE] shader with everything neutral, then [bind] for what this effect changes. */
@UnstableApi
private fun grade(on: (Long) -> Boolean, bind: (GlProgram, Long, Int, Int) -> Unit) = ShaderEffect(GRADE, on) { p, t, w, h ->
    p.setFloatsUniform("uR", floatArrayOf(1f, 0f, 0f)); p.setFloatsUniform("uG", floatArrayOf(0f, 1f, 0f)); p.setFloatsUniform("uB", floatArrayOf(0f, 0f, 1f))
    p.setFloatUniform("uAdd", 0f); p.setFloatUniform("uSat", 1f)
    p.setFloatUniform("uNoise", 0f); p.setFloatUniform("uSeed", 0f); p.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat()))
    p.setFloatUniform("uPeriod", 0f); p.setFloatUniform("uDark", 0f)
    bind(p, t, w, h)
}

/**
 * A clip's transitions on the canvas-sized layer: a slide moves it (in from the right, out to the
 * left), a dissolve fades whichever of the two clips is drawn on top ([fadeIn]: this clip, coming in;
 * [fadeOut]: this clip, going out), and a dip to black darkens it. Null when it has none.
 */
@UnstableApi
fun transitionEffect(span: ClipSpan, fadeIn: Boolean, fadeOut: Boolean): Effect? {
    val enter = span.enter; val exit = span.exit
    if (enter == null && exit == null) return null
    return ShaderEffect(TRANSITION) { p, t, _, _ ->
        var shift = 0.0; var alpha = 1.0; var dark = 0.0
        if (enter != null) {
            val k = Motion.progress(enter, t)
            when (enter.kind) {
                TransitionKind.SLIDE -> shift += 1 - k
                TransitionKind.DISSOLVE -> if (fadeIn) alpha *= k
                TransitionKind.BLACK -> dark = maxOf(dark, 1 - k)
            }
        }
        if (exit != null) {
            val k = Motion.progress(exit, t)
            when (exit.kind) {
                TransitionKind.SLIDE -> shift -= k
                TransitionKind.DISSOLVE -> if (fadeOut) alpha *= 1 - k
                TransitionKind.BLACK -> dark = maxOf(dark, k)
            }
        }
        p.setFloatUniform("uShift", shift.toFloat())
        p.setFloatUniform("uAlpha", alpha.toFloat())
        p.setFloatUniform("uDark", dark.toFloat())
    }
}

/**
 * The sound's cross-fades and fades ([Motion.gain]) for one item of a clip that starts on the
 * timeline at [itemStartUs]. Media3 says where in the item playback starts after every seek
 * (the stream's position offset); from there the processor counts samples.
 */
@UnstableApi
class GainProcessor(private val span: ClipSpan, private val itemStartUs: Long) : BaseAudioProcessor() {
    private var startUs = 0L
    private var frames = 0L

    /** Whether there is anything to do: no transition and no fade, no processor needed. */
    val needed get() = span.enter != null || span.exit != null || span.clip.fadeInUs > 0 || span.clip.fadeOutUs > 0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        startUs = streamMetadata.positionOffsetUs.coerceAtLeast(0)
        frames = 0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val fmt = inputAudioFormat
        val float = fmt.encoding == C.ENCODING_PCM_FLOAT
        val sampleBytes = if (float) 4 else 2
        val frameBytes = sampleBytes * fmt.channelCount
        val n = inputBuffer.remaining() / frameBytes
        val out = replaceOutputBuffer(n * frameBytes).order(ByteOrder.nativeOrder())
        val input = inputBuffer.order(ByteOrder.nativeOrder())
        for (i in 0 until n) {
            val tUs = itemStartUs + startUs + (frames + i) * 1_000_000L / fmt.sampleRate
            val g = Motion.gain(span, tUs).toFloat()
            for (ch in 0 until fmt.channelCount) {
                if (float) out.putFloat(input.float * g)
                else out.putShort((input.short * g).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
        }
        frames += n
        inputBuffer.position(inputBuffer.limit())
        out.flip()
    }
}

// Texture y runs upwards; the windows' y runs downwards, like FFmpeg's rows.

/** A window of the frame scaled up to fill it (FFmpeg `crop` + `scale`, or `zoompan`). */
internal const val CROP = HEAD + """
uniform vec4 uWin;
void main() {
  vec2 q = vec2(uWin.x + vTexSamplingCoord.x * uWin.z, uWin.y + (1.0 - vTexSamplingCoord.y) * uWin.w);
  gl_FragColor = texture2D(uTexSampler, vec2(q.x, 1.0 - q.y));
}
"""

/**
 * Colour mixer rows (FFmpeg `colorchannelmixer`), a brightness lift (`hue` b), saturation (`hue` s,
 * around BT.601 luma), uniform noise that changes every frame (`noise`), and dark lines every
 * [uPeriod] rows from the top (`drawgrid`).
 */
internal const val GRADE = HEAD + """
uniform vec3 uR;
uniform vec3 uG;
uniform vec3 uB;
uniform float uAdd;
uniform float uSat;
uniform float uNoise;
uniform float uSeed;
uniform vec2 uSize;
uniform float uPeriod;
uniform float uDark;
float hash(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }
void main() {
  vec4 c = texture2D(uTexSampler, vTexSamplingCoord);
  vec3 rgb = vec3(dot(uR, c.rgb), dot(uG, c.rgb), dot(uB, c.rgb)) + uAdd;
  float y = dot(rgb, vec3(0.299, 0.587, 0.114));
  rgb = y + uSat * (rgb - y);
  if (uNoise > 0.0) {
    rgb += (hash(floor(vTexSamplingCoord * uSize) + vec2(uSeed, uSeed * 0.61)) - 0.5) * 2.0 * uNoise;
  }
  if (uPeriod > 0.0) {
    float row = floor((1.0 - vTexSamplingCoord.y) * uSize.y);
    if (mod(row, uPeriod) < 0.5) rgb *= 1.0 - uDark;
  }
  gl_FragColor = vec4(clamp(rgb, 0.0, 1.0), c.a);
}
"""

/** A layer moved sideways by [uShift] of the frame (transparent where it moved from), faded, darkened. */
internal const val TRANSITION = HEAD + """
uniform float uShift;
uniform float uAlpha;
uniform float uDark;
void main() {
  vec2 p = vec2(vTexSamplingCoord.x - uShift, vTexSamplingCoord.y);
  if (p.x < 0.0 || p.x > 1.0) {
    gl_FragColor = vec4(0.0);
  } else {
    vec4 c = texture2D(uTexSampler, p);
    gl_FragColor = vec4(c.rgb * (1.0 - uDark), c.a * uAlpha);
  }
}
"""
