const { chromium } = require('playwright');
const fs = require('fs');
const data = JSON.parse(fs.readFileSync('cases.json'));
(async () => {
  const browser = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
  const page = await browser.newPage();
  const out = await page.evaluate(async (data) => {
    const { W, H } = data;
    const canvas = document.createElement('canvas'); canvas.width = W; canvas.height = H;
    const gl = canvas.getContext('webgl', { premultipliedAlpha: false, preserveDrawingBuffer: true, antialias: false });
    if (!gl) return { error: 'no webgl' };
    async function image(b64) { const img = new Image(); img.src = 'data:image/png;base64,' + b64; await img.decode(); return img; }
    function tex(src, flip = true) {
      const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t);
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, flip); // texture y up, as Media3's frames (the person mask: top row first, as the app uploads it)
      if (src instanceof Image) gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, src);
      else gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, W, H, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
      for (const [k, v] of [[gl.TEXTURE_MIN_FILTER, gl.LINEAR], [gl.TEXTURE_MAG_FILTER, gl.LINEAR], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, k, v);
      return t;
    }
    const compiled = {}, logs = {};
    function program(name) {
      if (compiled[name]) return compiled[name];
      const mk = (type, s) => { const sh = gl.createShader(type); gl.shaderSource(sh, s); gl.compileShader(sh);
        if (!gl.getShaderParameter(sh, gl.COMPILE_STATUS)) throw new Error(name + ': ' + gl.getShaderInfoLog(sh)); return sh; };
      const p = gl.createProgram(); gl.attachShader(p, mk(gl.VERTEX_SHADER, data.vert)); gl.attachShader(p, mk(gl.FRAGMENT_SHADER, data.shaders[name])); gl.linkProgram(p);
      if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(name + ' link: ' + gl.getProgramInfoLog(p));
      return compiled[name] = p;
    }
    const buf = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, buf);
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1,-1,0,1, 1,-1,0,1, -1,1,0,1, 1,1,0,1]), gl.STATIC_DRAW);
    function draw(name, inputTex, uniforms, target) {
      const p = program(name); gl.useProgram(p);
      gl.bindFramebuffer(gl.FRAMEBUFFER, target);
      const loc = gl.getAttribLocation(p, 'aFramePosition'); gl.enableVertexAttribArray(loc); gl.vertexAttribPointer(loc, 4, gl.FLOAT, false, 0, 0);
      gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, inputTex); gl.uniform1i(gl.getUniformLocation(p, 'uTexSampler'), 0);
      // Neutral GRADE defaults, as the app's grade() sets them.
      const all = Object.assign({ uR: [1,0,0], uG: [0,1,0], uB: [0,0,1], uAdd: 0, uSat: 1, uNoise: 0, uSeed: 0, uSize: [W, H], uPeriod: 0, uDark: 0 }, uniforms);
      for (const [k, v] of Object.entries(all)) {
        const l = gl.getUniformLocation(p, k); if (l === null) continue;
        if (!Array.isArray(v)) gl.uniform1f(l, v); else if (v.length > 4) { if (k === 'uB') gl.uniform2fv(l, v); else gl.uniform4fv(l, v); } else if (v.length === 2) gl.uniform2fv(l, v); else if (v.length === 3) gl.uniform3fv(l, v); else gl.uniform4fv(l, v);
      }
      gl.viewport(0, 0, W, H); gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
    }
    function fbo() { const t = tex(null); const f = gl.createFramebuffer(); gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, t, 0); return [f, t]; }
    function read() { const px = new Uint8Array(W * H * 4); gl.readPixels(0, 0, W, H, gl.RGBA, gl.UNSIGNED_BYTE, px);
      const rgb = new Uint8Array(W * H * 3); // rows top first, like FFmpeg
      for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) for (let c = 0; c < 3; c++) rgb[(y * W + x) * 3 + c] = px[((H - 1 - y) * W + x) * 4 + c];
      return { rgb, alpha: Array.from(px.filter((_, i) => i % 4 === 3)) }; }
    const inputs = { in: tex(await image(data.input)), grey: tex(await image(data.grey)) };
    for (const [k, v] of Object.entries(data.frames || {})) inputs[k] = tex(await image(v));
    const results = [];
    for (const name of Object.keys(data.shaders)) { try { program(name); logs[name] = 'ok'; } catch (e) { logs[name] = String(e); } }
    for (const c of data.cases) {
      const input = inputs[c.input || 'in'];
      if (c.person) {
        const mask = tex(await image(data.layers), false);
        const bind = (name, unit, t) => { const p = program(c.shader); gl.useProgram(p); gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(gl.TEXTURE_2D, t); gl.uniform1i(gl.getUniformLocation(p, name), unit); };
        let blurred = input;
        if (c.person === 'blur') {
          const [f1, t1] = fbo(); const [f2, t2] = fbo();
          draw('BLUR', input, { uStep: [c.blur.step / W, 0], uSigma: c.blur.uSigma }, f1);
          draw('BLUR', t1, { uStep: [0, c.blur.step / H], uSigma: c.blur.uSigma }, f2);
          blurred = t2;
        }
        bind('uMask', 1, mask); if (c.shader === 'PERSON') bind('uBlurred', 2, blurred);
        draw(c.shader, input, c.u, null);
        if (c.person === 'cut') {
          const r = read(); const ref = Uint8Array.from(atob(c.ref), ch => ch.charCodeAt(0));
          let sum = 0, worst = 0;
          for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) { const d = Math.abs(r.alpha[(H - 1 - y) * W + x] - ref[(y * W + x) * 4 + 3]); sum += d; worst = Math.max(worst, d); }
          results.push({ name: c.name, meanDiff: +(sum / W / H).toFixed(2), worst });
          continue;
        }
      } else if (c.shader === 'BLUR2') {
        const [f1, t1] = fbo();
        draw('BLUR', input, { uStep: [1 / W, 0], uSigma: c.u.uSigma }, f1);
        draw('BLUR', t1, { uStep: [0, 1 / H], uSigma: c.u.uSigma }, null);
      } else if (c.textures) {
        // Extra samplers on units 1…, set before the draw binds unit 0.
        const p = program(c.shader); gl.useProgram(p);
        Object.entries(c.textures).forEach(([name, key], j) => {
          gl.activeTexture(gl.TEXTURE1 + j); gl.bindTexture(gl.TEXTURE_2D, inputs[key]); gl.uniform1i(gl.getUniformLocation(p, name), j + 1);
        });
        draw(c.shader, input, c.u, null);
      } else draw(c.shader, input, c.u, null);
      const got = read().rgb;
      const ref = Uint8Array.from(atob(c.ref), ch => ch.charCodeAt(0));
      if (c.spread) {
        const sd = a => { const g = []; for (let i = 1; i < a.length; i += 3) g.push(a[i]); const m = g.reduce((s, v) => s + v, 0) / g.length; return [m, Math.sqrt(g.reduce((s, v) => s + (v - m) ** 2, 0) / g.length)]; };
        results.push({ name: c.name, ffmpeg: sd(ref).map(v => +v.toFixed(2)), shader: sd(got).map(v => +v.toFixed(2)) });
        continue;
      }
      let sum = 0, n = 0, worst = 0;
      for (let y = 0; y < H; y++) for (let x = c.skipcol0 ? 1 : 0; x < W; x++) for (let k = 0; k < 3; k++) {
        const i = (y * W + x) * 3 + k; const d = Math.abs(got[i] - ref[i]); sum += d; n++; worst = Math.max(worst, d); }
      results.push({ name: c.name, meanDiff: +(sum / n).toFixed(2), worst });
    }
    // Overlays (snow, sparkles…): the particle shader on a clear layer vs the frames Windows draws (core Overlays.Painter).
    for (const o of data.overlays || []) {
      const clear = tex(null);
      draw('PARTICLES', clear, o.u, null);
      const r = read();
      const ref = Uint8Array.from(atob(o.rgba), ch => ch.charCodeAt(0));
      let sum = 0, n = 0, worst = 0, cov = 0;
      for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
        const i = y * W + x; const ga = r.alpha[(H - 1 - y) * W + x]; const ra = ref[i * 4 + 3];
        if (ra > 0) cov++;
        const vals = [[ga, ra]];
        for (let k = 0; k < 3; k++) vals.push([r.rgb[i * 3 + k] * ga / 255, ref[i * 4 + k] * ra / 255]);
        for (const [g, e] of vals) { const d = Math.abs(g - e); sum += d; n++; worst = Math.max(worst, d); }
      }
      results.push({ name: 'overlay ' + o.name, meanDiff: +(sum / n).toFixed(3), worst: +worst.toFixed(1), coveredPx: cov });
    }
    // Transition: moved 30% right, half see-through, 20% darker, compared with the input itself.
    {
      draw('COPY', inputs.in, {}, null); const plain = read().rgb;
      draw('TRANSITION', inputs.in, { uShift: 0.3, uAlpha: 0.5, uDark: 0.2 }, null); const r = read();
      const x0 = Math.round(0.3 * W); let sum = 0, n = 0, clearLeft = true, alphaOk = true;
      for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
        const a = r.alpha[(H - 1 - y) * W + x];
        if (x < x0 - 1) { if (a !== 0) clearLeft = false; continue; }
        if (x <= x0 + 1) continue;
        if (Math.abs(a - 128) > 1) alphaOk = false;
        for (let k = 0; k < 3; k++) { sum += Math.abs(r.rgb[(y * W + x) * 3 + k] - plain[(y * W + x - x0) * 3 + k] * 0.8); n++; }
      }
      results.push({ name: 'transition (slide + fade + dark)', meanDiff: +(sum / n).toFixed(2), clearLeft, alphaOk });
    }
    return { logs, results };
  }, data);
  console.log(JSON.stringify(out, null, 1));
  await browser.close();
})();
