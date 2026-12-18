package com.editforge.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.opengl.GLES20
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.inspector.frame.FrameExtractor
import com.editforge.core.model.Clip
import com.editforge.core.model.EffectKind
import com.editforge.core.model.Look
import com.editforge.core.model.Media
import com.editforge.core.model.MediaKind
import com.editforge.core.model.RenderPlan
import com.editforge.core.person.PersonFrames
import com.editforge.core.person.PersonFx
import com.editforge.core.person.PersonMasks
import com.editforge.core.person.Segmenter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A media file's frames for finding the person: Media3's FrameExtractor, read in order, shrunk to
 * [Segmenter.SIZE]² on the GPU (a picture: decoded small with BitmapFactory).
 */
@UnstableApi
internal fun personFrames(context: Context, m: Media, file: File): PersonFrames? {
    val n = Segmenter.SIZE
    fun rgb(b: Bitmap): Triple<ByteArray, Int, Int> {
        val s = if (b.width == n && b.height == n) b else Bitmap.createScaledBitmap(b, n, n, true)
        val px = IntArray(n * n); s.getPixels(px, 0, n, 0, 0, n, n)
        val out = ByteArray(n * n * 3)
        for (i in px.indices) { val c = px[i]; out[i * 3] = (c shr 16).toByte(); out[i * 3 + 1] = (c shr 8).toByte(); out[i * 3 + 2] = c.toByte() }
        return Triple(out, n, n)
    }
    if (m.kind == MediaKind.IMAGE) {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        var sample = 1
        while (opts.outWidth / (sample * 2) >= n && opts.outHeight / (sample * 2) >= n) sample *= 2
        val b = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val frame = rgb(b)
        return object : PersonFrames {
            override fun frame(n: Int) = frame
            override fun close() {}
        }
    }
    // The extractor sets up a player, which wants a looper thread: build and close it on the main one.
    val main = Handler(Looper.getMainLooper())
    fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var r: Result<T>? = null
        val done = CountDownLatch(1)
        main.post { r = runCatching(block); done.countDown() }
        done.await(30, TimeUnit.SECONDS)
        return (r ?: error("main thread busy")).getOrThrow()
    }
    val ex = onMain {
        FrameExtractor.Builder(context, MediaItem.fromUri(Uri.fromFile(file)))
            .setSeekParameters(SeekParameters.EXACT)
            .setEffects(listOf(Presentation.createForWidthAndHeight(n, n, Presentation.LAYOUT_STRETCH_TO_FIT)))
            .build()
    }
    return object : PersonFrames {
        override fun frame(n0: Int): Triple<ByteArray, Int, Int>? {
            val ms = (n0 * 1000 / PersonMasks.FPS).toLong()
            if (ms * 1000 > m.durationUs) return null
            return runCatching { rgb(ex.getFrame(ms).get(20, TimeUnit.SECONDS).bitmap) }.getOrNull()
        }
        override fun close() { runCatching { onMain { ex.close() } } }
    }
}

/**
 * Person effects on a clip's own frames, right after the chroma key, as Windows draws them
 * (RenderGraph.person): clones, blurred background, outline, cut-out, from [PersonFx.layers] worked
 * out in Kotlin for the frame's source moment and uploaded as a texture.
 */
@UnstableApi
class PersonEffect(private val clip: Clip, private val media: Media, private val masks: PersonMasks) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = PersonProgram(clip, media, masks, useHdr)
}

@UnstableApi
private class PersonProgram(private val clip: Clip, private val media: Media, private val masks: PersonMasks, useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {
    private val look: Look = clip.look
    private val clones = look.effect(EffectKind.CLONES)
    private val blur = look.effect(EffectKind.BLUR_BG)
    private val person = program(PERSON)
    private val clonesProgram = clones?.let { program(CLONES) }
    private val blurProgram = blur?.let { program(BLUR) }
    private var maskTex = 0
    /** Scratch frames: [0] clones, [1] blur across, [2] blur down. */
    private var tex = IntArray(0)
    private var fbo = IntArray(0)
    private var w = 1
    private var h = 1
    private var shownKey = Long.MIN_VALUE
    private val timeline = PersonFx.Timeline(look, masks, media.width.coerceAtLeast(1), media.height.coerceAtLeast(1))
    private val upload: ByteBuffer = ByteBuffer.allocateDirect(PersonMasks.AREA * 4).order(ByteOrder.nativeOrder())

    private fun program(fragment: String) = try {
        GlProgram(ChromaKeyProgram.VERTEX, fragment).apply {
            setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        if (inputWidth != w || inputHeight != h || tex.isEmpty()) {
            free()
            w = inputWidth; h = inputHeight
            try {
                tex = IntArray(3) { GlUtil.createTexture(w, h, false) }
                fbo = IntArray(3) { GlUtil.createFboForTexture(tex[it]) }
                val t = IntArray(1); GLES20.glGenTextures(1, t, 0); maskTex = t[0]
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                shownKey = Long.MIN_VALUE
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e)
            }
        }
        return Size(inputWidth, inputHeight)
    }

    private fun draw(p: GlProgram) { p.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4) }

    /** The layers for the frame's source moment, uploaded unless the last frame used the same ones. */
    private fun layers(presentationTimeUs: Long) {
        val src = if (media.kind == MediaKind.IMAGE) 0L else RenderPlan.sourceTimeUs(clip, presentationTimeUs)
        val key = (src / 1e6 * PersonMasks.FPS * 8).toLong() // eighths of a mask frame look the same
        if (key == shownKey) return
        shownKey = key
        val bytes = timeline.at(src)
        upload.clear(); upload.put(bytes); upload.position(0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, PersonFx.SIZE, PersonFx.SIZE, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, upload)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val out = IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, it, 0) }[0]
            layers(presentationTimeUs)
            var picture = inputTexId
            clones?.let { e ->
                GlUtil.focusFramebufferUsingCurrentContext(fbo[0], w, h)
                val p = clonesProgram!!
                p.use(); p.setSamplerTexIdUniform("uTexSampler", picture, 0); p.setSamplerTexIdUniform("uMask", maskTex, 1)
                p.setFloatUniform("uShift", PersonFx.cloneShift(e.amount).toFloat())
                draw(p)
                picture = tex[0]
            }
            blur?.let { e ->
                // Same 25-tap Gaussian as the Blur effect, across then down.
                val sigma = Look.blurSigma(e.amount.coerceAtLeast(0.05), h).toFloat()
                val spacing = maxOf(1f, sigma / 4f)
                val p = blurProgram!!
                for ((k, horizontal) in listOf(true, false).withIndex()) {
                    GlUtil.focusFramebufferUsingCurrentContext(fbo[1 + k], w, h)
                    p.use(); p.setSamplerTexIdUniform("uTexSampler", if (k == 0) picture else tex[1], 0)
                    p.setFloatsUniform("uStep", if (horizontal) floatArrayOf(spacing / w, 0f) else floatArrayOf(0f, spacing / h))
                    p.setFloatUniform("uSigma", sigma / spacing)
                    draw(p)
                }
            }
            GlUtil.focusFramebufferUsingCurrentContext(out, w, h)
            person.use()
            person.setSamplerTexIdUniform("uTexSampler", picture, 0)
            person.setSamplerTexIdUniform("uMask", maskTex, 1)
            person.setSamplerTexIdUniform("uBlurred", if (blur != null) tex[2] else picture, 2)
            person.setFloatUniform("uBlur", if (blur != null) 1f else 0f)
            person.setFloatUniform("uOutline", if (look.effect(EffectKind.OUTLINE) != null) 1f else 0f)
            person.setFloatUniform("uCut", if (look.effect(EffectKind.CUTOUT) != null) 1f else 0f)
            draw(person)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    private fun free() {
        try {
            fbo.forEach { GlUtil.deleteFbo(it) }
            tex.forEach { GlUtil.deleteTexture(it) }
            if (maskTex != 0) GlUtil.deleteTexture(maskTex)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        fbo = IntArray(0); tex = IntArray(0); maskTex = 0
    }

    override fun release() {
        super.release()
        free()
        try { person.delete(); clonesProgram?.delete(); blurProgram?.delete() } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e) }
    }
}

/**
 * The mask texture holds [PersonFx.layers] (R matte, G outline, B cut-out), top row first; the picture
 * is sampled with y up, so the mask at (x, 1 − y).
 */
private const val MASK_HEAD = HEAD + """
uniform sampler2D uMask;
vec4 maskAt(vec2 p) { return texture2D(uMask, vec2(p.x, 1.0 - p.y)); }
float inside(vec2 p) { return step(0.0, p.x) * step(p.x, 1.0); }
/** Straight-alpha "over" (FFmpeg overlay): [top] with its alpha × [k] over [base]. */
vec4 over(vec4 base, vec4 top, float k) {
  float a = top.a * k;
  float oa = a + base.a * (1.0 - a);
  vec3 c = oa > 0.0 ? (top.rgb * a + base.rgb * base.a * (1.0 - a)) / oa : vec3(0.0);
  return vec4(c, oa);
}
"""

/** Two copies of the person, [uShift] of the width to either side, behind the person (Windows: three overlays). */
internal const val CLONES = MASK_HEAD + """
uniform float uShift;
void main() {
  vec2 p = vTexSamplingCoord;
  vec4 c = texture2D(uTexSampler, p);
  vec2 l = p + vec2(uShift, 0.0);
  vec2 r = p - vec2(uShift, 0.0);
  c = over(c, texture2D(uTexSampler, l), maskAt(l).r * inside(l));
  c = over(c, texture2D(uTexSampler, r), maskAt(r).r * inside(r));
  c = over(c, texture2D(uTexSampler, p), maskAt(p).r);
  gl_FragColor = c;
}
"""

/** Blurred background under the sharp person, then the white outline, then the cut-out alpha. */
internal const val PERSON = MASK_HEAD + """
uniform sampler2D uBlurred;
uniform float uBlur;
uniform float uOutline;
uniform float uCut;
void main() {
  vec2 p = vTexSamplingCoord;
  vec4 m = maskAt(p);
  vec4 c = texture2D(uTexSampler, p);
  if (uBlur > 0.5) c = over(texture2D(uBlurred, p), c, m.r);
  if (uOutline > 0.5) c = over(c, vec4(1.0), m.g);
  if (uCut > 0.5) c.a = m.b;
  gl_FragColor = c;
}
"""
