<p align="center"><img src="design/png/editforge-192.png" width="96" alt="EditForge logo"></p>

# EditForge

A video editor for **Android and Windows** that aims for CapCut-level features (and past them),
with everything running inside the app, and with **live sync**: open the same project on your PC
and your phone, and an edit on either one shows up on the other right away.

Part of the Forge family with ClipForge and CarForge: same dark, ember-and-coral look and the same
Kotlin toolchain.

> **Status: 0.1, the foundation.** The project model, the live phone↔PC sync and the editor UI work
> on both platforms. Real video playback, effects and export are **not built yet**: the preview
> shows what is under the playhead as a placeholder. See [Roadmap](#roadmap).

![Brand sheet](design/brand-sheet.png)

| Windows | Android layout |
|---|---|
| ![Windows editor](design/screens/desktop-editor.png) | <img src="design/screens/phone-editor.png" width="300"> |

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
- **Import:** Android photo picker / Windows file dialog. Duration is read from the file
  (MediaMetadataRetriever on Android, `ffprobe` on Windows when installed).

### Not yet (be aware)

- **Media files don't travel yet.** The project syncs; a clip imported on the phone shows on the PC
  by name and length, but the video file stays on the phone until media transfer lands (Phase 1).
- No video decoding/preview, effects, transitions, captions, AI or export yet.
- Sync is LAN-only and the connection is not encrypted yet (the pairing code keeps strangers out, but
  don't use it on untrusted networks). Pinned TLS with QR pairing is planned in Phase 1.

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
| **0 · Foundations** ✅ partly | Model, sync, editor UI, brand (done). Next: keyframes/effects/masks in the model, a shared render plan, an LGPL FFmpeg build, preview-engine spikes | 3–5 weeks |
| **1 · MVP** | Real preview (Media3 on Android, FFmpeg + Skia on Windows), proxies, waveforms, fades, H.264 export, **media transfer between devices**, QR pairing + TLS | 2–3 months |
| **2 · Creative** | Filters, LUTs, color tools, keyframes, masks, chroma key, blend modes, transitions, text styles/animations, stickers, beat markers, auto-duck, loudness | 2–3 months |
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
