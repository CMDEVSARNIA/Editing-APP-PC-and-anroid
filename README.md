<p align="center"><img src="design/png/editforge-192.png" width="96" alt="EditForge logo"></p>

# EditForge

A video editor for **Android and Windows** that aims for CapCut-level features (and past them),
with everything running inside the app, and with **live sync**: open the same project on your PC
and your phone, and an edit on either one shows up on the other right away.

Part of the Forge family with ClipForge and CarForge: same dark, ember-and-coral look and the same
Kotlin toolchain.

> **Status: 0.7.** Phase 1 core plus keyframe animation, unlimited video/text/audio tracks, any canvas ratio with background fill, chroma key,
> camera tracking, and After Effects–style surface tracking with layers pinned to it. Live phone↔PC sync, real video preview, H.264 export and media
> transfer between devices work. Windows is tested end to end against real FFmpeg; the **Android
> preview and export compile but have not yet run on a real phone** (see [Not yet](#not-yet-be-aware)).
> Auto captions run on Windows; other AI features are later phases. See [Roadmap](#roadmap).

![Brand sheet](design/brand-sheet.png)

| Windows | Android layout |
|---|---|
| ![Windows editor](design/screens/desktop-editor.png) | <img src="design/screens/phone-editor.png" width="300"> |
| ![Green screen over a camera-tracked clip](design/screens/desktop-chroma.png) | <img src="design/screens/phone-tracking.png" width="300"> |
| ![A clip pinned to a tracked surface, with a label following it](design/screens/desktop-surface.png) | <img src="design/screens/phone-tracks.png" width="300"> |
| ![Three video layers, two text and two audio tracks, and the ratio menu](design/screens/desktop-tracks.png) | <img src="design/screens/phone-background.png" width="300"> |
| ![A keyframed layer: diamonds on the clip, keyframe controls](design/screens/desktop-keyframes.png) | |
| ![Dragging a file from the media bin onto the timeline: a ghost shows where it lands](design/screens/desktop-bin-drag.png) | |
| ![A 1.5 s dissolve between two clips, seen halfway through, with the Transitions panel](design/screens/desktop-transition.png) | |
| ![Export choices over a freeze frame; the first clip's sound fades in and out](design/screens/desktop-export.png) | |
| ![Auto captions and an imported subtitle file, each on its own Captions track](design/screens/desktop-captions.png) | |
| ![A Glitch clip on the Effects track over the footage, with the Effects tab open](design/screens/desktop-effects.png) | |

Screenshots are rendered by the real app code in `desktop/src/test` (the phone shot is the shared
UI at phone size, the same composables the APK runs).

## What works now

- **Projects:** new 9:16, 16:9 or 1:1 projects with Main, Text and Audio tracks; saved on the device.
- **Ratio (like CapCut's):** the ratio button in the top bar changes the canvas at any time: Original
  (your footage's shape), 9:16, 16:9, 1:1, 4:5, 3:4, 4:3, 2:1, 2.35:1, 1.85:1. Preview and export
  follow it. Sizes keep the short side at 1080 px and the long side at most 1920 px, so every
  hardware encoder takes them (4:5 exports 1080×1350, 2.35:1 exports 1920×818). Clips are re-fitted;
  positions, text and tracked surfaces keep their place relative to the canvas, and camera-tracked
  clips re-frame for the new shape.
- **Background (CapCut's Canvas):** for a main-track clip that doesn't fill the frame, choose Black,
  **Blur** (the clip itself, zoomed to fill and blurred, with a strength slider), **Colour** (swatches)
  or **Picture** (any image). It applies to that clip; **Apply to all clips** makes it the project's.
  Both apps blur the same way (cover at quarter size, Gaussian blur, scale up), so it looks alike.
  Background pictures are sent to the other device like any other file.
- **As many tracks as you want:** video layers, text tracks and audio tracks. **+ Overlay**,
  **+ Text** and **+ Audio** add at the playhead; when something is already there, the new clip
  goes on the next free track of that kind, or a new one (like CapCut), and dragging a clip onto
  another does the same. **+ Track** adds an empty one. Each track header has Mute, Hide, Bring
  forward / Send backward (which layer is in front) and Delete. The main track stays at the bottom.
  Every track plays and exports at once: layers composited, text tracks stacked, audio tracks mixed.
- **Timeline on Windows (desktop-style):** time runs from the left edge and the playhead moves. Click
  or drag on the ruler or empty space to move the playhead; drag any clip to move it (snaps to the
  playhead and clip edges, can change track); drag a clip's end to trim it; right-click a clip for
  Split, Duplicate, Delete and Ripple delete. The wheel scrolls along time, Ctrl + wheel zooms around
  the mouse, **Fit** shows the whole project, and the view follows the playhead while playing.
- **Clips show what's in them (Windows):** video and picture clips show a filmstrip of their frames
  (with the trim taken into account), and sound clips a waveform that follows their volume. They're
  made once per file in the background, so a clip may be plain for a moment after import.
- **Transitions (Windows and phone):** Dissolve, Dip to black and Slide on the cut between two touching clips
  on a picture track. Every such cut has a small marker on the timeline: click it to open the
  Transition panel (kind, duration 0.1–3 s, Remove, Apply to all cuts on the track). The left panel's
  **Transitions** tab, or **Ctrl+T** (a dissolve), puts one on the selected cut or the cut nearest the
  playhead; **Del** on a selected cut removes it. A transition sits across the cut, half on each clip,
  so nothing on the timeline moves. Where a clip has no footage past the cut, its first or last frame
  is held for the overlap. The sound cross-fades over the same time. Splitting a clip keeps its
  transition on the right-hand piece. Preview, scrubbing and export all show it (same FFmpeg graph).
  On the phone, tap the marker on a cut to open the same panel. The phone plays one clip at a time
  per Media3 sequence, so clips that overlap in a transition go on separate lanes (`Transitions.lanes`);
  of the two, whichever is drawn on top does the fade, which gives the same mix.
- **Export choices (Windows):** Export opens a panel: video (MP4) or sound only (M4A), resolution
  (480p, 720p, 1080p, 2K, 4K, or the project's own), frame rate, and quality (Smaller file,
  Recommended, Best), with the size and roughly how big the file will be. The phone still exports
  straight away at the project's settings.
- **Sound fades (Windows and phone):** Fade in and Fade out sliders on any clip with sound (up to half the clip,
  10 s), drawn as wedges on the clip. A split keeps the fade in on the left piece and the fade out on
  the right one. On the phone a small audio processor applies the same ramps (and the transitions'
  cross-fades), counting time from where Media3 says playback starts in the clip.
- **Freeze frame (Windows):** **Freeze** holds the frame under the playhead for 3 seconds: the clip
  is cut there, a still is put in, and the rest moves right. The still keeps the clip's look, place
  and fill (not its motion) and is saved in the media bin as a picture. One undo step.
- **Captions (Windows):** **Captions ▾ → Auto captions** listens to the project's sound and puts
  what's said on a new Captions track, one text clip per phrase, timed to the speech. It runs on the
  PC with [whisper.cpp](https://github.com/ggml-org/whisper.cpp) and OpenAI's Whisper *base* model
  (both MIT): nothing is uploaded. The first time it asks, then downloads about 150 MB into
  EditForge's folder. The language is detected. **Import subtitles** reads an .srt or .vtt file onto
  its own track. Captions are ordinary text clips: select one to fix a word, and **Use this style for
  the whole track** restyles them all. Export can also save them as an .srt next to the video.
  *Not yet tried with real speech:* the build machine can't download the model, so the tests use a
  stand-in for whisper-cli that checks it gets a 16 kHz mono WAV of the mix and answers like it.
- **Timeline on the phone:** CapCut's mobile timeline with the playhead fixed in the middle; tap to
  select, drag a selected clip to move it, drag its ends to trim.
- **Media bin (Windows):** the left panel holds everything imported into the project, with a
  thumbnail, length and a dot when it's used. **Import** adds files without touching the timeline;
  drag a tile onto the timeline (a ghost shows where it lands) or press its **+** to add it at the
  playhead. Video and pictures dropped on the main track go in at the nearest cut and push the rest
  along, so the main track stays without gaps; dropped elsewhere they become a layer.
- **Keyboard (Windows):** Space play/pause, K/L pause/play, ←/→ one frame (Shift: one second), ↑/↓
  previous/next cut, Home/End, Ctrl+B or S split, Q/W cut before/after the playhead and close the
  gap, Del delete, Shift+Del ripple delete, Ctrl+D duplicate, Ctrl+Z/Ctrl+Y undo/redo, Ctrl+=/Ctrl+-
  zoom, Shift+Z fit, Esc deselect. Buttons show their shortcut when the mouse rests on them, and the
  list is in the inspector when nothing is selected.
- **Project panel:** with nothing selected the inspector shows the project's name, shape and frame
  rate (all editable) and the shortcuts.
- **Edits:** split at playhead, trim, move, duplicate, delete, ripple delete, speed (0.5×–3×, source
  range kept), volume, text clips, add media. **Undo/redo** for everything.
- **Live sync:** the PC runs a sync server; phones on the same Wi-Fi find it automatically (UDP
  beacon) and connect with a 6-digit pairing code. Edits stream both ways as they are made, the PC
  relays between several phones, and a device that was offline catches up when it reconnects.
  Edits made on both sides at the same time merge: different fields both survive, and on the same
  field the later edit wins, identically on every device.
- **Import:** Android photo picker / Windows file dialog. Duration and size are read from the file.
  The phone copies each pick into EditForge's own media folder, so it can be sent to the PC.
- **Media transfer:** files are identified by their SHA-256. When a project uses a file a device
  doesn't have, it is requested from whoever has it and streamed in 256 KB chunks. Downloads resume
  after a dropped connection and are checked against the hash before use. The PC relays files between
  phones and keeps a copy of everything, and the same file imported twice is stored once.
- **Preview:** Windows renders the real frame under the playhead and plays with sound (FFmpeg). On
  Android, Media3's `CompositionPlayer` plays the same project. Both follow one shared set of layer
  rules (`RenderPlan`), so the two apps show the same thing.
- **Chroma key (green/blue screen):** on any clip, usually one on an overlay track (**+ Overlay**
  adds media at the playhead). Choose Green, Blue, or **Pick colour** and tap the background in the
  preview. Adjust Strength, Edge softness and colour spill. Windows uses FFmpeg's `chromakey` +
  `despill`. Android runs a shader written to the same formulas.
- **Camera tracking:** select a video clip, **Select subject**, drag a box around the person or thing,
  **Track**. The frame then follows the subject and keeps it centred, filling the canvas, which also
  turns landscape footage into vertical video. Zoom and "Keep subject size" can be changed afterwards
  without tracking again. The tracker is shared code, so both apps get the same path. It reads frames
  from the playhead forwards and backwards and smooths the camera so it doesn't jitter. It is
  template matching, not AI, so it can lose fast-turning subjects or anything that leaves the frame.
- **Position, scale, rotation, opacity:** every overlay, picture and text clip can be moved, scaled,
  rotated and made see-through (Position section of the inspector).
- **Keyframes:** **◆ Add keyframe** at the playhead, move the playhead, change position, scale,
  rotation or opacity, and the clip animates between them (a second keyframe is added for you, as in
  CapCut). **‹ Prev / Next ›** jump between keyframes, **Remove keyframe** deletes one, and motion is
  **eased in and out** (After Effects' easy ease) or **linear**. Diamonds on the clip show where they
  are. Keyframes move with the clip; split and trim keep them on the same frames of footage. Pinned
  and followed layers animate within their surface. Windows samples the motion every frame into the
  FFmpeg graph (animated opacity is fed per frame to `colorchannelmixer` through `sendcmd`); Android
  computes it per frame in the GL pipeline.
- **Text styles:** 12 one-tap looks (Classic, Bold, Caption, Label, Light label, Ember, Neon, Headline,
  Elegant, Script, Comic, Marker), then change the font, size, colour, outline (width, colour,
  opacity), background box, shadow and alignment. Seven bundled fonts: Outfit, Anton, Bebas Neue,
  Playfair Display, Pacifico, Bangers (SIL OFL 1.1) and Permanent Marker (Apache 2.0); licences ship in
  `licenses/` (Windows) and `assets/licenses` (Android). Multi-line text keeps its alignment.
- **Animations** (text, overlays, pictures): **In** (fade, pop, slide up, slide from the left, zoom out,
  spin), **Out** (fade, shrink, slide down, slide right, zoom in), each with its own length, and **Loop**
  (pulse, wiggle, float, shake) for the whole clip. They stack on top of keyframes, so you can keyframe
  the path and still pop in at the start.
- **Inspector tabs** (as CapCut's bottom bar): **Text · Edit · Filters · Adjust · Effects · Animation**.
  The tab you're on stays open when you select another clip.
- **Filters:** 12 one-tap colour looks (Vivid, Warm, Cool, B&W, Noir, Vintage, Film, Cinematic, Pastel,
  Moody, Golden, Faded), each chip previewing how it treats sky, skin, leaves and shadow, with a
  **Strength** slider and **Apply look to all clips on this track**.
- **Adjust:** brightness, contrast, saturation, exposure, temperature, tint, highlights, shadows,
  fade, vignette and sharpen.
- **Effects:** mirror, pixelate, blur, RGB split and film grain, each with an amount. Effects keep
  transparency, so they work on keyed green-screen layers.
- **Moving effects and the Effects track (Windows and phone):** the six most-used moving effects in short-form
  editors: **Shake** (handheld camera shake), **Zoom pulse** (a punch-in about every ¾ s),
  **Flash** (a white flash every second), **Glitch** (bursts of jitter and colour tearing), **VHS**
  (soft, washed-out tape with colour bleed, scanlines and noise) and **Old film** (sepia, flicker,
  heavy grain), each with an amount. Use them on one clip from the inspector's **Effects** tab, or
  from the media bin's **Effects** tab: a click puts the effect on an **Effects track** at the
  playhead for 3 s, and it changes everything beneath it (footage, overlays, pictures; not text or
  captions, which stay readable). Drag or trim it like any clip; an Effects-track clip can also
  carry filters and colour adjustments, like CapCut's adjustment layer. Effects run on the clip's own
  clock, so a shake or pulse looks the same wherever the clip sits. **+ Effect ▾** in the tool row
  does the same as the bin's tab (on the phone it's the only way in). The numbers behind every effect
  live in one place (`core/…/Motion.kt`): Windows turns them into FFmpeg filters, the phone into small
  GL shaders. The shaders were checked by rendering them in WebGL and comparing with FFmpeg's output
  for the same frame: within 0.3–2.3 levels (of 255) on average for shake, flash, old film, glitch,
  VHS, and the same grain spread. Zoom pulse differs by about 4 levels because FFmpeg's `zoompan`
  snaps its window to whole pixels, so on Windows it steps slightly where the phone zooms smoothly.
- **More effects, in the style of a paid tier (0.11, Windows and phone):** ten more, picked from what's
  most used in short-form editing. Still: **Glow** (bright parts bloom into a soft glow), **Fisheye**
  (lens bulge), **Split screen** (2×2, 3×3 or 4×4), **Edge glow** (outlines light up in neon),
  **Negative** and **Cinematic bars** (drawn last, so they stay put under shakes). Moving: **Strobe**
  (blinks dark six times a second), **Swing** (the camera rocks side to side, zoomed so no corner
  shows), **Rainbow** (a spectrum sweeps across) and **Light leak** (warm light drifts across, already
  coming in when the effect starts). These are EditForge's own versions of common effect types, not
  copies of any app's presets. Their numbers live in `core/…/FxMath.kt`. In the WebGL check the
  phone's shaders land within 0.3–1.5 levels of FFmpeg on average for all but fisheye (2.6, a half-pixel
  difference in where `lenscorrection` samples).
- **Overlays and echo (0.12, Windows and phone):** **Snow**, **Sparkles** (twinkling stars), **Hearts**
  (floating up), **Fireworks** (a burst every second) and **Lightning** (a strike every 1.5 s with a
  sky flash) are drawn *over* the picture, so they live on the Effects track (add them from the media
  bin's Effects tab or **+ Effect ▾**) and cover the whole canvas, under text. Where every particle is
  at each moment is one function in shared code (`core/…/Overlays.kt`): Windows draws its frames and
  streams them into FFmpeg, the phone draws the same shapes in a shader on a transparent layer; in
  the WebGL check the two match pixel for pixel. **Echo** mixes each frame with the five before it,
  older ones fainter (FFmpeg `tmix` on Windows; on the phone the earlier frames are kept on the GPU),
  so movement leaves trails. A Windows preview still with an echo renders the five frames before it
  first, so the trail shows while scrubbing too.
- **Person effects (0.13, Windows and phone):** **Remove background** (only the person stays, so lower
  tracks show through), **Blur background**, **Outline** (a white stroke around the person) and
  **Clones** (a copy either side), under *Person* in a clip's Effects tab. The person is found on the
  device itself, no upload: MediaPipe's selfie segmentation network (Apache 2.0, bundled, 221 KB) run by
  a small pure-Kotlin interpreter in shared code (`core/…/person/Segmenter.kt`, about 50 ms a frame on
  a PC), 12 times a second of footage, the first time a person effect is used on a clip (the Effects
  tab shows the progress; an export waits for it). The masks are kept per file, so it happens once.
  Each device works them out from the same footage with the same code, so nothing extra syncs. The
  stroke, the clones' cut-out and the matte are drawn in Kotlin too (`PersonFx`); Windows feeds them to
  FFmpeg (`alphamerge`, `overlay`, `gblur`), the phone uploads them as a texture for one shader, and
  the WebGL check matches the two within a level. The interpreter matches a numpy reference
  (`tools/segmodel/ref.py`) exactly on a test photo. Edges are as good as the network: soft hair,
  and busy backgrounds (a flag, say) can leak in.
- **How both apps get the same colours:** the filter and colour sliders are one function in shared
  code that becomes a 33×33×33 colour lookup table; Windows gives it to FFmpeg's `lut3d`, Android to
  Media3's `SingleColorLut`. The Windows tests check rendered pixels against that function. Spatial
  effects use the same sizes (fractions of the frame) and formulas on both: FFmpeg `pixelize`, `gblur`,
  `convolution`, `rgbashift`, a cos⁴ vignette mask and `noise` on Windows; small GL shaders on Android.
  A blurred background fill takes the clip's colour grade, so it matches the picture.
- **Surface tracking (like a corner-pin track in After Effects or Mocha):** select the footage,
  **Track a surface**, drag a rectangle over a flat thing (screen, sign, wall, table), drag its corners
  onto the thing's corners, **Track**. EditForge follows that surface through the whole clip,
  including perspective changes. Features inside the surface are followed with Lucas–Kanade optical
  flow and a RANSAC homography, and every frame is re-matched against the frame you drew on, so it
  does not slowly drift away (measured: under 3 px at the tracker's 320 px working size on test
  footage, where frame-to-frame chaining alone drifted 195 px in 4 s). A clip can hold several
  surfaces, shown in teal on the preview.
- **Parenting (Attach to surface):** any overlay or text clip can be attached to a tracked surface.
  **Pin to surface** corner-pins it onto the surface (screen replacement, a keyed green-screen clip
  stuck to a wall, a logo on a moving sign), and the Position sliders then move it within the surface.
  **Follow motion** keeps the layer's own shape and moves, scales and turns it with the surface, which
  is what you want for labels and callouts. Windows warps each frame with Skia inside
  EditForge (FFmpeg's own warp filter is GPL-only, and EditForge ships LGPL FFmpeg); Android uses
  a Media3 matrix per frame. Text is a real layer on both, so it can be pinned too.
- **FFmpeg on Windows:** the installer from CI bundles an LGPL build (installers before 0.9.1 left it
  out by mistake, so their viewer stayed blank). If EditForge can't find it (a hand-built
  copy, or a stale PATH), the viewer says so and **Get FFmpeg** downloads the LGPL Windows build
  (BtbN's, about 100 MB) into `%LOCALAPPDATA%\EditForge\ffmpeg`; preview, Play and Export then switch
  on without a restart. It also looks in the usual places installers use: winget, Chocolatey, Scoop,
  `C:\ffmpeg\bin` and `Program Files\ffmpeg\bin`.
- **Move things in the viewer (Windows):** click a text or overlay in the viewer to select it, drag
  it to move (it snaps to the middle of the frame, with guide lines), drag a corner to resize, drag
  the round handle above it to turn it (snaps to upright and quarter turns). It moves live under the
  mouse: EditForge cuts the layer out of the frame once (the frame without it, plus the layer alone)
  and moves that picture, then saves on release, so a move is one undo step. The Edit tab's
  position, scale, rotation and opacity sliders preview live the same way. Layers pinned to a
  surface or on a camera-tracked clip still move with the sliders only.
- **Scrubbing:** while the playhead is dragged, the viewer shows the nearest keyframe of the video
  (fast, a little behind); the exact frame comes when you let go.
- **Space bar** plays and pauses (except while typing in a text field).
- **When something fails:** a preview, playback or frame error shows as a red line under the viewer instead
  of closing the app. If the Android app does crash, the next start shows the report with a
  **Share report** button, so it can be sent back for fixing.
- **Export:** MP4 (H.264 + AAC) at the project's size and frame rate, with a progress bar and cancel.
  Windows picks a hardware encoder when it can (NVENC, Quick Sync, AMF, Media Foundation) and saves to
  `Videos\EditForge`. Android exports with Media3 `Transformer` to `Movies/EditForge`. Preview and
  export use the same graph, so what plays is what exports. If any file is still on the other device,
  export waits and says so.

### Not yet (be aware)

- **The phone caught up in 0.10, but none of it has run on a phone yet.** Transitions, moving
  effects, the Effects track and sound fades now build into the phone's Media3 preview and export,
  and the shaders match FFmpeg in WebGL, but the build machine has no Android GPU: a real phone is the
  first place they run. Held frames (a transition where a clip has no footage to spare) are read
  with MediaMetadataRetriever when the preview is built, so the first build after adding one can
  take a moment. The viewer handles show on the phone too, but while dragging only the outline moves
  (no live cut-out there). Export choices, freeze frame and captions are still Windows-only.
- **Phone preview of several layers was broken before 0.10.** Media3's preview player takes one
  video input unless told otherwise, and only logs a warning when given more; text, overlays and the
  canvas fill are each their own input, so their preview failed (export, a different Media3 path,
  was fine). 0.10 gave the player the multi-input graph that export uses.
- **The phone preview didn't play on 0.10.0 (reported from a real phone; cause not yet known).**
  0.10.1 keeps the one-input player for projects with a single picture track (what 0.9 previewed
  with) and uses the multi-input one only when there are layers. If the full preview fails, the phone
  falls back to the main track alone, says so in the viewer, and offers a report to share with the
  device, the error chain and what was being played; export is unaffected either way.
- **The Windows viewer is still one FFmpeg run per frame** (about 45 ms to start plus decoding from
  the last keyframe, so 130–270 ms per still). Dragging and sliders are live because they move a
  cut-out, but scrubbing is still limited by this. A decoder that stays open is the next big speed-up.

- **Android has been tried on one real phone, by hand.** A video was edited on 0.9.2 with two audio
  sources mixed and exported, and the export came out right. The build machine still has no emulator:
  automated checks run under Robolectric (`ImportPreviewTest`, which caught the import crash of
  0.9.0, and the crash on closing the editor reported from a Samsung on 0.9.6, fixed in 0.9.7), which
  fakes the decoders. Tracking, chroma key, pinned layers and the newer features remain untried on a
  device.
- **This is planar tracking, not a 3D camera solve.** After Effects' 3D Camera Tracker reconstructs
  the camera and lets you place things anywhere in a 3D scene; EditForge tracks flat surfaces. For
  text and green-screen clips stuck to walls, screens and signs that covers most real uses. Things
  floating in mid-air with parallax do not work.
- Keyframes cover position, scale, rotation and opacity; not yet volume, colour, effects or text
  styles, and there are no custom speed curves (only ease in/out or linear). No manual fixing of a track that slipped
  (re-track from a better frame instead). Surfaces that leave the frame, get covered, or have no
  texture (a plain white wall) will lose the track.
- Text is laid out in a box 90% of the canvas wide, so very long lines are cut at the edges. There is
  no automatic line wrapping yet: press Enter for a new line.
- The bundled fonts cover Latin scripts only; emoji, CJK, Arabic and similar text will show boxes.
  No custom font import yet. Outline, shadow and blur are drawn by FFmpeg on Windows and by Android's
  Canvas/GL on the phone, so they can differ by a pixel or two.
- **Android chroma key, camera tracking, surface tracking, pinned layers, extra tracks and new ratios are untested on a device**, like the rest of the phone's
  preview/export. Tracking on the phone reads frames through MediaMetadataRetriever, which is
  noticeably slower than the PC (estimate: 1–2 minutes for a minute of video).
- Export resolution is fixed at the 1080-class size (no 720p/2K/4K choice yet).
- **No proxies yet:** phones download every file of every project, full size.
- Looks apply to footage and pictures, not to text, and can't be keyframed yet. No custom LUT
  (.cube) import yet. Effects-track clips work on Windows only. Effects can't be keyframed (their
  amount is fixed for the clip).
- On Android the colour table is 8-bit (Windows: floating point), grain is a different random
  pattern, pixelate averages 16 samples per block instead of every pixel, and big blurs use spread-out
  taps, so the phone can differ from the PC by a level or two, or show faint banding on very strong
  blur. Untested on a device, like the rest of Android.
- AI beyond auto captions isn't there yet.
- Sync is LAN-only and **the connection is not encrypted** (the pairing code keeps strangers out, but
  don't use it on untrusted networks). Pinned TLS with QR pairing is next.

## How it fits together

```
core/       plain Kotlin, shared: project model, Editor (edit operations + undo),
            ProjectDoc (replicated op log), SyncHub (live sync), LAN discovery
ui-shared/  Compose UI compiled into BOTH apps: theme, timeline, editor, home
app/        Android app (Compose): photo picker, Wi-Fi discovery, connect card
desktop/    Windows app (Compose Desktop): sync server, pairing code, file import
design/     logo, icons, brand sheet  ·  tools/brand/ regenerates all of them
docs/research/  CapCut feature inventory + how to build each feature on this stack
```

**Sync model.** Every edit is a field change, `set clip:abc.start = 4.2s`, stamped with a hybrid
logical clock. Each device numbers its own changes 1, 2, 3…, so two devices find what the other is
missing by comparing one number per device. Applying the same changes in any order gives the same
project, which is what makes simultaneous editing safe. Tests check this with randomized,
shuffled, duplicated deliveries, and over real sockets between a PC and two phones.

## Build

Needs JDK 21 (and the Android SDK, platform 37, for the APK).

```bash
./gradlew :core:test :desktop:test
```

```bash
./gradlew :desktop:run
```

```bash
./gradlew :app:assembleDebug
```

Android unit tests (Robolectric downloads an Android runtime once; behind a proxy that blocks Maven
Central, point it at a mirror with `-Peditforge.robolectricRepo=<maven url>`):

```bash
./gradlew :app:testDebugUnitTest
```

Windows installer: `./gradlew -Peditforge.desktopOnly=true :desktop:packageExe`.
CI (`.github/workflows/build.yml`) builds and tests on every push and publishes the APK and the
Windows setup .exe to the `latest-build` release.

Brand assets come from one script: `python3 tools/brand/gen_icons.py && node tools/brand/render.js`.

## Roadmap

Grounded in [`docs/research/capcut-features.md`](docs/research/capcut-features.md) (180 CapCut
features, free vs Pro, which need CapCut's servers) and
[`docs/research/implementation-approach.md`](docs/research/implementation-approach.md) (how to build
each on Android + Windows, with library licenses).

| Phase | What | Size |
|---|---|---|
| **0 · Foundations** ✅ | Model, sync, editor UI, brand, shared render plan, bundled LGPL FFmpeg | done |
| **1 · MVP** ◐ | ✅ Real preview, H.264 export, media transfer between devices. Next: on-device Android testing, proxies, waveforms, fades, multi-layer compositing on Android, QR pairing + TLS | 1–2 months left |
| **2 · Creative** ◐ | ✅ Chroma key, ✅ camera tracking, ✅ position/scale/rotate, ✅ surface tracking + attach (pin/follow), ✅ multiple tracks, ✅ canvas ratio, ✅ background fill, ✅ keyframes, ✅ text styles and animations, ✅ filters, adjustments and effects. ✅ transitions (dissolve, dip to black, slide), ✅ export choices, ✅ sound fades, ✅ freeze frame, ✅ effects track and moving effects (shake, zoom pulse, flash, glitch, VHS, old film), ✅ a second set of effects (glow, fisheye, split screen, edge glow, negative, cinematic bars, strobe, swing, rainbow, light leak). ✅ overlays (snow, sparkles, hearts, fireworks, lightning) and echo trails, ✅ person effects (remove / blur background, outline, clones). Next: more transition kinds, LUT import, masks, blend modes, stickers, beat markers, auto-duck, loudness | 2–3 months |
| **3 · AI (on device)** ◐ | ✅ Auto captions on Windows (whisper.cpp), ✅ subtitle import / .srt export. ✅ background removal (on-device person segmentation, both apps). Next: noise reduction, auto reframe, motion tracking; heavy jobs can run on the PC for the phone | 2–3 months |
| **4 · Pro** | Stabilization, HEVC/AV1/HDR, caption translation, text-to-speech, upscaling, object removal, retouch, voice changer | 3+ months |
| **5 · Beyond Wi-Fi** | Sync over the internet (Tailscale first, then a self-hostable relay) | 1–2 months |

### Where EditForge can beat CapCut (from the research)

- **No paywall drift, no AI credits:** features run on your devices.
- **Private by default:** media never leaves your phone/PC; no content licence grab.
- **Real simultaneous editing** across phone and PC, without uploading projects to a cloud.
- **Same features on both platforms**, plus pro edits CapCut lacks (slip/slide, auto-ducking, GIF/AV1 export).

### Known risks

- **Licenses:** FFmpeg must stay an LGPL build (no x264/x265 or GPL filters; the desktop tests fail
  on any GPL-only filter, whatever FFmpeg the test machine has); many popular models
  (some TTS, translation, matting, YOLO) are GPL/AGPL/non-commercial; bundled music needs a
  properly licensed library. Details in the research doc.
- **Preview parity** between Android (Media3/OpenGL) and Windows (Skia) needs golden-frame tests.
- **Phone performance** for 4K multi-layer and large AI models: proxies and PC offload.

## Design

Dark-only, built from the logo: ember gradient `#FFB547 → #F2501D` for primary actions, hot metal
`#FFF6D6 → #FFC24D` for clips, coral `#FE624C` for the playhead, teal `#3DD6C6` for audio and
"live" status, on forge night `#101318`. Type: Outfit (SIL OFL 1.1, license included).
