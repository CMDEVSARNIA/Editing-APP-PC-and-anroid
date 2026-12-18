package com.editforge.android

import androidx.media3.common.Effect
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.UnstableApi
import com.editforge.core.model.EffectKind
import com.editforge.core.model.FxMath
import com.editforge.core.model.Look
import com.editforge.core.model.Overlays
import android.opengl.GLES20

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
    EffectKind.ECHO -> EchoEffect(FxMath.echoWeights(a), on)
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

/**
 * An overlay effect (snow, sparkles, hearts, fireworks, lightning) drawn over a transparent,
 * canvas-sized layer from [Overlays]: the same particles, shapes and bolt as the frames Windows
 * draws. [clockUs] is the effect clip's start, [gate] its time.
 */
@UnstableApi
internal fun overlayEffect(kind: EffectKind, amount: Double, clockUs: Long, gate: LongRange): Effect {
    var size = 1 to 1
    return ShaderEffect(PARTICLES, { it in gate }, arrays = { p, t ->
        val (w, h) = size
        val s = (t - clockUs) / 1_000_000.0
        val sparks = Overlays.sparks(kind, amount, s, w, h)
        val pos = FloatArray(Overlays.MAX * 4); val col = FloatArray(Overlays.MAX * 4)
        sparks.forEachIndexed { i, k ->
            pos[i * 4] = k.x.toFloat(); pos[i * 4 + 1] = k.y.toFloat(); pos[i * 4 + 2] = k.r.toFloat(); pos[i * 4 + 3] = k.a.toFloat()
            col[i * 4] = k.red.toFloat(); col[i * 4 + 1] = k.green.toFloat(); col[i * 4 + 2] = k.blue.toFloat(); col[i * 4 + 3] = k.shape.toFloat()
        }
        val bolt = if (kind == EffectKind.LIGHTNING) Overlays.bolt(amount, s, w, h) else null
        val pts = FloatArray(Overlays.BOLT_POINTS * 2) { i -> bolt?.points?.get(i)?.toFloat() ?: 0f }
        GLES20.glUniform1f(p.getUniformLocation("uN"), sparks.size.toFloat())
        GLES20.glUniform4fv(p.getUniformLocation("uP"), Overlays.MAX, pos, 0)
        GLES20.glUniform4fv(p.getUniformLocation("uC"), Overlays.MAX, col, 0)
        GLES20.glUniform2fv(p.getUniformLocation("uB"), Overlays.BOLT_POINTS, pts, 0)
        GLES20.glUniform1f(p.getUniformLocation("uBolt"), (bolt?.alpha ?: 0.0).toFloat())
        GLES20.glUniform1f(p.getUniformLocation("uFlash"), (bolt?.flash ?: 0.0).toFloat())
    }) { p, _, w, h ->
        size = w to h
        p.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat()))
        p.setFloatsUniform("uBoltRgb", Overlays.BOLT_RGB.map { it.toFloat() }.toFloatArray())
    }
}

/**
 * [Overlays.Painter] as a shader: particles laid over the layer in order (straight alpha, as the
 * compositor blends), each pixel at its centre, then the bolt. Arrays: uP (x, y, radius, opacity),
 * uC (r, g, b, shape), uB the bolt's points.
 */
internal const val PARTICLES = HEAD + """
uniform vec2 uSize;
uniform float uN;
uniform vec4 uP[32];
uniform vec4 uC[32];
uniform vec2 uB[13];
uniform float uBolt;
uniform float uFlash;
uniform vec3 uBoltRgb;
vec4 over(vec4 d, vec3 c, float a) {
  if (a <= 0.0) return d;
  float na = a + d.a * (1.0 - a);
  return vec4((c * a + d.rgb * d.a * (1.0 - a)) / na, na);
}
float shape(float s, vec2 q) {
  if (s > 1.5) {
    float x = q.x * 1.2;
    float y = -q.y * 1.2 + 0.25;
    float k = x * x + y * y - 1.0;
    return clamp(0.5 - (k * k * k - x * x * y * y * y) * 8.0, 0.0, 1.0);
  }
  if (s > 0.5) {
    float core = clamp(1.0 - length(q) / 0.35, 0.0, 1.0);
    float armH = clamp(1.0 - abs(q.y) / 0.1, 0.0, 1.0) * clamp(1.0 - abs(q.x), 0.0, 1.0);
    float armV = clamp(1.0 - abs(q.x) / 0.1, 0.0, 1.0) * clamp(1.0 - abs(q.y), 0.0, 1.0);
    return max(core, max(armH, armV));
  }
  return clamp(1.5 * (1.0 - length(q)), 0.0, 1.0);
}
float segd(vec2 p, vec2 a, vec2 b) {
  vec2 v = b - a;
  float k = clamp(dot(p - a, v) / max(dot(v, v), 1e-9), 0.0, 1.0);
  return length(p - a - k * v);
}
void main() {
  vec4 d = texture2D(uTexSampler, vTexSamplingCoord);
  vec2 px = floor(vec2(vTexSamplingCoord.x, 1.0 - vTexSamplingCoord.y) * uSize) + 0.5;
  for (int i = 0; i < 32; i++) {
    if (float(i) >= uN) break;
    vec4 p = uP[i];
    vec4 c = uC[i];
    if (p.w <= 0.0) continue;
    float e = p.z * (c.w > 1.5 ? 1.4 : 1.0) + 1.0;
    vec2 o = px - p.xy;
    if (px.x - 0.5 < floor(p.x - e) || px.x - 0.5 > floor(p.x + e) || px.y - 0.5 < floor(p.y - e) || px.y - 0.5 > floor(p.y + e)) continue;
    d = over(d, c.rgb, p.w * shape(c.w, o / p.z));
  }
  if (uBolt > 0.0 || uFlash > 0.0) {
    float dist = 1e9;
    for (int k = 0; k < 12; k++) dist = min(dist, segd(px, uB[k], uB[k + 1]));
    float a = min(1.0, clamp(1.0 - dist / (0.0025 * uSize.y + 1.0), 0.0, 1.0) + 0.45 * exp(-dist / (0.015 * uSize.y)));
    d = over(d, uBoltRgb, max(uFlash, uBolt * a));
  }
  gl_FragColor = d;
}
"""
