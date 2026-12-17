package com.editforge.android

import androidx.media3.common.Effect
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.UnstableApi
import com.editforge.core.model.EffectKind
import com.editforge.core.model.FxMath
import com.editforge.core.model.Look

/*
 * The second batch of effects on the phone: glow, fisheye, split screen, negative (after grain),
 * strobe, swing, rainbow, light leak (with the moving effects) and cinematic bars (last). The numbers
 * come from [FxMath], the same ones the Windows renderer gives FFmpeg.
 */

/** Glow, fisheye, split screen, edge glow and negative, in that order (the Windows renderer's). */
@UnstableApi
internal fun stillExtras(look: Look, on: (Long) -> Boolean): List<Effect> {
    val fx = mutableListOf<Effect>()
    look.effect(EffectKind.GLOW)?.takeIf { it.amount > 0 }?.let { e ->
        fx += ShaderEffect(GLOW, on) { p, _, w, h ->
            p.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat()))
            p.setFloatUniform("uSigma", FxMath.glowSigma(h).toFloat())
            p.setFloatUniform("uOpacity", e.amount.toFloat())
        }
    }
    look.effect(EffectKind.FISHEYE)?.takeIf { it.amount > 0 }?.let { e ->
        fx += ShaderEffect(LENS, on) { p, _, w, h ->
            p.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat()))
            p.setFloatUniform("uK", FxMath.fisheyeK1(e.amount).toFloat())
        }
    }
    look.effect(EffectKind.SPLIT)?.let { e ->
        fx += ShaderEffect(SPLIT, on) { p, _, w, h ->
            p.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat()))
            p.setFloatUniform("uN", FxMath.splitCount(e.amount).toFloat())
        }
    }
    look.effect(EffectKind.EDGE_GLOW)?.takeIf { it.amount > 0 }?.let { e ->
        fx += ShaderEffect(EDGES, on) { p, _, w, h ->
            p.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat()))
            p.setFloatUniform("uScale", FxMath.edgeScale(e.amount).toFloat())
            p.setFloatsUniform("uTint", FxMath.EDGE_TINT.map { it.toFloat() }.toFloatArray())
        }
    }
    if (look.effect(EffectKind.NEGATIVE) != null) fx += ShaderEffect(NEGATIVE, on) { _, _, _, _ -> }
    return fx
}

/** Strobe, swing, rainbow or light leak at [t] seconds on the effect's clock; null for other kinds. */
@UnstableApi
internal fun movingExtra(kind: EffectKind, a: Double, on: (Long) -> Boolean, clock: (Long) -> Double): Effect? = when (kind) {
    EffectKind.STROBE -> ShaderEffect(GRADE, on) { p, t, w, h ->
        val k = if (FxMath.strobeDark(clock(t))) 1 - FxMath.strobeDarkness(a).toFloat() else 1f
        p.setFloatsUniform("uR", floatArrayOf(k, 0f, 0f)); p.setFloatsUniform("uG", floatArrayOf(0f, k, 0f)); p.setFloatsUniform("uB", floatArrayOf(0f, 0f, k))
        p.setFloatUniform("uAdd", 0f); p.setFloatUniform("uSat", 1f); p.setFloatUniform("uNoise", 0f); p.setFloatUniform("uSeed", 0f)
        p.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat())); p.setFloatUniform("uPeriod", 0f); p.setFloatUniform("uDark", 0f)
    }
    EffectKind.SWING -> ShaderEffect(ROTATE, on) { p, t, w, h ->
        p.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat()))
        p.setFloatUniform("uAngle", FxMath.swingAngle(a, clock(t)).toFloat())
        p.setFloatUniform("uZoom", FxMath.swingZoom(a, w, h).toFloat())
    }
    EffectKind.RAINBOW, EffectKind.LIGHT_LEAK -> ShaderEffect(LIGHT, on) { p, t, w, h ->
        val leak = kind == EffectKind.LIGHT_LEAK
        val s = if (leak) FxMath.leakScroll(clock(t)) else FxMath.rainbowScroll(clock(t))
        p.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat()))
        p.setFloatUniform("uScroll", FxMath.scrollPixels(s, w).toFloat())
        p.setFloatUniform("uKind", if (leak) 0f else 1f)
        p.setFloatUniform("uOpacity", (if (leak) a else a * FxMath.RAINBOW_OPACITY).toFloat())
    }
    else -> null
}

/** Cinematic bars, drawn after everything else. */
@UnstableApi
internal fun barsEffect(look: Look, on: (Long) -> Boolean): Effect? = look.effect(EffectKind.BARS)?.takeIf { it.amount > 0 }?.let { e ->
    ShaderEffect(BARS, on) { p, _, w, h ->
        p.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat()))
        p.setFloatUniform("uBar", FxMath.barHeight(e.amount, h).toFloat())
    }
}

/**
 * Glow: the parts above [FxMath.GLOW_THRESHOLD] (FFmpeg `lutrgb`), blurred (`gblur`, here 9×9 taps
 * across ±3σ), screened over the picture (`blend` screen) at [uOpacity]. Alpha is kept.
 */
internal const val GLOW = HEAD + """
uniform vec2 uSize;
uniform float uSigma;
uniform float uOpacity;
vec3 hi(vec2 p) { return clamp((texture2D(uTexSampler, p).rgb * 255.0 - 128.0) * 2.0 / 255.0, 0.0, 1.0); }
void main() {
  vec4 c = texture2D(uTexSampler, vTexSamplingCoord);
  float sp = uSigma * 0.75;
  vec3 sum = vec3(0.0);
  float total = 0.0;
  for (int j = -4; j <= 4; j++) {
    for (int i = -4; i <= 4; i++) {
      vec2 o = vec2(float(i), float(j)) * sp;
      float k = exp(-0.5 * dot(o, o) / (uSigma * uSigma));
      sum += k * hi(vTexSamplingCoord + o / uSize);
      total += k;
    }
  }
  vec3 b = sum / total;
  vec3 s = 1.0 - (1.0 - c.rgb) * (1.0 - b);
  gl_FragColor = vec4(c.rgb + (s - c.rgb) * uOpacity, c.a);
}
"""

/** FFmpeg `lenscorrection` (bilinear): each pixel reads from centre + offset·(1 + k1·r²), r² = 1 in the corners. */
internal const val LENS = HEAD + """
uniform vec2 uSize;
uniform float uK;
void main() {
  vec2 c = 0.5 * uSize;
  vec2 i = floor(vec2(vTexSamplingCoord.x, 1.0 - vTexSamplingCoord.y) * uSize);
  vec2 off = i - c;
  float r2 = 4.0 * dot(off, off) / dot(uSize, uSize);
  vec2 q = (c + off * (1.0 + uK * r2) + 0.5) / uSize;
  gl_FragColor = texture2D(uTexSampler, vec2(q.x, 1.0 - q.y));
}
"""

/** The picture shrunk into an [uN]×[uN] grid of tiles; each pixel averages the 4×4 it stands for. */
internal const val SPLIT = HEAD + """
uniform vec2 uSize;
uniform float uN;
void main() {
  vec2 cell = fract(vec2(vTexSamplingCoord.x, 1.0 - vTexSamplingCoord.y) * uN);
  vec4 s = vec4(0.0);
  for (int j = 0; j < 4; j++) {
    for (int i = 0; i < 4; i++) {
      vec2 q = cell + ((vec2(float(i), float(j)) + 0.5) / 4.0 - 0.5) * uN / uSize;
      q = clamp(q, 0.5 / uSize, 1.0 - 0.5 / uSize);
      s += texture2D(uTexSampler, vec2(q.x, 1.0 - q.y));
    }
  }
  gl_FragColor = s / 16.0;
}
"""

/**
 * Edge glow: FFmpeg `sobel` on R, G and B (each clipped to 0..1), their BT.601 luma tinted
 * ([uTint], `colorchannelmixer`), screened over the picture. Alpha is kept.
 */
internal const val EDGES = HEAD + """
uniform vec2 uSize;
uniform float uScale;
uniform vec3 uTint;
vec3 at(float x, float y) { return texture2D(uTexSampler, vTexSamplingCoord + vec2(x, y) / uSize).rgb * 255.0; }
void main() {
  vec4 c = texture2D(uTexSampler, vTexSamplingCoord);
  // Texture y runs up: row −1 (above, as FFmpeg sees it) is +y here.
  vec3 tl = at(-1.0, 1.0); vec3 t = at(0.0, 1.0); vec3 tr = at(1.0, 1.0);
  vec3 l = at(-1.0, 0.0); vec3 r = at(1.0, 0.0);
  vec3 bl = at(-1.0, -1.0); vec3 b = at(0.0, -1.0); vec3 br = at(1.0, -1.0);
  vec3 gx = (tr + 2.0 * r + br) - (tl + 2.0 * l + bl);
  vec3 gy = (bl + 2.0 * b + br) - (tl + 2.0 * t + tr);
  vec3 e = clamp(floor(sqrt(gx * gx + gy * gy) * uScale) / 255.0, 0.0, 1.0);
  vec3 n = clamp(uTint * dot(e, vec3(0.299, 0.587, 0.114)), 0.0, 1.0);
  gl_FragColor = vec4(1.0 - (1.0 - c.rgb) * (1.0 - n), c.a);
}
"""

internal const val NEGATIVE = HEAD + """
void main() {
  vec4 c = texture2D(uTexSampler, vTexSamplingCoord);
  gl_FragColor = vec4(1.0 - c.rgb, c.a);
}
"""

/** Zoomed by [uZoom] and turned [uAngle] radians clockwise about the centre (FFmpeg `scale` + `rotate`). */
internal const val ROTATE = HEAD + """
uniform vec2 uSize;
uniform float uAngle;
uniform float uZoom;
void main() {
  vec2 o = vec2(vTexSamplingCoord.x, 1.0 - vTexSamplingCoord.y) * uSize - 0.5 * uSize;
  float c = cos(uAngle);
  float s = sin(uAngle);
  vec2 q = (vec2(c * o.x + s * o.y, -s * o.x + c * o.y) / uZoom + 0.5 * uSize) / uSize;
  if (q.x < 0.0 || q.x > 1.0 || q.y < 0.0 || q.y > 1.0) gl_FragColor = vec4(0.0);
  else gl_FragColor = texture2D(uTexSampler, vec2(q.x, 1.0 - q.y));
}
"""

/**
 * A strip of light scrolled [uScroll] pixels and screened over the picture at [uOpacity]: the light
 * leak ([uKind] 0, [FxMath.leak]) or the rainbow (1, [FxMath.rainbow]).
 */
internal const val LIGHT = HEAD + """
uniform vec2 uSize;
uniform float uScroll;
uniform float uKind;
uniform float uOpacity;
void main() {
  vec4 c = texture2D(uTexSampler, vTexSamplingCoord);
  vec2 px = floor(vec2(vTexSamplingCoord.x, 1.0 - vTexSamplingCoord.y) * uSize);
  float u = (px.x + uScroll) / uSize.x;
  float v = px.y / uSize.y;
  vec3 l;
  if (uKind < 0.5) {
    float a = exp(-pow((u - 1.5) / 0.22, 2.0) - pow((v - 0.4) / 0.7, 2.0));
    float b = exp(-pow((u - 1.7) / 0.12, 2.0) - pow((v - 0.75) / 0.3, 2.0));
    l = min(vec3(1.0), vec3(a + 0.7 * b, 0.5 * a + 0.21 * b, 0.15 * a + 0.28 * b));
  } else {
    l = 0.5 + 0.5 * cos(6.2831853 * (u - vec3(0.0, 1.0 / 3.0, 2.0 / 3.0)));
  }
  vec3 r = 1.0 - (1.0 - c.rgb) * (1.0 - l);
  gl_FragColor = vec4(c.rgb + (r - c.rgb) * uOpacity, c.a);
}
"""

/** Black bars [uBar] rows high at the top and bottom (FFmpeg `drawbox`). */
internal const val BARS = HEAD + """
uniform vec2 uSize;
uniform float uBar;
void main() {
  vec4 c = texture2D(uTexSampler, vTexSamplingCoord);
  float row = floor((1.0 - vTexSamplingCoord.y) * uSize.y);
  if (row < uBar || row >= uSize.y - uBar) c.rgb = vec3(0.0);
  gl_FragColor = c;
}
"""
