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
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.MatrixTransformation
import com.editforge.core.model.CameraTrack
import com.editforge.core.model.ChromaKey
import com.editforge.core.model.Clip
import com.editforge.core.model.LayerGeometry
import com.editforge.core.model.Project
import com.editforge.core.model.Media
import com.editforge.core.model.RenderPlan

/**
 * Chroma key as a Media3 shader, written to match the Windows renderer (FFmpeg `chromakey` with
 * `blend`, then `despill` with mix 0.5): same chroma distance, same soft edge, same spill removal.
 * Media3 hands SDR frames over as linear RGB, so the maths runs on gamma-encoded values like FFmpeg's.
 */
@UnstableApi
class ChromaKeyEffect(private val key: ChromaKey) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = ChromaKeyProgram(key, useHdr)
}

@UnstableApi
private class ChromaKeyProgram(key: ChromaKey, useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {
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
  vec3 c = pow(max(src.rgb, vec3(0.0)), vec3(1.0 / 2.2));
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
  gl_FragColor = vec4(pow(max(c, vec3(0.0)), vec3(2.2)), src.a * a);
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
