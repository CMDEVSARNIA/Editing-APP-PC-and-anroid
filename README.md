<p align="center"><img src="design/png/editforge-192.png" width="96" alt="EditForge logo"></p>

# EditForge

A video editor for **Android and Windows** that aims for CapCut-level features (and past them),
with everything running inside the app, and with **live sync**: open the same project on your PC
and your phone, and an edit on either one shows up on the other right away.

Part of the Forge family with ClipForge and CarForge: same dark, ember-and-coral look and the same
Kotlin toolchain.

> **Status: 0.3.** Phase 1 core plus chroma key and camera tracking. Live phone↔PC sync, real video preview, H.264 export and media
> transfer between devices work. Windows is tested end to end against real FFmpeg; the **Android
> preview and export compile but have not yet run on a real phone** (see [Not yet](#not-yet-be-aware)).
> Effects, transitions, captions and AI are later phases. See [Roadmap](#roadmap).

![Brand sheet](design/brand-sheet.png)

| Windows | Android layout |
|---|---|
| ![Windows editor](design/screens/desktop-editor.png) | <img src="design/screens/phone-editor.png" width="300"> |
| ![Green screen over a camera-tracked clip](design/screens/desktop-chroma.png) | <img src="design/screens/phone-tracking.png" width="300"> |

Screenshots are rendered by the real app code in `desktop/src/test` (the phone shot is the shared
UI at phone size, the same composables the APK runs).

## What works now

- **Projects:** new 9:16, 16:9 or 1:1 projects with Main, Text and Audio tracks; saved on the device.
- **Timeline (both apps):** multitrack, CapCut-style fixed center playhead (drag to scrub), tap to
  select, drag a clip to move it (snaps to the playhead and clip edges, can change track), zoom.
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
- **Export:** MP4 (H.264 + AAC) at the project's size and frame rate, with a progress bar and cancel.
  Windows picks a hardware encoder when it can (NVENC, Quick Sync, AMF, Media Foundation) and saves to
  `Videos\EditForge`. Android exports with Media3 `Transformer` to `Movies/EditForge`. Preview and
  export use the same graph, so what plays is what exports. If any file is still on the other device,
  export waits and says so.

### Not yet (be aware)

- **Android preview/export have only been compiled and linted, not run.** This build machine has no
  Android emulator. `CompositionPlayer` is still marked experimental in Media3 1.11, so expect fixes
  after the first run on a phone.
- **Overlays can't be moved or resized yet.** An overlay clip is fitted and centred, so a 16:9
  green-screen clip in a 9:16 project is a band across the middle. Position/scale/rotation
  (keyframable) is the next editing feature.
- **Android chroma key and camera tracking are untested on a device**, like the rest of the phone's
  preview/export. Tracking on the phone reads frames through MediaMetadataRetriever, which is
  noticeably slower than the PC (estimate: 1–2 minutes for a minute of video).
- In the phone preview, text is drawn by the UI; it is burned in on export.
- **No proxies yet:** phones download every file of every project, full size.
- No effects, transitions, filters, captions or AI yet (Phases 2–3).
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
| **2 · Creative** ◐ | ✅ Chroma key, ✅ camera tracking. Next: clip transform (position/scale/rotate) with keyframes, filters, LUTs, color tools, masks, blend modes, transitions, text styles/animations, stickers, beat markers, auto-duck, loudness | 2–3 months |
| **3 · AI (on device)** | Auto captions (whisper.cpp), noise reduction, background removal, auto reframe, motion tracking; heavy jobs can run on the PC for the phone | 2–3 months |
| **4 · Pro** | Stabilization, HEVC/AV1/HDR, caption translation, text-to-speech, upscaling, object removal, retouch, voice changer | 3+ months |
| **5 · Beyond Wi-Fi** | Sync over the internet (Tailscale first, then a self-hostable relay) | 1–2 months |

### Where EditForge can beat CapCut (from the research)

- **No paywall drift, no AI credits:** features run on your devices.
- **Private by default:** media never leaves your phone/PC; no content licence grab.
- **Real simultaneous editing** across phone and PC, without uploading projects to a cloud.
- **Same features on both platforms**, plus pro edits CapCut lacks (slip/slide, auto-ducking, GIF/AV1 export).

### Known risks

- **Licenses:** FFmpeg must stay an LGPL build (no x264/x265 or GPL filters); many popular models
  (some TTS, translation, matting, YOLO) are GPL/AGPL/non-commercial; bundled music needs a
  properly licensed library. Details in the research doc.
- **Preview parity** between Android (Media3/OpenGL) and Windows (Skia) needs golden-frame tests.
- **Phone performance** for 4K multi-layer and large AI models: proxies and PC offload.

## Design

Dark-only, built from the logo: ember gradient `#FFB547 → #F2501D` for primary actions, hot metal
`#FFF6D6 → #FFC24D` for clips, coral `#FE624C` for the playhead, teal `#3DD6C6` for audio and
"live" status, on forge night `#101318`. Type: Outfit (SIL OFL 1.1, license included).
