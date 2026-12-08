# EditForge: how to build CapCut-class features on our stack

*Research date: 2026-12-07. Stack (fixed): Kotlin; shared plain-Kotlin/JVM `:core`; Android = Jetpack Compose + AndroidX Media3 (ExoPlayer / Transformer / effect); Windows = Compose Multiplatform Desktop (JVM) + a bundled **LGPL** FFmpeg (ffmpeg/ffprobe processes). Projects sync live over the LAN (op-based, last-writer-wins per field). Everything runs on-device; cloud only as an optional extra.*

> **This is engineering research, not legal advice.** Every license claim below is a pointer. Have counsel check the exact files you ship (code **and** model weights **and** data files) at the exact revision you ship.

### How to read the markers

| Marker | Meaning |
|---|---|
| **[V]** | Checked against a primary source (official repo, docs or license file) during this research. Link in the Sources section. |
| **[S]** | Only secondary sources (mirrors, model-card copies, aggregators) confirm it. Probably right, but check upstream. |
| **[U]** | **Unconfirmed.** Engineering estimate or from memory. Benchmark it or check it before you rely on it. |
| 🟢 / 🟡 / 🔴 | License fit for a free or closed commercial app: 🟢 permissive · 🟡 OK with conditions (LGPL/MPL/CC-BY/share-alike, or a GPL data dependency) · 🔴 GPL/AGPL/non-commercial; don't bundle |

Effort scale (one experienced engineer): **S** ≤ 1 week · **M** 1–3 weeks · **L** 1–2 months · **XL** > 2 months or research-grade.

---

## 0. Cross-cutting architecture (read this first)

Every section below assumes these design decisions. They come from the "same project model on both devices" requirement.

1. **`:core` owns *what* to render; platforms own *how*.** Add a pure-Kotlin **render plan** to `:core`: `RenderPlan.at(project, timeUs)` returns an ordered list of layers. Each layer has a source frame reference (mediaId, source time), a transform, crop, opacity, blend mode, mask, an effect chain with evaluated parameter values, and text and sticker draw commands. Android turns the plan into a Media3 `Composition` plus `GlEffect`s. Windows turns it into Skia (Skiko) draw calls. Both then get the same keyframe evaluation, the same easing, the same speed-ramp time mapping and the same caption layout rules, with no separate per-platform logic.
2. **Effects are data, not code.** An effect is `{typeId, version, params}` in the model. The shader source lives in shared resources (see §3), and the parameter schema (name, type, range, default, keyframeable) lives in `:core`. A device that doesn't know an effect type keeps it in the model and leaves it alone, so last-writer-wins sync stays safe across app versions.
3. **Analysis results are derived caches, not ops.** Transcripts, beat grids, stabilization transforms, tracking paths, segmentation masks, waveforms and thumbnails are large and deterministic. Store them as content-addressed cache files keyed by `(media sha256, algorithm id, algorithm version, params hash)`. Sync them like media (§7), or recompute them. Only *user decisions* go into the op log: "captions accepted and turned into these text clips", "apply stabilization strength 0.6", "auto-duck generated these volume keyframes".
4. **Time is integer microseconds everywhere (already true in `Model.kt`).** Frame-accurate operations convert through the canvas fps with a single rounding rule defined in `:core`.
5. **License hygiene is a build artifact.** Add a `licenses/` manifest (SPDX id, source URL, attribution text, files) for every bundled library, model and asset. Generate the in-app "Open-source notices" screen and the LGPL source-offer bundle from it. The repo already ships `OFL-Outfit.txt`, which is the right pattern.

### Suggested `:core` model additions (needed by many sections)

- `Clip`: `transform` (position, scale, rotation, anchor), `crop`, `opacity`, `blendMode`, `mask`, `effects: List<EffectInstance>`, `transitionIn/Out`, `speedCurve` (constant or keyframed), `audio` (gain keyframes, fade in/out, pan, `denoise`, `voiceFx`, `normalize`), `textStyle`/`textAnimation` for text clips.
- `Keyframed<T>`: list of `(timeUs relative to clip, value, easing)`, where easing is `linear | hold | cubicBezier(x1,y1,x2,y2)`. Give every keyframe a stable id so that LWW-per-field sync merges keyframes one by one, not as a whole list.
- `Media`: keep `sha256` as identity. Add `proxy` descriptors (`sha256`, height, codec), `rotation`, `colorInfo` (primaries/transfer/range, so HDR is detectable), `hasAudio`, `fps` (rational).
- `AssetRef` for fonts, stickers, LUTs and music, with a `license` field.

---

## 1. Real-time preview engine

### Android: recommended approach

**Use Media3 `CompositionPlayer` behind our own `PreviewEngine` interface, and keep a custom-compositor escape hatch.**

- `CompositionPlayer` plays the same `Composition` object that `Transformer` exports. Preview and export therefore share the pipeline, which is the main reason to choose it. It shipped in **Media3 1.9.0 (Dec 2025) as `@ExperimentalApi`** **[V]**. The API reference still marks the class `@ExperimentalApi`. It exposes `setComposition(composition, startPositionMs)`, `setScrubbingModeEnabled()` ("optimize the player for scrubbing (many frequent seeks)"), `experimentalRedrawLastFrame()` (re-run effects on the paused frame without re-decoding, useful when you drag a slider) and `setVideoSurface(surface, size)` **[V]**. Media3 1.10 (Mar 2026) added Compose `Player`/`ProgressSlider` composables, moved `FrameExtractor` to the new `media3-inspector-frame` module, and moved Lottie overlays to `media3-effect-lottie` **[V]**. Pin a version and wrap every `@UnstableApi`/`@ExperimentalApi` call in one adapter module.
- **Multitrack:** one `EditedMediaItemSequence` per EditForge track. Several sequences can overlap in time. `VideoCompositorSettings` (with `DefaultVideoCompositor`) returns per-input `OverlaySettings` for each `presentationTimeUs`, so PiP position, scale, rotation and alpha can be keyframed **[V]**. **Limitations:** the default compositor supports "only SDR input with the same ColorInfo", and both classes are `@UnstableApi` **[V]**. Blend modes, masks and shader transitions *between* layers therefore need our own `VideoCompositor` implementation, a GLES shader that takes N textures. The interface is public, but whether it can be plugged into `CompositionPlayer` (not just `Transformer`) without forking is **[U]**. Spike this in week 1.
- **Edits during preview:** structural edits (add, move, trim) rebuild the `Composition` and call `setComposition(c, currentPositionMs)`. Parameter edits (color slider, text) should *not* rebuild. Make the `GlEffect`s read their uniforms from a thread-safe parameter store that the UI updates, then call `experimentalRedrawLastFrame()` while paused **[V API exists; behaviour under load U]**.
- **Frame-accurate seeking:** use exact seeks (`SeekParameters.EXACT`, the ExoPlayer default) for the final position and `setScrubbingModeEnabled(true)` while the finger is down **[V]**. For timeline thumbnails, use Media3 `FrameExtractor` (media3-inspector-frame) or `MediaMetadataRetriever.getScaledFrameAtTime` on a background thread, and cache the results as sprite sheets.
- **Decoder budget:** phones have a limited number of concurrent hardware decoder instances. 2× 4K HEVC plus a 1080p overlay is often beyond a mid-range SoC **[U, device-dependent]**. Query `MediaCodecInfo.VideoCapabilities` / `getMaxSupportedInstances()` and fall back to proxies automatically.
- **Fallback plan:** if `CompositionPlayer` blocks a key feature (custom compositing, reverse playback, freeze frames), build a custom engine: one `ExoPlayer` or `MediaCodec` decoder per visible layer → `SurfaceTexture` → our GLES compositor on a `GLSurfaceView`/`SurfaceView`, with the audio clock as master. Use the same shaders (§3). Effort **XL**, so do it only if the spike fails.

### Windows: recommended approach

There are three realistic designs:

| Option | How | Scrubbing | Effects parity | Verdict |
|---|---|---|---|---|
| A. One ffmpeg process renders the whole timeline (`filter_complex` → rawvideo → pipe) | Generate a filter graph from the model and restart it on every seek or edit | Poor: 150–500 ms per restart **[U]** | Limited to FFmpeg filters. Many useful ones are **GPL** and therefore missing from an LGPL build (see §2) | Use for *export fallback* and proxies only |
| B. **One long-lived ffmpeg decode process per active source** (`-ss T -i src -f rawvideo -pix_fmt nv12 pipe:1`) → JVM → **our GPU compositor (Skia/Skiko)** | Restart only the source being seeked. Keep read-ahead ring buffers | Good with proxies and a frame cache | Full: same shaders as Android via SkSL (§3) | **Recommended MVP** (fits the "ffmpeg processes" constraint) |
| C. In-process libav* via JavaCPP presets (`org.bytedeco:ffmpeg`, **non-`-gpl` artifact**) or Java 22 FFM/Panama bindings to our own LGPL DLLs | `av_seek_frame` + decode-forward, `-hwaccel d3d11va`, `hwdownload` | Best: no process start-up, frame-exact | Full | **Phase-2 upgrade** if B's scrub latency isn't good enough |

**Recommendation: option B now, C behind the same `FrameSource` interface later.**

- **Hardware decode:** pass `-hwaccel d3d11va` (works on NVIDIA, AMD and Intel). `-hwaccel cuda`/`nvdec` and `qsv` are vendor-specific alternatives. Output `nv12` (1.5 bytes/px) rather than `rgba` (4 bytes/px): 4K RGBA at 30 fps is about 1 GB/s through a pipe, while NV12 is about 370 MB/s **[arithmetic]**. Convert NV12→RGB in the compositor shader. NVENC/NVDEC/CUDA via `ffnvcodec` headers is **not** "nonfree" (that changed in 2016). Only `--enable-libnpp` and probably `cuda-nvcc` force `--enable-nonfree` **[S]**.
- **Frame-accurate seek with processes:** `-ss` before `-i` is fast and, when transcoding, accurate (FFmpeg decodes from the previous keyframe and drops frames). Cost scales with GOP length, so **use proxies** for scrubbing. Use `ffprobe -show_frames`/`-show_packets` once per source to build a keyframe index and cache it.
- **Compositing on the JVM:** Compose Desktop already renders through **Skia (Skiko)**, which uses a GPU backend on Windows (Direct3D or OpenGL, chosen by Skiko) **[S]**. Upload each decoded frame as a Skia `Image` (NV12 planes as two textures, or convert on the CPU at first), then draw layers with `RuntimeEffect` (SkSL) shaders for effects and blend modes. Skia has every W3C separable and non-separable blend mode built in. Draw into an offscreen GPU `Surface` and show it in a Compose `Canvas`. This avoids a second GL context.
  - Alternative: **LWJGL** (BSD-3) OpenGL offscreen context running the exact same GLSL ES shaders as Android (desktop GL 3.3 core, or GLES via ANGLE), followed by `glReadPixels` → Skia image. That gives better shader parity but costs an extra GPU→CPU→GPU copy per frame, plus context-sharing complexity. Keep it as plan B if SkSL translation proves too limiting.
- **Audio:** decode with ffmpeg to `f32le` PCM. Mix in `:core` (§5). Play through `javax.sound.sampled.SourceDataLine` (latency 40–100 ms **[U]**) and use the audio position as master clock.

### Shared in `:core`

The `RenderPlan`, keyframe and easing evaluation, speed-ramp time mapping (timeline time → source time; integrate 1/speed for curves), the frame-cache policy (LRU keyed `(mediaSha, proxyLevel, frameIndex)`), the thumbnail and waveform cache format, the proxy policy (when to use proxies, which resolution), and the keyframe-index format.

### What gives smooth scrubbing (both platforms)

1. **Proxies**: 540p or 720p, short GOP (all-intra or GOP ≤ 10). That makes every seek cost about one frame decode.
2. **Two-stage seek** while dragging: show the nearest cached thumbnail or keyframe immediately, then refine to the exact frame when the finger slows or stops.
3. **Pre-rendered filmstrip sprites and waveform peak files**, generated at import.
4. **Read-ahead** around the playhead in both directions; decoders keep the last N decoded frames.
5. **Throttle seeks** to the display refresh rate and drop stale seek requests.

### Proxy generation

- **Android:** `Transformer` → H.264 (or HEVC) 540p/720p at 2–4 Mbps, keyframe interval ~0.25–1 s via the encoder settings (exact builder **[U]**: `VideoEncoderSettings`/`setiFrameIntervalSeconds`). Run it in a foreground service / WorkManager.
- **Windows:** `ffmpeg -hwaccel d3d11va -i src -vf scale=-2:540 -c:v h264_nvenc|h264_qsv|h264_amf|h264_mf -g 8 -bf 0 …`. A software fallback that is LGPL-safe: **MJPEG** all-intra (native encoder, fast decode, bigger files), or `libopenh264` (BSD-2, Cisco) **[U quality]**.
- Proxies are content-addressed and synced too (§7). A phone can edit with the PC's proxies before the originals arrive.

### Libraries

| Library | License | Use |
|---|---|---|
| [AndroidX Media3](https://github.com/androidx/media) (ExoPlayer, Transformer, effect, CompositionPlayer) | Apache-2.0 🟢 | Android preview/export |
| [FFmpeg](https://ffmpeg.org/legal.html), LGPL build (e.g. [BtbN `lgpl`/`lgpl-shared` variants](https://github.com/BtbN/FFmpeg-Builds) or our own build) | LGPL-2.1+ 🟡 | Windows decode, probe, proxy, export |
| [Skiko](https://github.com/JetBrains/skiko) (ships with Compose MP) | Apache-2.0 🟢 | Desktop compositor (SkSL `RuntimeEffect`) |
| [LWJGL](https://www.lwjgl.org/) (plan B) | BSD-3 🟢 | Desktop OpenGL |
| [JavaCPP presets FFmpeg](https://github.com/bytedeco/javacpp-presets) (option C) | Apache-2.0 / Classpath-exception wrappers; **use the non-`-gpl` artifact** 🟡 | In-process libav |

### Risks

- `CompositionPlayer`/compositor APIs are experimental or unstable and will change, and custom multi-input compositing in preview may not be pluggable **[U]**.
- Preview/export parity between Android (Media3 GLES) and Windows (Skia) is the biggest product risk. Mitigate with golden-frame tests: render the same project on both platforms at fixed timestamps and diff the frames (PSNR threshold) in CI.
- Pipe bandwidth and process churn at 4K. Mitigate with NV12, proxies, and option C.

**Effort:** Android preview **L** (spike **M**). Windows preview with option B **L**, option C **+M**. Proxies/thumbnails/waveforms **M**.

---

## 2. Export

### Android

- `Transformer` with the same `Composition`. Encoders come through `DefaultEncoderFactory` and MediaCodec. **H.264/AVC** is universal. **HEVC** is common on mid/high-end phones. **AV1 hardware encode** is rare: Google Tensor G3 exposes `c2.google.av1.encoder`, and Tensor G5 Pixels record AV1 **[S]**, while Snapdragon 8 Elite has no AV1/VP9 HW encoder **[S]**. Always query `MediaCodecList` and offer only the codecs that exist.
- **HDR:** Transformer keeps HDR by default (`HDR_MODE_KEEP_HDR`). HDR *editing* needs **API 33+** plus device encoder support, and every GL effect must handle fp16 and BT.2020. Otherwise use `HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL` (API 29+, most consistent) **[V]**. Our shared shaders therefore need an HDR-safe variant (linear-light, no 8-bit clamping), or the app tone-maps to SDR before effects. Recommendation: **v1 tone-maps HDR to SDR for editing**. Add HDR passthrough later.
- Audio: AAC-LC via MediaCodec. Media3's `AudioProcessor` chain can host our mixer or effects (§5).
- Run long exports as a foreground service (recent Android versions add a `mediaProcessing` FGS type with a time limit **[U, check targetSdk rules]**). Use `Transformer.Listener` for progress, and allow resume after the process dies by re-exporting. Segment-and-concat export is possible later.

### Windows

The pipeline is: our Skia compositor renders frames offscreen → `readPixels` (convert to NV12 in a shader first to halve the bytes) → **stdin of `ffmpeg -f rawvideo -pix_fmt nv12 -s WxH -r fps -i pipe:0 -i mix.wav …`**. Audio is mixed in `:core` to a temp WAV/FLAC, or written to a Windows named pipe (`\\.\pipe\…`), then muxed. This is WYSIWYG with the preview because it uses the same compositor.

| Codec | HW encoder in FFmpeg | LGPL-safe software fallback |
|---|---|---|
| H.264 | `h264_nvenc`, `h264_qsv`, `h264_amf`, `h264_mf` (Media Foundation, uses the OS/driver encoders) | `libopenh264` (BSD-2) **[U quality]**. **No x264 (GPL)** |
| HEVC | `hevc_nvenc`, `hevc_qsv`, `hevc_amf`, `hevc_mf` | `libkvazaar` (BSD-3) **[U]**. **No x265 (GPL)** |
| AV1 | `av1_nvenc` (RTX 40+), `av1_qsv` (Arc and newer Intel), `av1_amf` (RDNA3+) **[U exact gen]** | `libsvtav1` (BSD-3-Clause-Clear + AOM patent license **[U]**), `librav1e` (BSD-2), `libaom` (BSD-2) |
| VP9 | `vp9_qsv` | `libvpx` (BSD-3) |
| Audio | none | native `aac` encoder (LGPL, fine for 128–256 kbps), `libopus` (BSD-3). **`libfdk_aac` is nonfree and not redistributable** **[V]** |

- **LGPL build rules [V]:** never pass `--enable-gpl` or `--enable-nonfree`. That rules out **libx264, libx265, libxvid, libvidstab, librubberband, frei0r, avisynth** (GPL) and **libfdk_aac, OpenSSL** (nonfree). It also drops the **GPL filters in libavfilter**: `boxblur, eq, hqdn3d, delogo, smartblur, perspective, stereo3d, pp7, spp, uspp, fspp, nnedi, mpdecimate, cropdetect, colormatrix, owdenoise, vaguedenoiser, sab, histeq, kerndeint, mcdeint, phase, pullup, repeatfields, super2xsai, tinterlace, cover_rect, find_rect, blackframe, signature, lensfun (GPLv3)`. Use LGPL equivalents (`gblur`/`avgblur`, `colorlevels`/`curves`/`colorchannelmixer`, `nlmeans`/`atadenoise`, `cropdetect` → our own) or our shaders. Some libraries need `--enable-version3` (Apache-2.0 mbedTLS etc.), which turns the build into LGPL**v3**. Avoid that unless needed. Ship as **shared DLLs or separate exe** (we already use processes), include the LGPL text, the exact configure line and the **corresponding source** (or a written offer), and let users replace the binaries.
- **HDR (Windows):** HEVC Main10 via `hevc_nvenc -profile:v main10 -pix_fmt p010le` with `-color_primaries bt2020 -color_trc smpte2084|arib-std-b67 -colorspace bt2020nc`. Mastering-display/CLL SEI injection support varies by encoder **[U]**. Tone-mapping options: `libplacebo` filter (LGPL-2.1, Vulkan) or `zscale` (zimg, WTFPL) + `tonemap` (LGPL) **[U]**. The Skia compositor would need fp16 surfaces for HDR. Recommendation: **SDR-only export in v1 on Windows too**.
- **Patents (both platforms, especially Windows):** H.264/HEVC/AAC are patent-encumbered (Via LA / Access Advance pools). On Android the OS/OEM codecs carry the licences. On Windows, prefer GPU and Media Foundation encoders, which carry vendor/OS licences. Shipping FFmpeg's *software* H.264/HEVC decoders and AAC encoder in a commercial product may need a patent review **[U, legal]**. AV1/VP9/Opus are royalty-free by design.

### Shared in `:core`

The export presets model (resolution, fps, bitrate, codec, container), bitrate heuristics, the audio mix-down (same code as preview), the **encoder-capability negotiation** (platform reports capabilities, `:core` picks a preset), and the progress/ETA model.

### Risks

- An LGPL build loses the best software H.264 encoder (x264). Quality and size depend on GPU encoders. A machine without a GPU encoder gets OpenH264/MF quality **[U]**.
- HDR end-to-end is a large consistency problem (effects, compositor precision, metadata).
- Codec patent exposure on Windows **[U legal]**.

**Effort:** Android export **M** (it mostly falls out of the preview work). Windows export pipeline **M**. FFmpeg LGPL build + CI + compliance bundle **M**. HEVC/AV1 options **S** each. HDR **L–XL**.

---

## 3. Effects, filters, LUTs, keyframes, masks, chroma key, blend modes, transitions

### Shared shader approach (recommended)

Write every effect once as a **GLSL-subset "kernel"** stored in `:core` resources (e.g. `core/src/main/resources/shaders/*.efx`):

```glsl
// efx: id=color.vibrance version=1
uniform float uAmount;              // schema in :core: range -1..1, default 0, keyframeable
vec4 efx(vec2 uv) {                 // uv in 0..1
  vec4 c = SAMPLE(uInput, uv);      // macro, expanded per backend
  float m = max(c.r, max(c.g, c.b)), a = (c.r + c.g + c.b) / 3.0;
  return vec4(mix(c.rgb, vec3(m), -uAmount * (m - a) * 3.0), c.a);
}
```

A small generator in `:core` (pure string templating with a validator, no full compiler) wraps the kernel for each backend:

- **Android:** GLSL ES 3.0 (`#version 300 es`, `texture(uInput, uv)`) inside a Media3 `BaseGlShaderProgram`/`GlEffect`. The effect receives `presentationTimeUs`, so keyframes are evaluated per frame from the `:core` curve.
- **Windows:** **SkSL** for Skiko `RuntimeEffect` (`uniform shader uInput; half4 main(float2 p){ … uInput.eval(p*size) … }`). SkSL is GLSL-like, so most color math compiles unchanged. Differences to handle are pixel vs. normalized coordinates, `eval` vs `texture`, and no `#version`/precision qualifiers **[V for the SkSL model]**. Android 13+ also has **AGSL** (`RuntimeShader`), the same language as SkSL, which can be used for Compose UI previews (effect thumbnails) **[S]**.
- **Plan B for exact parity:** run the GLES variant on desktop via LWJGL (see §1).

Keep kernels inside a "portable subset": no derivatives, no integer bit ops, no dynamic loops over textures, at most 4 input textures, highp floats. Add CI that compiles every kernel for both targets: `glslangValidator` for ES 3.0, and Skia's `RuntimeEffect.makeForShader` in a JVM unit test.

### Feature notes

- **Filters / adjustments:** brightness, contrast, saturation, exposure, temperature/tint, highlights/shadows, vibrance, HSL, vignette, grain, sharpen, blur (separable Gaussian, two passes). Media3 has built-ins (`RgbMatrix`, `HslAdjustment`, `Contrast`, `Brightness`) **[S]**, but **use our kernels on both platforms for parity**.
- **.cube LUTs:** parse Adobe/Resolve `.cube` in `:core` (`LUT_3D_SIZE`, `DOMAIN_MIN/MAX`, optional `LUT_1D_SIZE`, `TITLE`; typical sizes 17/33/65). Upload as a 2D tiled texture (portable across GLES and Skia). Sample with trilinear, or tetrahedral for quality, in the kernel. Intensity = mix with the original. Media3 also has `SingleColorLut` (3D LUT from an int cube) **[S]** for an Android-only fast path. **LUT content:** most "free LUT packs" forbid redistribution, so author our own looks and ship them as `.cube` under our license.
- **Keyframes:** `:core` evaluates `Keyframed<T>` (linear, hold, cubic-bezier like CSS `cubic-bezier()`, plus presets). Spatial paths (position) use Catmull-Rom or bezier handles. Evaluation must be bit-identical on both platforms: use pure Kotlin `Double` math with no platform `Interpolator`s.
- **Masks:** analytic SDF shapes (linear, mirror, circle/ellipse, rectangle with rounded corners), plus feather, invert and expand, evaluated in the shader. Shape masks for stars and hearts come from a small SDF/texture library. AI masks (person, sky) come in as an extra texture (§6).
- **Chroma key:** key in YCbCr/CbCr distance from the key color with `similarity` + `smoothness`, then **spill suppression** (desaturate toward the key hue). An optional "pick color" from the frame. Two-pass light erode/blur of the matte.
- **Blend modes:** implement the W3C Compositing & Blending formulas (multiply, screen, overlay, darken, lighten, color dodge/burn, hard/soft light, difference, exclusion, hue, saturation, color, luminosity, add). Skia has all of these natively (`BlendMode`) on Windows. Android needs them in our custom `VideoCompositor` shader (§1). The default Media3 compositor does alpha-over only **[U]**.
- **Transitions:** **[gl-transitions](https://github.com/gl-transitions/gl-transitions) is MIT. Each transition states its license in its header; "all are MIT except two under BSD licenses". A missing header means MIT** **[V]**. The signature `vec4 transition(vec2 uv)` with `getFromColor/getToColor`, `progress`, `ratio` wraps easily into our kernel template (2 inputs). In the model, a transition is an overlap of two clips on the same track. Android renders it either via a custom compositor shader or by making the overlap a 2-input `GlEffect`; this needs a spike **[U]**. Desktop uses SkSL with two child shaders. Keep the per-transition license and author in the manifest.
- **Speed ramps, freeze frame, reverse:** speed curves are evaluated in `:core`. Reverse playback needs all-intra proxies (decode-backwards is impractical on hardware decoders).

### Libraries

| Library | License | Use |
|---|---|---|
| [gl-transitions](https://github.com/gl-transitions/gl-transitions) | MIT (2 transitions BSD) 🟢 [V] | Transition shaders |
| Media3 `effect` module | Apache-2.0 🟢 | GlEffect plumbing, overlays |
| Skia SkSL / Skiko RuntimeEffect | BSD-3 / Apache-2.0 🟢 | Desktop effects |
| [glslang](https://github.com/KhronosGroup/glslang) (CI only) | BSD-3 & others 🟢 | Shader validation |

### Risks

SkSL vs GLSL drift; HDR/fp16 support in kernels; Media3 multi-input compositing for blend modes and transitions in *preview* **[U]**; GPU precision differences (mediump on some Mali/Adreno, so force highp).

**Effort:** kernel system + generator + CI **M**. ~25 filters/adjustments **M**. LUT **S**. Keyframes engine + UI **M**. Masks **M**. Chroma key **S**. Blend modes (with custom Android compositor) **L**. 30–50 transitions **M**.

---

## 4. Text, captions, speech, translation, TTS

### Speech-to-text (auto captions)

**Recommended: [whisper.cpp](https://github.com/ggml-org/whisper.cpp) (MIT) with OpenAI Whisper weights (MIT), the same engine on both platforms.**

| Model | Disk | RAM (approx.) | Where |
|---|---|---|---|
| tiny | 75 MiB | ~273 MB | low-end phones, live preview |
| base | 142 MiB | ~388 MB | **default on phones** |
| small | 466 MiB | ~852 MB | high-end phones / PC default |
| medium | 1.5 GiB | ~2.1 GB | PC |
| large(-v3/turbo) | 2.9 GiB | ~3.9 GB | PC with GPU |

(Disk/RAM from the whisper.cpp README **[V]**. Quantized `q5_0`/`q8_0` variants shrink these further **[V]**.)

- **Android:** NDK/CMake build like `examples/whisper.android` **[V]** with JNI from Kotlin. Assume **CPU-only on Android** (a third-party guide says there is no Android GPU acceleration **[S]**; the Vulkan backend exists but Android maturity is **[U]**). Use **Silero VAD** (`--vad`, supported **[V]**) to skip silence and chunk audio. Expect `base` to be faster than real time on recent mid-range phones **[U, benchmark]**. Download models on first use rather than bundling them, to keep the APK small.
- **Windows:** run `whisper-cli` as a process (matches our FFmpeg-process style) or via the JNI/JNA bindings. GPU through **Vulkan** (cross-vendor) or CUDA **[V]**. A neat option: **FFmpeg 8.0+ has an `af_whisper` filter** backed by whisper.cpp **[V]**. whisper.cpp is MIT, so enabling it in our LGPL build is fine **[S]**.
- **Word timestamps:** whisper.cpp has token-level timestamps (`-ml 1`, "experimental") **[V]** and a DTW-based alignment mode (exact flags **[U]**; check `whisper-cli --help` for our pinned version). Token/DTW timings are typically within tens of ms to a few hundred ms of the true boundaries **[S]**, which is fine for karaoke-style word highlighting. Optional refinement: snap word edges to energy/VAD boundaries in `:core`.
- **Alternative runtime:** [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0 **[S]**) runs Whisper, Paraformer, SenseVoice and Moonshine ONNX models on Android and Windows with Java/Kotlin APIs **[S]**. Each model's license must be checked separately.
- **`:core`:** transcript → caption segmentation (max chars per line, max 2 lines, min/max duration, chars-per-second limit, break at punctuation or pauses), plus a style preset. Output is a batch of `TextClip` ops (one op batch, so it syncs atomically). SRT/VTT import and export live here too.

### Translation (on-device)

| Option | License | Notes |
|---|---|---|
| **[Bergamot translator](https://github.com/browsermt/bergamot-translator)** + **[Firefox Translations models](https://github.com/mozilla/firefox-translations-models)** | Engine MPL-2.0 🟡 **[V]**. Models reported MPL-2.0 **[S]**, check the models repo LICENSE | Small int8 Marian student models (tens of MB per direction **[U]**), CPU-fast, mostly English-pivot pairs. MPL is file-level copyleft: publish changes to MPL files only. **Recommended.** |
| [OPUS-MT](https://github.com/Helsinki-NLP/Opus-MT) (Marian) via [CTranslate2](https://github.com/OpenNMT/CTranslate2) (MIT) | Models CC-BY-4.0 🟡 **[U]** | Many pairs. Attribution needed. Bigger models. Android build of CTranslate2 **[U]** |
| NLLB-200 | **CC-BY-NC-4.0 🔴 [S, model cards]** | **Non-commercial. Do not ship.** |
| Google ML Kit Translation (Android) | Free, proprietary, Play-services download | Android-only optional extra. Not on Windows |

### Text-to-speech (on-device)

| Option | License | Notes |
|---|---|---|
| **Android `TextToSpeech` (`synthesizeToFile`)** | OS component 🟢 | Free, zero size. Quality and languages vary by device/engine. Terms for re-using generated audio commercially depend on the installed engine **[U]** |
| **Windows SAPI / `Windows.Media.SpeechSynthesis`** | OS component 🟢 | Call via a tiny helper (PowerShell/.NET or JNA) **[U]** |
| **[Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M)** via sherpa-onnx or ONNX Runtime | Weights **Apache-2.0 🟢 [S]**. **But it phonemizes with espeak-ng (GPL-3.0) 🔴** | Best quality/size ratio (~82M params, ~80–330 MB depending on quantization **[U]**). Needs a G2P that **avoids espeak-ng** (e.g. a lexicon-based G2P for English; misaki license **[U]**) or legal sign-off |
| [Piper](https://github.com/OHF-Voice/piper1-gpl) voices | **Piper code is now GPL-3.0(-or-later) 🔴** (the old MIT `rhasspy/piper` is archived) **[S]**. Voices: per-voice licenses, often CC-BY / CC0 / some **non-commercial** 🟡/🔴 | Run voice `.onnx` files through sherpa-onnx (Apache-2.0) instead of Piper code. Still needs espeak-ng phonemes (**GPL-3.0**). A third-party MIT fork, [piper-plus](https://github.com/ayutaz/piper-plus), claims no espeak dependency **[U]** |

**Recommendation:** v1 uses OS TTS on both platforms. Neural TTS (Kokoro) is a Phase-4 item, *after* we either ship an espeak-free G2P or get a legal opinion. Running espeak-ng as a separate process ("aggregation") is a common argument, but it is **[U legal]**.

### Text rendering & animation

- **`:core`:** text style model (font asset, size, fill/gradient, stroke, shadow, background box, letter/line spacing, alignment) and **animation presets** expressed as per-glyph keyframe functions (typewriter, fade-up, bounce, wave, karaoke highlight driven by word timestamps).
- **Android:** `StaticLayout` on an Android `Canvas` → bitmap → Media3 `BitmapOverlay`/`TextOverlay` (TextOverlay takes `SpannableString` **[S]**), or render glyph quads in our compositor for per-glyph animation. Use `Layout.getPrimaryHorizontal`/`getLineBounds` for glyph positions.
- **Windows:** Skia `Paragraph` API (Skiko `org.jetbrains.skia.paragraph`) with `getRectsForRange` for glyph boxes.
- **Parity risk:** Android (Minikin + HarfBuzz) and Skia (SkShaper + HarfBuzz) can break lines differently. Mitigations: **always use bundled font files, never system fonts**, use a fixed text-box width in the model, and add golden tests. If drift persists, compute line breaks in `:core` (greedy, using advances measured on the device that created the clip) and store explicit breaks in the model.
- Emoji in text: Noto Color Emoji (OFL) bundled on desktop. Android uses the system font **[U parity]**.

### Risks

espeak-ng GPL in neural TTS; non-commercial MT models; Whisper hallucinations on music or silence (mitigate with VAD and a no-speech threshold); model download size; line-break parity.

**Effort:** auto-captions (both platforms) **L**. Caption styles/karaoke **M**. Translation (Bergamot) **M–L**. OS TTS **S** each. Neural TTS **L** (+ licensing). Text engine + animations **L**.

---

## 5. Audio

### Mixing (shared)

- **Implement the mixer in `:core`** as pure Kotlin on float PCM (48 kHz stereo internal): per-clip gain keyframes, fades, pan, speed with pitch preservation (see below), track mute/solo, master limiter. The same code drives preview (Android via a Media3 `AudioProcessor`; Windows feeding `SourceDataLine`) and export, so loudness matches exactly.
- **Decoding:** Android MediaCodec/Media3. Windows `ffmpeg -f f32le -ar 48000 -ac 2 pipe:1`.
- **Waveforms:** peak files (min/max per 256 samples), computed at import and cached by media hash.

### Feature recommendations

| Feature | Recommendation | License |
|---|---|---|
| **Beat detection** | **Ship a `:core` Kotlin implementation** (spectral-flux onset envelope → tempo by autocorrelation/comb filter → dynamic-programming beat tracker, Ellis 2007), **S–M**. For higher quality, **[Beat This!](https://github.com/CPJKU/beat_this)** ONNX (beats + downbeats) | Beat This!: **MIT code+weights 🟢 [S]**. **aubio is GPL-3 🔴 [V]** (commercial licence on request). **Essentia is AGPL-3 🔴 [U]**. madmom models CC-BY-NC-SA 🔴 **[U]**. BeatNet shows a CC-BY-4.0 badge **[S]** |
| **Noise reduction** | **[RNNoise](https://gitlab.xiph.org/xiph/rnnoise)** first (tiny, real-time, voice, 48 kHz). **[DeepFilterNet](https://github.com/Rikorose/DeepFilterNet)** (ONNX) as "HQ" mode, especially on desktop | RNNoise **BSD-3 🟢 [V]**. DeepFilterNet **MIT/Apache-2.0 🟢 [S]**. FFmpeg `arnndn`/`afftdn` (LGPL) usable on Windows |
| **Loudness normalization** | EBU R128 / ITU-R BS.1770 in `:core` (K-weighting biquads + 400 ms blocks + absolute/relative gating + true-peak via 4× oversampling): **S**. Targets: −14 LUFS (social), −16 (podcast), −23 (EBU). Cross-check with FFmpeg `ebur128`/`loudnorm` in tests | [libebur128](https://github.com/jiixyj/libebur128) is MIT 🟢 if you'd rather wrap it |
| **Voice changer** | Pitch/formant: **[Signalsmith Stretch](https://github.com/Signalsmith-Audio/signalsmith-stretch)** (header-only C++, JNI) or **Sonic** (inside Media3, Java). Effects (robot = ring mod, chipmunk/deep = pitch, echo, reverb = Freeverb, telephone = band-pass, megaphone = bandpass+distortion) in `:core` | Signalsmith **MIT 🟢 [S]**. Sonic Apache-2.0 🟢 **[U]**. SoundTouch LGPL-2.1 🟡 **[S]**. **Rubber Band GPL / paid 🔴 [V]** (FFmpeg `rubberband` filter needs a GPL build) |
| **Ducking** | "Auto-duck" analyses voice tracks (VAD/RMS sidechain with attack/release) and **writes volume keyframes onto the music clip as ops**. The result is deterministic, editable and syncs naturally. No runtime sidechain DSP needed | Own code 🟢 |
| **Time-stretch for speed changes** | Sonic (Android, already used by Media3 speed changes) and the same algorithm ported to `:core`, or Signalsmith on both | as above |

**Desktop audio output:** `javax.sound.sampled` is enough for an editor. For lower latency, [miniaudio](https://github.com/mackron/miniaudio) (MIT-0/public domain) via JNI **[U]**.

### Risks

Pitch-shifter quality (formant preservation); A/V sync drift on desktop (audio clock must be master); DeepFilterNet's CPU cost on low-end phones **[U]**.

**Effort:** mixer + waveforms **M**. Loudness **S**. Beat detection **M**. Noise reduction (RNNoise both platforms) **M**. DeepFilterNet **M**. Voice changer **M**. Ducking **S**.

---

## 6. AI vision

### Runtime choice

- **Standardise on ONNX models + [ONNX Runtime](https://github.com/microsoft/onnxruntime) (MIT 🟢) on both platforms.** That gives one model file per feature, and pre/post-processing (resize, normalize, NMS, mask smoothing) written once in `:core` Kotlin on `FloatArray`s.
  - Android: `com.microsoft.onnxruntime:onnxruntime-android`, with XNNPACK EP (CPU). NNAPI EP is legacy (NNAPI is deprecated from Android 15). A vendor EP such as QNN for Snapdragon is optional **[U]**.
  - Windows: official Java artifacts are on Maven Central (CPU; CUDA `onnxruntime_gpu`) **[V]**. **DirectML is officially packaged for NuGet/C, not Maven**. There is a one-version community Maven build (`io.github.eduramiba:onnxruntime-directml`) **[S]**. **DirectML itself is in sustained engineering, and Microsoft points new work to Windows ML** **[S]**. Practical route: ship `onnxruntime.dll` (DirectML build) and call it via our own thin JNI, or run inference in a small native helper process. Treat a GPU EP as an optional accelerator with CPU fallback.
- **Android-only accelerators where they clearly win:** **MediaPipe Tasks** (Apache-2.0) for real-time selfie segmentation, face landmarks and object detection, and **LiteRT** (Apache-2.0; GPU via ML Drift, NPU via vendor libs from LiteRT 2.3.0 on API 31+) **[S]**. LiteRT also supports Windows from C++/Python **[S]**, but there is no official JVM desktop binding **[U]**.

### Feature matrix

| Feature | Android (mid-range, realistic) | Windows | Models & licenses |
|---|---|---|---|
| **Background removal, real-time preview** | MediaPipe **Selfie Segmenter** (256×256 input, real-time on phones **[U fps]**) or the multiclass variant (hair, body-skin, face-skin, clothes) **[V categories]** | Same model as ONNX (community conversions exist **[S]**) | Selfie segmenter **Apache-2.0 🟢 [V, model card]** |
| **Background removal, HQ (export/images)** | Too slow per frame for long clips on mid-range phones **[U]**: offer for photos and short clips, or "finish on PC" | **BiRefNet_lite** ONNX at 1024² with GPU | **BiRefNet / BiRefNet_lite: MIT 🟢 [S]**. **RMBG-1.4/2.0 (BRIA): CC-BY-NC / commercial agreement 🔴 [S]**. **MODNet: conflicting (CC-BY-NC-SA in the README vs. Apache-2.0 file later) 🟡/🔴, don't ship until verified [S]**. **U²-Net code Apache-2.0, weights/data need review 🟡 [S]**. **RobustVideoMatting: GPL-3.0 🔴 [S]** |
| Temporal stability of masks | `:core` EMA + guided-filter refinement in shader; optical-flow warp of the previous mask **[U]** | same | own |
| **Auto reframe** (16:9 → 9:16) | Face/person detection on a 360p proxy every N frames (MediaPipe BlazeFace / object detector), then `:core` smoothing (One-Euro / Kalman filter, dead-zone, max pan speed, scene-cut reset) → **crop keyframes as ops** | Same with ONNX ports | MediaPipe models Apache-2.0 🟢. Detectors: YOLOX / NanoDet / RT-DETR **Apache-2.0 🟢 [U]**. **Avoid Ultralytics YOLOv5/v8/11: AGPL-3.0 🔴 [U]** |
| **Motion tracking** (pin text or sticker to an object) | OpenCV: `calcOpticalFlowPyrLK` on features inside the box + `estimateAffinePartial2D` (robust), or `TrackerNano`/`TrackerVit` (DNN) on a proxy. Store the path as keyframes | same (OpenCV Java via bytedeco or openpnp) | **OpenCV Apache-2.0 since 4.5.0 🟢 [U, from memory]** |
| **Stabilization** | Own pipeline: OpenCV feature tracking → per-frame similarity transform → trajectory smoothing (moving average or L1-optimal path) → warp + auto-zoom crop in our shader. Run on a proxy and store the transforms as a derived cache | same, or FFmpeg `deshake` (LGPL **[U]**) as a quick fallback | **vid.stab GPL 🔴 [V]** (FFmpeg `vidstab*` needs `--enable-gpl`). **Gyroflow GPL-3.0 🔴 [S]**. OpenCV `videostab` module (main repo in 4.x docs, "extra modules" in 5.0 **[S]**) |
| **Upscale / enhance** | Photos and short clips only. A 4× upscale of 1080p frames takes seconds per frame on mid-range phones **[U]** | **Real-ESRGAN** (`realesr-general-x4v3` small model, `realesr-animevideov3` for video) via ONNX/DirectML, or ncnn-Vulkan builds | **Real-ESRGAN BSD-3 🟢 [S]** (check per-weight files). [ncnn](https://github.com/Tencent/ncnn) BSD-3 🟢 |
| **Object removal / inpainting** | **MI-GAN** (designed for mobile; a LiteRT build exists **[S]**) for photos and static-camera clips | **LaMa** (big-lama ONNX 512×512) or MI-GAN | **MI-GAN MIT 🟢 [S]**. **LaMa Apache-2.0 🟢 [S]** (trained on Places, CC-BY **[S]**). **ProPainter (true video inpainting) NTU S-Lab non-commercial 🔴 [S]** |
| **Face retouch** | MediaPipe **Face Landmarker** (478 landmarks) → skin smoothing (bilateral/guided filter masked by face-skin segmentation), teeth/eye brighten, mesh-warp slim/enlarge in shader | Face-landmark ONNX port **[U]** or a MediaPipe C++ helper **[U]** | MediaPipe Apache-2.0 🟢. Whether the `.task` bundle license covers every bundled asset has been raised as a question on Google's forum **[S]** |

**Video object removal** without a non-commercial model is research-grade. Do it as per-frame MI-GAN/LaMa with a tracked mask and temporal blending, accept some flicker, and label it "beta". **XL**.

### Model size & speed planning (rough, verify with benchmarks)

| Model | Size (approx.) | Mid-range phone | PC (GPU) |
|---|---|---|---|
| MediaPipe selfie segmenter | ~0.5 MB **[U]** | real-time **[U]** | real-time |
| BiRefNet_lite | ~170–200 MB fp32, less fp16/int8 **[U]** | seconds/frame **[U]** | ~10–30 fps at 1024² on a mid GPU **[U]** |
| Real-ESRGAN general-x4v3 | a few MB **[U]** | ~1–5 s per 1080p frame **[U]** | several fps **[U]** |
| MI-GAN 512 | tens of MB **[U]** | sub-second per 512² **[U]** | fast |
| LaMa big | ~200 MB **[U]** | too slow, desktop only | ~0.1–0.3 s per 512² **[U]** |
| Whisper base / small | 142 / 466 MiB **[V]** | see §4 | faster than real time |

### Cross-device AI strategy

Make **"heavy AI runs on the PC"** a first-class feature. The phone requests a job (e.g. HQ background removal for clip X). The PC computes it from the original media and ships the result (mask video or transform file) back as a derived, content-addressed cache. The project model only records "effect enabled + params", so both devices render the same output once the cache exists.

### Risks

Model licensing (many popular models are NC/GPL/AGPL; see the 🔴 entries); DirectML's future and the missing official Java package; mid-range phone speed; temporal flicker; APK size (download models on demand, with checksums).

**Effort:** ONNX runtime layer + model download manager **M**. Real-time selfie BG removal (Android) **M**, desktop **M**. HQ matting **L**. Auto reframe **L**. Motion tracking **L**. Stabilization **L**. Upscale **M**. Inpainting (photo) **M**, video **XL**. Face retouch **L**.

---

## 7. Cross-device sync of large media

`:core` already has op sync, UDP-beacon discovery (`LanBeacon`/`LanScanner`, 2 s broadcast) and `Media.sha256`. Recommended additions:

### Transfer design

1. **Identity = SHA-256 of the original file** (already in the model). Hash in the background after import. Until it finishes, use a *quick fingerprint* (`size + SHA-256(first 1 MiB + last 1 MiB)`) to show "probably same file" **[design]**.
2. **Content-addressed store** on each device: `media/<sha256>` (originals) and `proxies/<sha256>`. Dedupe falls out of this. Device-local availability ("I have the original", "I have a 540p proxy") is **local state, not synced ops**. It is exchanged in a `HAVE/WANT` handshake.
3. **Chunking:** fixed 4–8 MiB chunks with a per-chunk hash (SHA-256 or BLAKE3) listed in a manifest. Video files are immutable, so content-defined chunking (FastCDC) adds little except for re-exported or edited files.
4. **Transport:** plain **HTTP range requests over TLS** (Ktor server on both sides, OkHttp/Ktor client). Resumability, parallel chunks and backpressure come for free. A bitmap of verified chunks persists across restarts.
5. **Proxy-first:** send the 540p proxy (≈2–4 Mbps, so ~20–30 MB per minute) immediately so the other device can edit within seconds. Originals stream in the background, or only when needed (export, zoomed-in preview). If the exporting device lacks originals, offer "fetch originals" or "**remote export**" (the device that has them renders).
6. **Android specifics:** read originals via `ContentResolver` (SAF/MediaStore URIs) instead of copying them into app storage unless the user opts in. Use a foreground service / WorkManager for long transfers, a high-performance `WifiLock`, and a `MulticastLock` while discovering (already noted in `LanScanner`).

### Discovery

- Keep the **UDP broadcast beacon**. Add **mDNS/DNS-SD** (`_editforge._tcp`): Android `NsdManager` (built in), desktop [JmDNS](https://github.com/jmdns/jmdns) (Apache-2.0 **[U]**). Both fail on networks with client isolation (guest Wi-Fi, some mesh routers) **[U]**, so also offer **QR-code connect** (PC shows `editforge://host:port?fp=<cert fingerprint>&code=<pairing secret>`) and manual IP entry.
- **Windows Firewall:** the installer should add inbound rules for the TCP sync port and the UDP beacon port (private profile). Otherwise the first run triggers a prompt, or fails silently on public networks **[U]**.

### Security

- **Pairing:** the PC shows a QR code with an ephemeral public key, its certificate fingerprint and a one-time secret. The phone scans it (or types a 6–8-digit code; use a PAKE such as SPAKE2 for typed codes **[U library]**). Both store each other's long-term public key (Ed25519/X25519) and a device id.
- **Channel:** **TLS 1.3 with self-signed certificates pinned by public-key fingerprint** established at pairing. It works natively with Ktor/OkHttp/JSSE and covers both op sync and media. Alternative: the **Noise** protocol (XX for first contact, IK afterwards) via [noise-java](https://github.com/rweather/noise-java) (**MIT 🟢 [S]**). It is leaner, but we would own framing.
- Encrypt at rest only if required. Don't sync secrets in ops.

### Remote (non-LAN) sync, self-hostable

| Option | License | Fit |
|---|---|---|
| **[iroh](https://github.com/n0-computer/iroh)** (QUIC, hole punching, relay fallback, self-hostable relay with built-in ACME TLS) | MIT/Apache-2.0 🟢 **[S]** | Best technical fit. Rust, so JNI/uniffi bindings are needed **[U Kotlin bindings state]** |
| WebRTC data channels + self-hosted [coturn](https://github.com/coturn/coturn) TURN + tiny signaling server | libwebrtc BSD-3, coturn BSD-3 🟢 **[U]** | Mature NAT traversal. Heavy native dependency on desktop JVM **[U]** |
| Tailscale / [Headscale](https://github.com/juanfont/headscale) | Tailscale client BSD-3, Headscale BSD-3 🟢 **[U]** | Zero code: "if both devices are on your tailnet, enter the PC's tailnet IP". Good MVP for remote |
| Syncthing relay protocol (`strelaysrv`) | Relay code Expat/MIT per Debian **[S]**; Syncthing MPL-2.0 | Possible, but we'd reimplement the protocol |
| Optional cloud store (S3-compatible) | SeaweedFS Apache-2.0 🟢 **[U]**. **MinIO and Garage are AGPL-3.0 🔴 [U]** (fine for users to self-host, don't embed) | Optional extra only |

### Shared in `:core`

Manifest and chunk format, HAVE/WANT protocol messages (extend `sync/Protocol.kt`), transfer scheduler (proxy-first, priority = media used near the playhead), pairing state machine, and the content-addressed cache layout. Platform code provides sockets, TLS, file access and background-work glue.

### Risks

Wi-Fi throughput (a 10 GB 4K session can take ~15–30 min on typical 5 GHz links **[U]**); AP/client isolation; Android background limits; hash cost on phones (SHA-256 with ARMv8 crypto extensions is fast; check that the JCA provider uses it **[U]**); users deleting originals on one device.

**Effort:** chunked resumable transfer + CAS **M**. Proxy-first scheduling **M**. mDNS + QR + firewall rules **M**. Pairing + TLS pinning **M**. Remote via Tailscale docs **S**, via iroh/WebRTC **L–XL**.

---

## 8. Asset libraries (music, SFX, stickers, fonts)

| Source | License | Can we bundle it in the app? | Caveats |
|---|---|---|---|
| **[Google Fonts](https://fonts.google.com)** | Mostly **SIL OFL 1.1** (some Apache-2.0/UFL) 🟢 | **Yes.** The OFL explicitly allows bundling with software, including mobile apps **[V]** | Ship the copyright, license notice and license text. You can't sell a font on its own. Renaming rules apply if you modify fonts with Reserved Font Names **[V]**. Per-family license varies, so record each in the manifest |
| **[Noto Emoji](https://github.com/googlefonts/noto-emoji)** | Fonts **OFL-1.1**, images/tools **Apache-2.0** 🟢 **[S]** | Yes | Good default emoji set for stickers and text |
| **[Fluent Emoji](https://github.com/microsoft/fluentui-emoji)** (Microsoft) | **MIT** 🟢 **[S]** | Yes | Keep the license notice. 3D/flat/color styles make good sticker packs |
| **[OpenMoji](https://openmoji.org)** | **CC BY-SA 4.0** 🟡 **[V, FAQ]** | Yes, with attribution | **ShareAlike**: our modified versions must be CC BY-SA. Whether user videos become "adaptations" is unclear **[U legal]**. Prefer Noto/Fluent |
| Twemoji graphics | CC-BY-4.0 🟡 **[U]** | Yes, with attribution | Attribution in the app |
| **[Material Symbols](https://github.com/google/material-design-icons)** | Apache-2.0 🟢 **[U]** | Yes | UI icons and simple stickers |
| **[Kenney](https://kenney.nl/assets)** packs | **CC0** 🟢 **[U]** | Yes | UI SFX, simple graphics |
| **[Freesound](https://freesound.org)** | Per sound: **CC0**, **CC BY**, **CC BY-NC**, legacy *Sampling+* **[V, FAQ]** | Only **CC0** (and CC BY with attribution) | **Filter out BY-NC and Sampling+.** Store each sound's license and author. In-app *search via the Freesound API* for commercial apps needs separate API terms **[U]** |
| **[Pixabay](https://pixabay.com/service/license-summary/)** music/SFX | Pixabay Content License 🔴 for bundling | **No** (in our reading): the terms forbid distributing content "on a Standalone basis", and unmodified content counts as standalone **[V]**. Some tracks trigger YouTube Content ID claims **[S]** | Users can download from Pixabay themselves. We can deep-link but not re-host |
| **[Mixkit](https://mixkit.co)** (Envato) | Mixkit license 🔴 for bundling | **No.** The terms forbid making "any Item available to any third party" / sublicensing **[S]** | Same as Pixabay |
| Incompetech (Kevin MacLeod) | CC-BY-4.0 🟡 **[U]** | Technically yes | Every *end user's video* must credit too, which is awkward for a "no-credit" library |
| YouTube Audio Library | Not redistributable 🔴 **[U]** | No | |
| LottieFiles free animations | "Lottie Simple License" 🟡 **[U]** | Unclear for an in-app library | Prefer commissioned Lottie stickers (Media3 has a Lottie overlay module **[V]**) |

**Recommendation:** v1 bundles **OFL fonts (30–60 curated families), Noto/Fluent emoji stickers, CC0 SFX (Freesound CC0 + Kenney), our own LUTs and our own transitions**. For music, **commission or license a royalty-free pack with an explicit "redistribution inside an app" clause**. That is the only clean way to match CapCut's built-in music, and it is a paid but one-off cost, not a cloud dependency. Deliver extra packs as optional downloads from a static CDN (still free to the user). Keep a `license` record per asset and generate an in-app **Credits** screen plus optional per-project credits text.

**Effort:** asset manifest + pack format + downloader + credits screen **M**. Curation and legal review **M** (non-engineering).

---

## 9. Licensing summary: what NOT to ship

| 🔴 Avoid (or license commercially) | Why | Use instead |
|---|---|---|
| x264, x265, libvidstab, librubberband, frei0r, FFmpeg GPL filters (`boxblur`, `eq`, `hqdn3d`, `delogo`, …) | GPL; they force `--enable-gpl` **[V]** | GPU/MF encoders, OpenH264, SVT-AV1; our shaders; own stabilizer; Signalsmith/Sonic |
| libfdk_aac, OpenSSL in FFmpeg | nonfree → unredistributable **[V]** | native `aac`, Opus |
| aubio | GPL-3 **[V]** | own beat tracker, Beat This! (MIT) |
| Rubber Band | GPL or paid **[V]** | Signalsmith Stretch (MIT), Sonic |
| Piper (current repo), espeak-ng | GPL-3.0 **[S]** | OS TTS; Kokoro with an espeak-free G2P (after legal review) |
| NLLB-200 | CC-BY-NC-4.0 **[S]** | Bergamot/Firefox models, OPUS-MT |
| BRIA RMBG-1.4/2.0, ProPainter | non-commercial **[S]** | BiRefNet (MIT), MediaPipe, MI-GAN/LaMa |
| RobustVideoMatting, Gyroflow | GPL-3.0 **[S]** | MediaPipe + temporal smoothing; own stabilizer |
| Ultralytics YOLO | AGPL-3.0 **[U]** | YOLOX/NanoDet/RT-DETR (Apache-2.0) or MediaPipe |
| MODNet (until verified) | conflicting NC/Apache statements **[S]** | BiRefNet_lite, MediaPipe |
| Essentia, MinIO, Garage | AGPL-3.0 **[U]** | own code, SeaweedFS |
| Pixabay / Mixkit / YouTube Audio Library assets inside the app | redistribution forbidden **[V/S]** | Commissioned library, CC0 |

🟡 OK with obligations: FFmpeg LGPL (dynamic linking or a separate exe, source offer, notices, relinkability), MPL-2.0 (Bergamot), CC-BY assets (attribution), OpenMoji (CC BY-SA), SoundTouch (LGPL), OFL fonts (license text).

---

## 10. Recommended phased build order

**Phase 0: Foundations (3–5 weeks)**
- Extend the `:core` model (transform, opacity, blend, mask, effects, keyframes with stable ids, audio params, text style, asset refs). Add `RenderPlan` and the keyframe/easing/speed evaluators with exhaustive unit tests.
- Reproducible **LGPL FFmpeg build** for Windows (CI, configure flags recorded, source archive published) and the license-manifest → notices pipeline.
- Spikes (timeboxed): (a) Media3 `CompositionPlayer` with 3 overlapping sequences, custom compositor and live uniform updates; (b) Windows option-B decoder processes + Skia compositor at 1080p30 with 3 layers; (c) the same `.efx` kernel compiled to GLSL ES and SkSL with a golden-frame diff.

**Phase 1: MVP editor + sync (2–3 months)**
- Import/probe, proxies, filmstrips, waveforms.
- Multitrack preview on both platforms with scrubbing mode. Trim/split/move/speed/volume/fades. Basic text.
- Export H.264/AAC (Android Transformer; Windows Skia → ffmpeg with NVENC/QSV/AMF/MF).
- **Media sync:** CAS, chunked resumable HTTP transfer, proxy-first, QR pairing + pinned TLS, mDNS + broadcast discovery, firewall rules.
- Golden-frame parity tests in CI.

**Phase 2: Creative toolkit (2–3 months)**
- Shared shader effects (filters, adjustments, `.cube` LUTs), keyframe UI, masks, chroma key, blend modes (custom Android compositor), 30+ gl-transitions, text styles and animations, fonts/emoji/sticker packs, audio mixer polish, loudness normalization, beat markers (`:core` beat tracker), auto-duck.

**Phase 3: On-device AI "lite" (2–3 months)**
- ONNX Runtime layer and model downloader. **Auto captions (whisper.cpp)** with word highlighting. RNNoise. Real-time selfie background removal. Auto reframe (face/person + smoothing). Motion tracking (LK/OpenCV). "Run on PC" job offload for heavy tasks.

**Phase 4: Pro & heavy features (3+ months, mostly parallelizable)**
- Stabilization, HEVC/AV1 export, HDR (passthrough, then editing), translation (Bergamot), neural TTS (after the espeak decision), DeepFilterNet HQ denoise, HQ matting (BiRefNet), upscaling (Real-ESRGAN), photo/clip object removal (MI-GAN/LaMa), face retouch, voice changer suite.

**Phase 5: Beyond the LAN (1–2 months)**
- Documented Tailscale/Headscale path first (cheap), then built-in iroh or WebRTC + self-hostable relay/TURN. Optional cloud asset CDN and project backup.

---

## Sources

**Media3 / Android**
- Media3 1.9.0 "what's new" (CompositionPlayer experimental): https://android-developers.googleblog.com/2025/12/media3-190-whats-new.html
- Media3 1.10 release post: https://developer.android.com/blog/posts/media3-1-10-is-out
- CompositionPlayer API reference: https://developer.android.com/reference/kotlin/androidx/media3/transformer/CompositionPlayer
- VideoCompositorSettings guide: https://developer.android.com/media/media3/transformer/videocompositorsettings
- DefaultVideoCompositor reference: https://developer.android.com/reference/androidx/media3/effect/DefaultVideoCompositor
- Transformer tone mapping / HDR: https://developer.android.com/media/media3/transformer/tone-mapping
- Transformer supported formats: https://developer.android.com/media/media3/transformer/supported-formats
- Tensor G3 AV1 encoder: https://www.notebookcheck.net/Source-code-confirms-Google-Tensor-G3-as-the-first-smartphone-SoC-to-have-hardware-accelerated-AV1-encoding-support.806980.0.html ; MediaCodec encoders wiki: https://codec-wiki.pages.dev/docs/encoders_hw/mediacodec ; Pixel 10 AV1/VP9 recording: https://www.androidauthority.com/pixel-10-video-recording-av1-vp9-3586429

**FFmpeg / desktop**
- FFmpeg LICENSE.md (GPL parts, nonfree, version3): https://raw.githubusercontent.com/FFmpeg/FFmpeg/master/LICENSE.md ; legal page: https://ffmpeg.org/legal.html
- CUDA no longer nonfree (2016 commit): https://lists.ffmpeg.org/pipermail/ffmpeg-cvslog/2016-November/103166.html ; libnpp discussion: https://ffmpeg.org/pipermail/ffmpeg-devel/2024-September/333358.html ; NVIDIA FFmpeg guide: https://docs.nvidia.com/video-technologies/video-codec-sdk/13.0/ffmpeg-with-nvidia-gpu/index.html
- BtbN FFmpeg builds (gpl/lgpl/nonfree variants): https://github.com/BtbN/FFmpeg-Builds
- FFmpeg whisper filter: https://ffmpeg.org/doxygen/8.0/af__whisper_8c_source.html ; https://heise.de/-10522091 ; filter docs: https://ayosec.github.io/ffmpeg-filters-docs/8.1/Filters/Audio/whisper.html
- JavaCV/JavaCPP FFmpeg artifacts: https://central.sonatype.com/artifact/org.bytedeco/ffmpeg ; license thread: https://groups.google.com/g/javacv/c/zLKZKXDbDkQ
- Skia SkSL: https://skia.org/docs/user/sksl/ ; Compose Desktop shaders: https://www.pushing-pixels.org/2021/09/22/skia-shaders-in-compose-desktop.html ; CMP shaders: https://proandroiddev.com/how-to-implement-shaders-in-compose-multiplatform-android-ios-desktop-web-c86a36dd9666

**Effects**
- gl-transitions (README license statement): https://github.com/gl-transitions/gl-transitions ; npm: https://npmjs.com/package/gl-transitions

**Speech / text / TTS / translation**
- whisper.cpp: https://github.com/ggml-org/whisper.cpp ; Android example README: https://huggingface.co/spaces/natasa365/whisper.cpp/blob/main/examples/whisper.android.java/README.md ; Android CPU-only note: https://www.mintlify.com/mybigday/whisper.rn/platform-guides/android
- Whisper timestamp accuracy: https://arxiv.org/pdf/2408.16589 ; https://github.com/linto-ai/whisper-timestamped
- sherpa-onnx: https://github.com/k2-fsa/sherpa-onnx ; Kokoro in sherpa-onnx: https://k2-fsa.github.io/sherpa/onnx/tts/pretrained_models/kokoro.html
- Kokoro-82M model card (Apache-2.0, espeak-ng note): https://huggingface.co/hexgrad/Kokoro-82M ; commercial/espeak discussion: https://huggingface.co/hexgrad/Kokoro-82M/discussions/50
- Piper GPL move: https://raw.githubusercontent.com/OHF-Voice/piper1-gpl/main/README.md ; https://newreleases.io/project/github/OHF-Voice/piper1-gpl/release/v1.3.0 ; piper-plus: https://github.com/ayutaz/piper-plus/
- espeak-ng-data GPL in voice packs: https://huggingface.co/Duy899/storivox-models
- NLLB-200 license: https://huggingface.co/facebook/nllb-200-distilled-600M/blob/main/README.md ; https://github.com/gordicaleksa/Open-NLLB
- Bergamot / Firefox Translations: https://firefox-source-docs.mozilla.org/toolkit/components/translations/resources/03_bergamot.html ; https://github.com/mozilla/firefox-translations-models ; https://searchfox.org/mozilla-central/source/toolkit/components/translations/bergamot-translator/moz.yaml ; https://en.wikipedia.org/wiki/Project_Bergamot

**Audio**
- RNNoise: https://gitlab.xiph.org/xiph/rnnoise/-/blob/master/COPYING ; DeepFilterNet: https://libraries.io/pypi/deepfilternet
- aubio license: https://aubio.readthedocs.io/en/latest/about.html ; https://sources.debian.org/src/aubio/0.4.9-5/debian/copyright
- Beat This!: https://raw.githubusercontent.com/CPJKU/beat_this/main/README.md ; BeatNet: https://github.com/davies-w/BeatNet
- Signalsmith Stretch: https://doc.qt.io/QT-6/qtmultimedia-attribution-signalsmith-stretch.html ; Rubber Band licensing: https://breakfastquay.com/rubberband/license.html ; SoundTouch: https://www.github.com/RPCS3/soundtouch

**AI vision / runtimes**
- MediaPipe selfie model card (Apache-2.0): https://developers.google.cn/static/ml-kit/images/vision/selfie-segmentation/selfie-model-card.pdf ; Image segmenter guide: https://developers.google.com/edge/mediapipe/solutions/vision/image_segmenter/index ; Face Landmarker license question: https://discuss.ai.google.dev/t/mediapipe-face-landmarker-license-coverage-and-third-party-hosting-clarification/197824
- RMBG-2.0: https://huggingface.co/briaai/rmbg-2.0 ; BiRefNet_lite: https://huggingface.co/ZhengPeng7/BiRefNet_lite ; https://huggingface.co/onnx-community/BiRefNet_lite-ONNX
- MODNet license conflict: https://huggingface.co/boopathiraj/MODNet/blob/main/modnet/README.md ; https://huggingface.co/LiteraturePro/Modnet/tree/main ; U²-Net: https://huggingface.co/fastforks/u2net
- RobustVideoMatting GPL-3.0: https://sourceforge.net/projects/robust-video-matting.mirror/ ; ProPainter license: https://raw.githubusercontent.com/sczhou/ProPainter/main/README.md
- Real-ESRGAN: https://huggingface.co/moonbox-dev/Real-ESRGAN-MLX (BSD-3 per card) ; LaMa ONNX: https://huggingface.co/Carve/LaMa-ONNX ; MI-GAN: https://github.com/Picsart-AI-Research/MI-GAN ; https://huggingface.co/litert-community/MI-GAN-512-Places2-LiteRT
- Stabilization: Gyroflow (GPL-3): https://github.com/gyroflow/gyroflow/ ; vid.stab: https://github.com/georgmartius/vid.stab ; OpenCV videostab docs: https://docs.opencv.org/4.x/da/dde/stabilizer_8hpp.html ; https://docs.opencv.org/5.0/extra_modules/videostab.html
- ONNX Runtime DirectML EP: https://onnxruntime.ai/docs/execution-providers/DirectML-ExecutionProvider.html ; Java: https://onnxruntime.ai/docs/get-started/with-java.html ; community Maven DirectML: https://mvnrepository.com/artifact/io.github.eduramiba/onnxruntime-directml ; DirectML sustained engineering / Windows ML: https://github.com/microsoft/WindowsML
- LiteRT overview: https://developers.google.com/edge/litert/overview ; LiteRT universal framework: https://developers.googleblog.com/en/litert-the-universal-framework-for-on-device-ai/ ; NPU: https://developers.google.com/edge/litert/next/npu

**Sync / networking**
- iroh: https://github.com/n0-computer/iroh ; relays: https://docs.iroh.computer/concepts/relays ; iroh-relay crate: https://docs.rs/crate/iroh-relay/0.96.0
- Syncthing relay: https://docs.syncthing.net/users/strelaysrv ; license (Debian): https://metadata.ftp-master.debian.org/changelogs/main/s/syncthing/stable_copyright
- noise-java: https://github.com/rweather/noise-java ; Signal fork: https://central.sonatype.com/artifact/org.signal.forks/noise-java

**Assets**
- OFL usage FAQ: https://openfontlicense.org/how-to-use-ofl-fonts/ ; https://openfontlicense.org/ofl-faq/
- Noto Emoji: https://github.com/googlefonts/noto-emoji ; OpenMoji FAQ: https://openmoji.org/faq ; Fluent emoji (MIT, secondary): https://shop.emojipedia.org/pages/licenses
- Pixabay terms: https://pixabay.com/service/terms/ ; license summary: https://pixabay.com/en/service/license/
- Mixkit terms: https://mixkit.co/terms/
- Freesound FAQ: https://www.freesound.org/help/faq ; licensing summary: https://licenseorg.com/guide/music-audio/freesound
