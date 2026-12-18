package com.editforge.android

import android.content.Context
import android.graphics.Matrix
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.ColorLut
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.SingleColorLut
import androidx.media3.common.Effect
import com.editforge.core.model.CameraTrack
import com.editforge.core.model.ChromaKey
import com.editforge.core.model.EffectKind
import com.editforge.core.model.Look
import com.editforge.core.model.Clip
import com.editforge.core.model.LayerGeometry
import com.editforge.core.model.Project
import com.editforge.core.model.Media
import com.editforge.core.model.RenderPlan

/**
 * Chroma key as a Media3 shader, written to match the Windows renderer (FFmpeg `chromakey` with
 * `blend`, then `despill` with mix 0.5): same chroma distance, same soft edge, same spill removal.
 * Media3's default SDR working space keeps frames gamma-encoded (its input shader passes SDR colours
 * through unchanged), which is what FFmpeg's maths runs on too, so no conversion is needed.
 */
@UnstableApi
class ChromaKeyEffect(private val key: ChromaKey) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = ChromaKeyProgram(key, useHdr)
}

@UnstableApi
internal class ChromaKeyProgram(key: ChromaKey, useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {
    private val program: GlProgram = try {
        GlProgram(VERTEX, FRAGMENT)
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }

    init {
        program.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        val r = key.r / 255f; val g = key.g / 255f; val b = key.b / 255f
        program.setFloatsUniform("uKeyUV", floatArrayOf(
            -0.168736f * r - 0.331264f * g + 0.5f * b + 0.5f,
            0.5f * r - 0.418688f * g - 0.081312f * b + 0.5f,
        ))
        program.setFloatUniform("uSimilarity", key.similarity.toFloat())
        program.setFloatUniform("uBlend", key.smoothness.toFloat())
        program.setFloatUniform("uSpill", key.spill.toFloat())
        program.setFloatUniform("uGreen", if (key.greenScreen) 1f else 0f)
    }

    override fun configure(inputWidth: Int, inputHeight: Int) = Size(inputWidth, inputHeight)

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            program.use()
            program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try { program.delete() } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e) }
    }

    companion object {
        const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vTexSamplingCoord;
void main() {
  gl_Position = aFramePosition;
  vTexSamplingCoord = aFramePosition.xy * 0.5 + 0.5;
}
"""
        const val FRAGMENT = """
precision mediump float;
uniform sampler2D uTexSampler;
uniform vec2 uKeyUV;
uniform float uSimilarity;
uniform float uBlend;
uniform float uSpill;
uniform float uGreen;
varying vec2 vTexSamplingCoord;
void main() {
  vec4 src = texture2D(uTexSampler, vTexSamplingCoord);
  vec3 c = src.rgb;
  float u = -0.168736 * c.r - 0.331264 * c.g + 0.5 * c.b + 0.5;
  float v = 0.5 * c.r - 0.418688 * c.g - 0.081312 * c.b + 0.5;
  vec2 d = vec2(u, v) - uKeyUV;
  float diff = sqrt(dot(d, d) / 2.0);
  float a = uBlend > 0.0001 ? clamp((diff - uSimilarity) / uBlend, 0.0, 1.0) : step(uSimilarity, diff);
  if (uGreen > 0.5) {
    c.g -= uSpill * max(c.g - 0.5 * (c.r + c.b), 0.0);
  } else {
    c.b -= uSpill * max(c.b - 0.5 * (c.r + c.g), 0.0);
  }
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), src.a * a);
}
"""
    }
}

/**
 * Opacity per frame ([Clip.opacityAt], keyframed or fixed): scales the layer's alpha so what's
 * below shows through, like FFmpeg's alpha scaling on Windows.
 */
@UnstableApi
class OpacityEffect(private val clip: Clip) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = OpacityProgram(clip, useHdr)
}

@UnstableApi
private class OpacityProgram(private val clip: Clip, useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {
    private val program: GlProgram = try {
        GlProgram(ChromaKeyProgram.VERTEX, FRAGMENT)
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }

    init {
        program.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
    }

    override fun configure(inputWidth: Int, inputHeight: Int) = Size(inputWidth, inputHeight)

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            program.use()
            program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            program.setFloatUniform("uAlpha", clip.opacityAt(presentationTimeUs.coerceIn(clip.startUs, clip.endUs - 1)).toFloat())
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try { program.delete() } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e) }
    }

    companion object {
        const val FRAGMENT = """
precision mediump float;
uniform sampler2D uTexSampler;
uniform float uAlpha;
varying vec2 vTexSamplingCoord;
void main() {
  vec4 src = texture2D(uTexSampler, vTexSamplingCoord);
  gl_FragColor = vec4(src.rgb, src.a * uAlpha);
}
"""
    }
}

/**
 * Camera tracking: maps the clip's crop window for the current moment ([CameraTrack.cropAt]) onto
 * the whole output frame. Frame timestamps are composition (timeline) time, so the window follows
 * the same source-time path the Windows renderer uses.
 */
@UnstableApi
class CameraEffect(
    private val clip: Clip, private val camera: CameraTrack, private val media: Media,
    private val outW: Int, private val outH: Int,
) : MatrixTransformation {
    override fun configure(inputWidth: Int, inputHeight: Int) = Size(outW, outH)

    override fun getMatrix(presentationTimeUs: Long): Matrix {
        val src = RenderPlan.sourceTimeUs(clip, presentationTimeUs)
        val r = camera.cropAt(src, media.width, media.height, outW, outH)
        // Normalized-device coordinates: x right, y up, the frame spans −1..1.
        val cx = ((r.x + r.w / 2) * 2 - 1).toFloat()
        val cy = (1 - (r.y + r.h / 2) * 2).toFloat()
        return Matrix().apply { setTranslate(-cx, -cy); postScale((1 / r.w).toFloat(), (1 / r.h).toFloat()) }
    }
}

/**
 * Places a layer by its four corners ([LayerGeometry.corners]): moved, scaled, rotated, pinned to a
 * tracked surface or following one. The whole input frame is mapped onto those corners with a
 * perspective matrix; the output is the canvas, transparent around the layer.
 */
@UnstableApi
class CornerPinEffect(
    private val project: Project, private val clip: Clip,
    private val outW: Int, private val outH: Int,
) : MatrixTransformation {
    override fun configure(inputWidth: Int, inputHeight: Int) = Size(outW, outH)

    override fun getMatrix(presentationTimeUs: Long): Matrix {
        val t = presentationTimeUs.coerceIn(clip.startUs, clip.endUs - 1)
        val c = LayerGeometry.corners(project, clip, t, outW, outH) ?: return Matrix()
        // Normalized-device coordinates: x right, y up; the input frame spans −1..1.
        val src = floatArrayOf(-1f, 1f, 1f, 1f, 1f, -1f, -1f, -1f)
        val dst = FloatArray(8) { i ->
            val p = c[i / 2]
            if (i % 2 == 0) (p.x / outW * 2 - 1).toFloat() else (1 - p.y / outH * 2).toFloat()
        }
        return Matrix().apply { setPolyToPoly(src, 0, dst, 0, 4) }
    }
}

/**
 * A clip's [Look] as Media3 effects, in the Windows renderer's order: mirror, pixelate, blur, colour
 * LUT (the same table, from [Look.cube]), sharpen, RGB split, vignette, grain, then the moving
 * effects (see [movingEffects]). Sizes come from the frame each shader is given, through the same
 * [Look] formulas FFmpeg's filters are set up with.
 *
 * [clockUs] is the timeline time the moving effects count from (the clip's start). With a [gate]
 * (an Effects-track clip, laid over everything beneath it), every step is on only for that time.
 */
@UnstableApi
fun lookEffects(look: Look, clockUs: Long = 0, gate: LongRange? = null): List<Effect> {
    if (look.isEmpty) return emptyList()
    val fx = mutableListOf<Effect>()
    val on: (Long) -> Boolean = if (gate == null) { _ -> true } else { t -> t in gate }
    fun shader(fragment: String, bind: (GlProgram, Long, Int, Int) -> Unit) = ShaderEffect(fragment, on, bind)
    if (look.effect(EffectKind.MIRROR) != null) fx += shader(MIRROR) { _, _, _, _ -> }
    look.effect(EffectKind.PIXELATE)?.takeIf { it.amount > 0 }?.let { e ->
        fx += shader(PIXELATE) { p, _, w, h -> val b = Look.pixelBlock(e.amount, h).toFloat(); p.setFloatsUniform("uBlock", floatArrayOf(b / w, b / h)) }
    }
    look.effect(EffectKind.BLUR)?.takeIf { it.amount > 0 }?.let { e ->
        for (horizontal in listOf(true, false)) fx += shader(BLUR) { p, _, w, h ->
            // 25 taps across ±3σ: one pixel apart for small blurs, spread out (with filtering) for big ones.
            val sigma = Look.blurSigma(e.amount, h).toFloat().coerceAtLeast(0.01f)
            val spacing = maxOf(1f, sigma / 4f)
            p.setFloatsUniform("uStep", if (horizontal) floatArrayOf(spacing / w, 0f) else floatArrayOf(0f, spacing / h))
            p.setFloatUniform("uSigma", sigma / spacing)
        }
    }
    if (look.hasColor) {
        val n = Look.LUT_SIZE
        val c = look.cube(n)
        fun b(v: Float) = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
        val cube = Array(n) { r -> Array(n) { g -> IntArray(n) { bl ->
            val k = ((r * n + g) * n + bl) * 3
            (0xFF shl 24) or (b(c[k]) shl 16) or (b(c[k + 1]) shl 8) or b(c[k + 2])
        } } }
        fx += if (gate == null) SingleColorLut.createFromCube(cube) else GatedLut(cube, gate)
    }
    val q = Look.sharpenKernel(look.adjust.sharpen)[0].let { -it }
    if (q > 0) fx += shader(SHARPEN) { p, _, w, h ->
        p.setFloatsUniform("uTexel", floatArrayOf(1f / w, 1f / h)); p.setFloatUniform("uQ", q.toFloat())
    }
    look.effect(EffectKind.RGB_SPLIT)?.takeIf { it.amount > 0 }?.let { e ->
        fx += shader(RGB_SPLIT) { p, _, w, _ -> p.setFloatUniform("uShift", Look.rgbShift(e.amount, w).toFloat() / w) }
    }
    if (look.adjust.vignette > 0) fx += shader(VIGNETTE) { p, _, w, h ->
        p.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat())); p.setFloatUniform("uAngle", Look.vignetteAngle(look.adjust.vignette).toFloat())
    }
    look.effect(EffectKind.GRAIN)?.takeIf { it.amount > 0 }?.let { e ->
        fx += shader(GRAIN) { p, t, w, h ->
            p.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat()))
            p.setFloatUniform("uSeed", ((t / 33_333) % 997).toFloat() * 1.37f)
            // FFmpeg's noise is ±strength/2 luma levels; in full-scale RGB that's ±strength/2/219.
            p.setFloatUniform("uStrength", Look.grainStrength(e.amount) / 219f)
        }
    }
    fx += stillExtras(look, on)
    fx += movingEffects(look, clockUs, on)
    barsEffect(look, on)?.let { fx += it }
    return fx
}

/** Just the look's colour grade (its LUT), e.g. for the blurred fill behind a graded clip. */
@UnstableApi
fun colorOnly(look: Look): List<Effect> = if (look.hasColor) lookEffects(Look(look.filter, look.strength, look.adjust.copy(vignette = 0.0, sharpen = 0.0))) else emptyList()

/**
 * A one-pass fragment shader effect; [bind] sets its uniforms for each frame (program, time µs, width,
 * height). While [active] says no (an Effects-track clip outside its time), frames pass unchanged.
 */
@UnstableApi
class ShaderEffect(
    private val fragment: String,
    private val active: (Long) -> Boolean,
    /** Uniform arrays, set straight through GL once the program's own uniforms are bound. */
    private val arrays: ((GlProgram, Long) -> Unit)?,
    private val bind: (GlProgram, Long, Int, Int) -> Unit,
) : GlEffect {
    constructor(fragment: String, active: (Long) -> Boolean, bind: (GlProgram, Long, Int, Int) -> Unit) : this(fragment, active, null, bind)
    constructor(fragment: String, bind: (GlProgram, Long, Int, Int) -> Unit) : this(fragment, { true }, null, bind)
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = ShaderProgram(fragment, active, bind, arrays, useHdr)
}

@UnstableApi
private class ShaderProgram(
    fragment: String, private val active: (Long) -> Boolean, private val bind: (GlProgram, Long, Int, Int) -> Unit,
    private val arrays: ((GlProgram, Long) -> Unit)?, useHdr: Boolean,
) : BaseGlShaderProgram(useHdr, 1) {
    private val program: GlProgram = compile(fragment)
    /** The pass-through, made the first time the effect is off. */
    private var copy: GlProgram? = null
    private var w = 1
    private var h = 1

    private fun compile(fragment: String) = try {
        GlProgram(ChromaKeyProgram.VERTEX, fragment).apply {
            setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size { w = inputWidth; h = inputHeight; return Size(inputWidth, inputHeight) }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val on = active(presentationTimeUs)
            val p = if (on) program else copy ?: compile(COPY).also { copy = it }
            p.use()
            p.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            if (on) bind(p, presentationTimeUs, w, h)
            p.bindAttributesAndUniforms()
            if (on) arrays?.invoke(p, presentationTimeUs)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try { program.delete(); copy?.delete() } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e) }
    }
}

/**
 * A colour table that is on only during [gate] (an Effects-track clip), and the identity table
 * otherwise. Media3 asks a [ColorLut] for its texture on every frame, so it can switch per frame.
 */
@UnstableApi
class GatedLut(private val cube: Array<Array<IntArray>>, private val gate: LongRange) : ColorLut {
    private var lut = -1
    private var identity = -1

    override fun getLutTextureId(presentationTimeUs: Long) = if (presentationTimeUs in gate) lut else identity
    override fun getLength(presentationTimeUs: Long) = cube.size

    override fun release() {
        if (lut != -1) GlUtil.deleteTexture(lut)
        if (identity != -1) GlUtil.deleteTexture(identity)
        lut = -1; identity = -1
    }

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        val n = cube.size
        try {
            lut = GlUtil.createTexture(bitmap(cube))
            identity = GlUtil.createTexture(bitmap(Array(n) { r -> Array(n) { g -> IntArray(n) { b ->
                fun v(i: Int) = (i * 255f / (n - 1) + 0.5f).toInt()
                (0xFF shl 24) or (v(r) shl 16) or (v(g) shl 8) or v(b)
            } } }))
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        return super.toGlShaderProgram(context, useHdr)
    }

    companion object {
        /** Media3's layout for a cube table (as [SingleColorLut] builds it): n wide, n² tall, red slowest. */
        fun bitmap(cube: Array<Array<IntArray>>): android.graphics.Bitmap {
            val n = cube.size
            val px = IntArray(n * n * n)
            for (r in 0 until n) for (g in 0 until n) for (b in 0 until n) px[b + n * (g + n * r)] = cube[r][g][b]
            return android.graphics.Bitmap.createBitmap(px, n, n * n, android.graphics.Bitmap.Config.ARGB_8888)
        }
    }
}

// Texture y runs upwards; FFmpeg's rows run downwards, so block grids are anchored at the top like FFmpeg's.
internal const val HEAD = """
precision highp float;
uniform sampler2D uTexSampler;
varying vec2 vTexSamplingCoord;
"""

internal const val COPY = HEAD + """
void main() {
  gl_FragColor = texture2D(uTexSampler, vTexSamplingCoord);
}
"""

private const val MIRROR = HEAD + """
void main() {
  vec2 p = vTexSamplingCoord;
  if (p.x > 0.5) p.x = 1.0 - p.x;
  gl_FragColor = texture2D(uTexSampler, p);
}
"""

/** FFmpeg `pixelize` (block average): 4×4 samples per block. */
private const val PIXELATE = HEAD + """
uniform vec2 uBlock;
void main() {
  vec2 p = vec2(vTexSamplingCoord.x, 1.0 - vTexSamplingCoord.y);
  vec2 cell = floor(p / uBlock) * uBlock;
  vec2 size = min(uBlock, vec2(1.0) - cell);
  vec4 s = vec4(0.0);
  for (int j = 0; j < 4; j++) {
    for (int i = 0; i < 4; i++) {
      vec2 q = cell + (vec2(float(i), float(j)) + 0.5) * 0.25 * size;
      s += texture2D(uTexSampler, vec2(q.x, 1.0 - q.y));
    }
  }
  gl_FragColor = s / 16.0;
}
"""

/** One direction of a Gaussian blur (FFmpeg `gblur`); run twice. */
internal const val BLUR = HEAD + """
uniform vec2 uStep;
uniform float uSigma;
void main() {
  vec4 sum = vec4(0.0);
  float total = 0.0;
  for (int i = -12; i <= 12; i++) {
    float x = float(i);
    float k = exp(-0.5 * x * x / (uSigma * uSigma));
    sum += k * texture2D(uTexSampler, vTexSamplingCoord + uStep * x);
    total += k;
  }
  gl_FragColor = sum / total;
}
"""

/** The 3×3 kernel of [Look.sharpenKernel] (FFmpeg `convolution` on R, G, B), alpha untouched. */
private const val SHARPEN = HEAD + """
uniform vec2 uTexel;
uniform float uQ;
void main() {
  vec2 p = vTexSamplingCoord;
  vec4 c = texture2D(uTexSampler, p);
  vec3 e = texture2D(uTexSampler, p + vec2(uTexel.x, 0.0)).rgb + texture2D(uTexSampler, p - vec2(uTexel.x, 0.0)).rgb
         + texture2D(uTexSampler, p + vec2(0.0, uTexel.y)).rgb + texture2D(uTexSampler, p - vec2(0.0, uTexel.y)).rgb;
  vec3 k = texture2D(uTexSampler, p + uTexel).rgb + texture2D(uTexSampler, p - uTexel).rgb
         + texture2D(uTexSampler, p + vec2(uTexel.x, -uTexel.y)).rgb + texture2D(uTexSampler, p + vec2(-uTexel.x, uTexel.y)).rgb;
  vec3 rgb = (c.rgb * (64.0 + 12.0 * uQ) - 2.0 * uQ * e - uQ * k) / 64.0;
  gl_FragColor = vec4(clamp(rgb, 0.0, 1.0), c.a);
}
"""

/** FFmpeg `rgbashift` with red moved left and blue right. */
internal const val RGB_SPLIT = HEAD + """
uniform float uShift;
void main() {
  vec2 p = vTexSamplingCoord;
  vec4 c = texture2D(uTexSampler, p);
  float r = texture2D(uTexSampler, vec2(min(p.x + uShift, 1.0), p.y)).r;
  float b = texture2D(uTexSampler, vec2(max(p.x - uShift, 0.0), p.y)).b;
  gl_FragColor = vec4(r, c.g, b, c.a);
}
"""

/** [Look.vignetteFactor]: cos⁴ falloff from the centre. */
private const val VIGNETTE = HEAD + """
uniform vec2 uSize;
uniform float uAngle;
void main() {
  vec4 c = texture2D(uTexSampler, vTexSamplingCoord);
  float d = length((vTexSamplingCoord - 0.5) * uSize) / length(uSize * 0.5);
  float f = cos(min(uAngle * d, 1.5707963));
  f = f * f;
  f = f * f;
  gl_FragColor = vec4(c.rgb * f, c.a);
}
"""

/** Uniform brightness noise that changes every frame (FFmpeg `noise` on luma, temporal + uniform). */
private const val GRAIN = HEAD + """
uniform vec2 uSize;
uniform float uSeed;
uniform float uStrength;
float hash(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }
void main() {
  vec4 c = texture2D(uTexSampler, vTexSamplingCoord);
  float n = hash(floor(vTexSamplingCoord * uSize) + vec2(uSeed, uSeed * 0.61)) - 0.5;
  gl_FragColor = vec4(clamp(c.rgb + n * uStrength, 0.0, 1.0), c.a);
}
"""
