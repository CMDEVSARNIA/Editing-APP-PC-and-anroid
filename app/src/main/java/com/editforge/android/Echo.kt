package com.editforge.android

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.editforge.core.model.FxMath

/**
 * Echo (FFmpeg `tmix`): each frame mixed with the [FxMath.ECHO_FRAMES] − 1 before it, by [weights]
 * (oldest first). The earlier frames are kept in textures here. Like tmix, a fresh start (the first
 * frame, a seek, or an Effects-track clip coming on) fills the history with the current frame.
 */
@UnstableApi
class EchoEffect(private val weights: DoubleArray, private val active: (Long) -> Boolean) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = EchoProgram(weights, active, useHdr)
}

@UnstableApi
private class EchoProgram(private val weights: DoubleArray, private val active: (Long) -> Boolean, useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {
    private val slots = FxMath.ECHO_FRAMES - 1
    private val echo = program(ECHO)
    private val copy = program(COPY)
    private var tex = IntArray(0)
    private var fbo = IntArray(0)
    /** The slot holding the oldest frame. */
    private var head = 0
    private var fresh = true
    private var last = Long.MIN_VALUE
    private var w = 1
    private var h = 1

    private fun program(fragment: String) = try {
        GlProgram(ChromaKeyProgram.VERTEX, fragment).apply {
            setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        if (inputWidth != w || inputHeight != h || tex.isEmpty()) {
            freeHistory()
            w = inputWidth; h = inputHeight
            try {
                tex = IntArray(slots) { GlUtil.createTexture(w, h, false) }
                fbo = IntArray(slots) { GlUtil.createFboForTexture(tex[it]) }
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e)
            }
            fresh = true
        }
        return Size(inputWidth, inputHeight)
    }

    private fun draw(p: GlProgram) { p.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4) }

    private fun store(inputTexId: Int, slot: Int) {
        GlUtil.focusFramebufferUsingCurrentContext(fbo[slot], w, h)
        copy.use(); copy.setSamplerTexIdUniform("uTexSampler", inputTexId, 0); draw(copy)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val out = IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, it, 0) }[0]
            if (!active(presentationTimeUs)) {
                fresh = true
                copy.use(); copy.setSamplerTexIdUniform("uTexSampler", inputTexId, 0); draw(copy)
                return
            }
            if (fresh || presentationTimeUs <= last || presentationTimeUs - last > 500_000) {
                for (s in 0 until slots) store(inputTexId, s)
                head = 0
                GlUtil.focusFramebufferUsingCurrentContext(out, w, h)
            }
            fresh = false; last = presentationTimeUs
            echo.use()
            for (j in 0 until slots) echo.setSamplerTexIdUniform("uH$j", tex[(head + j) % slots], j + 1)
            echo.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            val sum = weights.sum()
            for (j in 0..slots) echo.setFloatUniform("uW$j", (weights[j] / sum).toFloat())
            draw(echo)
            // The current frame replaces the oldest.
            store(inputTexId, head)
            head = (head + 1) % slots
            GlUtil.focusFramebufferUsingCurrentContext(out, w, h)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun flush() {
        fresh = true
        super.flush()
    }

    private fun freeHistory() {
        try {
            fbo.forEach { GlUtil.deleteFbo(it) }
            tex.forEach { GlUtil.deleteTexture(it) }
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        fbo = IntArray(0); tex = IntArray(0)
    }

    override fun release() {
        super.release()
        freeHistory()
        try { echo.delete(); copy.delete() } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e) }
    }
}

/** The weighted mix of five earlier frames (uH0 oldest) and the current one (uTexSampler, weight uW5). */
internal const val ECHO = HEAD + """
uniform sampler2D uH0;
uniform sampler2D uH1;
uniform sampler2D uH2;
uniform sampler2D uH3;
uniform sampler2D uH4;
uniform float uW0;
uniform float uW1;
uniform float uW2;
uniform float uW3;
uniform float uW4;
uniform float uW5;
void main() {
  vec2 p = vTexSamplingCoord;
  gl_FragColor = uW0 * texture2D(uH0, p) + uW1 * texture2D(uH1, p) + uW2 * texture2D(uH2, p)
    + uW3 * texture2D(uH3, p) + uW4 * texture2D(uH4, p) + uW5 * texture2D(uTexSampler, p);
}
"""
