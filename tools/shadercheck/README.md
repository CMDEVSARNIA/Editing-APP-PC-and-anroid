# Phone shader check

Renders the phone's GL shaders (from `app/.../Effects.kt` and `Moving.kt`) in headless Chromium's
WebGL, which speaks the same GLSL as Android's GLES2, and compares each frame with what FFmpeg makes
of the same input with the Windows renderer's filters. Needs ffmpeg and Playwright (Chromium).

```bash
cd tools/shadercheck && python3 prep.py && node check.js
```

`meanDiff` is the average difference per colour channel in 8-bit levels. Time values are multiples
of 1/25 s because a looped picture runs on a 1/25 s clock in FFmpeg; the flicker changes fast enough
that a rounded time looks like a wrong shader.
