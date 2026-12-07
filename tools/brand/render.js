// Renders design/*.svg to PNGs, the brand sheet and the Windows .ico (needs Playwright + ImageMagick).
//   node tools/brand/render.js
const { chromium } = require('playwright');
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

const root = path.resolve(__dirname, '..', '..');
const d = (...p) => path.join(root, 'design', ...p);
const sized = (svg, s) => svg.replace(/width="\d+" height="\d+"/, `width="${s}" height="${s}"`);
const font = fs.readFileSync(path.join(root, 'app/src/main/res/font/outfit.ttf')).toString('base64');

(async () => {
  const logo = fs.readFileSync(d('logo.svg'), 'utf8');
  const mark = fs.readFileSync(d('logo-mark.svg'), 'utf8');
  const mono = fs.readFileSync(d('logo-monochrome.svg'), 'utf8');
  const browser = await chromium.launch();
  const page = await browser.newPage();

  async function png(svg, size, out, radius = '0') {
    await page.setViewportSize({ width: size, height: size });
    await page.setContent(`<body style="margin:0;background:transparent"><div style="width:${size}px;height:${size}px;border-radius:${radius};overflow:hidden;line-height:0">${sized(svg, size)}</div></body>`);
    await page.screenshot({ path: out, omitBackground: true });
  }

  fs.mkdirSync(d('png'), { recursive: true });
  for (const s of [1024, 512, 192, 48]) await png(logo, s, d('png', `editforge-${s}.png`));
  await png(logo, 512, d('png', 'editforge-512-rounded.png'), '22%');
  await png(logo, 512, d('png', 'editforge-512-round.png'), '50%');

  // Windows icon: rounded square at every size Explorer asks for.
  const icoDir = fs.mkdtempSync(path.join(require('os').tmpdir(), 'efico-'));
  const icoPngs = [];
  for (const s of [16, 24, 32, 48, 64, 128, 256]) {
    const p = path.join(icoDir, `${s}.png`);
    await png(logo, s, p, '18%');
    icoPngs.push(p);
  }
  fs.mkdirSync(path.join(root, 'desktop/icons'), { recursive: true });
  execFileSync('convert', [...icoPngs, path.join(root, 'desktop/icons/editforge.ico')]);
  fs.copyFileSync(d('png', 'editforge-512-rounded.png'), path.join(root, 'desktop/icons/editforge.png'));

  // Brand sheet, laid out like CarForge's.
  const tile = (inner, style) => `<div class="tile" style="${style}">${inner}</div>`;
  const monoTile = sized(mono, 180).replace(/#000000/g, '#E8DCCB');
  await page.setViewportSize({ width: 1200, height: 720 });
  await page.setContent(`<html><head><style>
    @font-face { font-family: Outfit; src: url(data:font/ttf;base64,${font}); font-weight: 100 900; }
    body { margin:0; width:1200px; height:720px; background:#0C0E12; font-family:Outfit, sans-serif; color:#F3F3F6; }
    h1 { position:absolute; left:60px; top:34px; margin:0; font-size:44px; font-weight:800; letter-spacing:9px; color:#FF6A2B; }
    .sub { position:absolute; left:60px; top:100px; font-size:17px; color:#A6A5B6; }
    .row { position:absolute; left:60px; top:170px; display:flex; gap:40px; }
    .tile { width:180px; height:180px; overflow:hidden; line-height:0; }
    .cap { text-align:center; margin-top:14px; font-size:15px; color:#A6A5B6; }
    .lock { position:absolute; left:60px; top:430px; width:620px; height:240px; border:1px solid #23262E; border-radius:16px;
            background:#12151B; display:flex; align-items:center; justify-content:center; gap:22px; }
    .word { font-size:64px; font-weight:700; letter-spacing:-0.5px; }
    .word b { color:#FF6A2B; font-weight:700; }
    .pal { position:absolute; left:720px; top:170px; width:420px; height:500px; border:1px solid #23262E; border-radius:16px; background:#12151B; padding:28px; box-sizing:border-box; }
    .pal h2 { margin:0 0 18px; font-size:22px; font-weight:700; }
    .sw { display:flex; align-items:center; gap:16px; margin:12px 0; font-size:16px; }
    .sw i { width:44px; height:44px; border-radius:10px; display:inline-block; border:1px solid #2A2D36; }
    .sw small { color:#A6A5B6; display:block; font-size:13px; }
  </style></head><body>
    <h1>EDIT FORGE</h1>
    <div class="sub">Brand sheet · app icon, themed icon, wordmark, palette</div>
    <div class="row">
      <div>${tile(sized(logo, 180), 'border-radius:50%')}<div class="cap">Round launcher</div></div>
      <div>${tile(sized(logo, 180), 'border-radius:22%')}<div class="cap">Rounded square</div></div>
      <div>${tile(monoTile, 'border-radius:50%;background:#3B3127')}<div class="cap">Themed (Android 13+)</div></div>
    </div>
    <div class="lock">${sized(mark, 150).replace('<svg ', '<svg style="margin:-20px -18px -14px -22px" ')}<div class="word">Edit<b>Forge</b></div></div>
    <div class="pal"><h2>Palette</h2>
      <div class="sw"><i style="background:linear-gradient(#FFB547,#F2501D)"></i><div>Ember<small>#FFB547 → #F2501D · anvil, primary actions</small></div></div>
      <div class="sw"><i style="background:linear-gradient(135deg,#FFF6D6,#FFC24D)"></i><div>Hot metal<small>#FFF6D6 → #FFC24D · clips, highlights</small></div></div>
      <div class="sw"><i style="background:#FE624C"></i><div>Coral<small>#FE624C · playhead, cut, selection</small></div></div>
      <div class="sw"><i style="background:#FFD27A"></i><div>Spark<small>#FFD27A · sync activity, accents</small></div></div>
      <div class="sw"><i style="background:radial-gradient(#2B303B,#101318)"></i><div>Forge night<small>#2B303B → #101318 · backgrounds</small></div></div>
      <div class="sw"><i style="background:#F3F3F6"></i><div>Snow / Mist<small>#F3F3F6 / #A6A5B6 · text</small></div></div>
    </div>
  </body></html>`);
  await page.waitForTimeout(150);
  await page.screenshot({ path: d('brand-sheet.png') });
  await browser.close();
  console.log('rendered PNGs, brand sheet and desktop/icons/editforge.ico');
})();
