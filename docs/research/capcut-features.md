# CapCut Feature Inventory (late 2026) — Parity Research for EditForge

Research date: 2026-12-07. Scope: CapCut mobile (Android/iOS, incl. iPad notes), CapCut desktop (Windows/macOS), CapCut web/online.

Purpose: a full inventory of what CapCut offers, so EditForge (Kotlin, Android + Windows) can match it with every feature built in, and do better where CapCut is weak.

---

## 0. How to read this document

**Platform columns:** `M` = mobile (Android/iOS), `D` = desktop (Windows/macOS), `W` = web (CapCut Online). `?` = not confirmed for that platform.

**Tier:**
- `Free`: usable on the free plan.
- `Pro`: needs a paid plan. CapCut has had Standard (mobile), Pro, Ultra and Teams plans in 2026.
- `Credits`: billed per use in AI credits (desktop/web), usually on top of Pro.
- `Mixed`: basic version free, advanced version Pro, or some assets Pro.
- `Unconf.`: tier not confirmed.

CapCut moves features between free and paid without notice and varies them by region and app version ([CapCut help: features may become paid](https://www.capcut.com/help/payment-for-additional-features), [help: why is this feature now paid](https://www.capcut.com/help/why-is-this-feature-now-paid)). Treat every tier label as a snapshot.

**Dependency column:**
- `Local`: works on the device.
- `Cloud-AI`: media is sent to CapCut/ByteDance servers for processing.
- `Licensed`: depends on CapCut's licensed or curated content catalogue (music, SFX, stickers, fonts, templates, effect packs) that is downloaded on demand.
- `Cloud-AI?`: likely server-side but not confirmed.

**Confidence:**
- `C`: confirmed on an official capcut.com page (feature page, help center, newsroom).
- `R`: reported by reputable third parties or several consistent secondary sources.
- `U`: unconfirmed. Widely described but not verified in this research pass, so check it in-app before relying on it.

Note on independence: most capcut.com "resource/create/ideas" pages are marketing content. They confirm a feature exists but not how good it is.

---

## 1. Plans, pricing and platforms (context for every table below)

| Item | Details (2026) | Conf. |
|---|---|---|
| Free plan | Core multitrack editor, basic templates, basic effects. Free plan has ~100 AI credits on desktop/web (BIGVU test). The AI toolset, many effects, fonts, transitions and soundtracks are paid. | R |
| Standard plan | Added April 2026, below Pro; about $9.99/mo, mobile app stores only; ~100 GB cloud. Includes basic AI tools (AI effects, noise reduction, loudness). | R |
| Pro plan | $19.99/mo or $179.99/yr (US web; varies by region/store). 1,200 monthly AI credits (raised from 550 in Mar–Apr 2026), ~1 TB cloud, premium assets, works on mobile, desktop and web. | C/R |
| Ultra plan | Added ~June 2026 above Pro, about $79/mo, ~8,645 monthly credits, aimed at heavy generative-AI use. | R |
| Teams plan | Pro-level features for all members, 1,000 GB team storage, brand kit, brand templates, 5/10/custom seats. Price reported from about $24.99/mo. | C |
| Credits | Three types (subscription, activity/promotional, purchased), spent in that order. Reported to work only on desktop and web, not the mobile app. Generative video is billed per second (e.g. "Seedance 2.5 from $0.12/sec" promo). | R |
| iPad app | Help center notes Standard/Pro features were free on CapCut for iPad (US-specific iPad situation). The iPad build has a full multitrack timeline and multi-select media. | C |
| Price differs by platform | CapCut states mobile and desktop prices differ on purpose. | C |

Sources: [CapCut Standard vs Pro](https://capcut.com/resource/capcut-standard-vs-pro), [Teams vs Pro](https://www.capcut.com/help/benefits-of-capcut-teams-and-pro), [iPad free features](https://www.capcut.com/help/why-capcut-ipad-has-free-standard-pro-features), [iPad vs app differences](https://www.capcut.com/help/feature-difference-between-capcut-app-and-ipad), [price differs](https://www.capcut.com/help/different-price-for-capcut-mobile-and-desktop), [BIGVU 2026 restructure](https://bigvu.tv/blog/capcut-free-vs-pro-what-2026s-restructure-actually-gives-you/), [Pixflow 2026 changelog](https://pixflow.net/blog/capcut-2026-update/), [Fluxnote AI free vs paid](https://fluxnote.io/guides/capcut-ai-features-free-vs-paid-2026), [App Store listing](https://apps.apple.com/SA/app/id1500855883)

---

## 2. Timeline and core editing

| # | Feature | M | D | W | Tier | Dependency | What it does for the user | Conf. |
|---|---|---|---|---|---|---|---|---|
| 1 | Multitrack timeline | Y | Y | Y | Free | Local | Stack video, overlay, text, sticker, effect and audio layers. The phone app is simpler; desktop and iPad are the fullest. | C |
| 2 | Main track + magnet (main-track magnet / auto-gap closing) | Y | Y | Y | Free | Local | Main video track snaps clips together so deleting a clip closes the gap (ripple-like). It can be toggled on desktop. | U |
| 3 | Split | Y | Y | Y | Free | Local | Cut a clip at the playhead. Desktop shortcut Ctrl+B; Ctrl+Shift+B splits all tracks. | R |
| 4 | Trim (edge drag) | Y | Y | Y | Free | Local | Shorten clips from either edge. | C |
| 5 | Ripple delete / trim left-right to playhead | Y | Y | ? | Free | Local | Delete or trim and close gaps. Desktop has "delete left/right of playhead" style commands. | U |
| 6 | Slip, slide, three-point, roll edits | N | N | N | — | — | **Missing**: reviewers note there is no slip, slide or three-point editing. | R |
| 7 | Freeze frame | Y | Y | Y | Free | Local | Creates a still from the current frame with adjustable duration. | C |
| 8 | Reverse | Y | Y | Y | Free | Local | Plays the clip backwards; renders a reversed copy. | C |
| 9 | Speed: normal (constant) | Y | Y | Y | Free | Local | Constant speed, roughly 0.1x–100x. | R |
| 10 | Speed curve presets | Y | Y | ? | Free/Mixed | Local | One-tap ramp presets (about 6: montage, hero, bullet-time, jump cut, flash in, flash out). | C |
| 11 | Custom speed curve | Y | Y | ? | Free | Local | Bezier-like editable speed graph with draggable beat points. | C |
| 12 | Smooth slow-mo / optical flow | Y | Y | ? | Mixed | Local (unconf.) | Generates in-between frames for smooth slow motion. Output rate selectable (30/50/60). | C |
| 13 | Keep pitch when changing speed | Y | Y | ? | Free | Local | Toggle to preserve audio pitch. | U |
| 14 | Keyframes: position, scale, rotation, opacity | Y | Y | Y | Free | Local | Animate transforms over time with diamond keyframe buttons. | C |
| 15 | Keyframes: color/adjustments, filter intensity, mask, volume | Y | Y | ? | Free | Local | Official page lists "shape, opacity and color". Volume keyframes are reported. Filter and mask keyframing is described by tutorials. | R |
| 16 | Keyframe easing / graphs | ? | Y | ? | Free | Local | Desktop "Keyframes & Graphs": choose ease curves per keyframe (linear, ease in/out). | R |
| 17 | Masks: linear, mirror, circle, rectangle, heart, star | Y | Y | Y | Free | Local | Shape masks with feather, invert, size, rotation and position. | R |
| 18 | Masks: split, filmstrip, freehand/pen | Y | Y(pen) | ? | Free | Local | Extra shapes; desktop adds a custom drawn mask. Masks cannot morph between shapes. | R |
| 19 | Chroma key | Y | Y | Y | Free | Local | Pick a key colour; adjust intensity and shadow/edge; lives in the "Cutout" panel. | C |
| 20 | Blend modes | Y | Y | ? | Free | Local | Overlay compositing modes (e.g. multiply, screen, overlay, darken, lighten, soft light, hard light, colour burn/dodge, linear burn). The exact list was not confirmed. | U |
| 21 | Crop / rotate / flip / mirror | Y | Y | Y | Free | Local | Free or ratio crop, 90-degree rotation, horizontal and vertical flip. | C |
| 22 | Canvas / aspect ratios | Y | Y | Y | Free | Local | Project ratios 9:16, 16:9, 1:1, 4:3, 3:4, 4:5, 2.35:1, 2:1, 1.85:1, original. | U (list) |
| 23 | Background: blur / colour / image / pattern | Y | Y | Y | Mixed | Local + Licensed (patterns) | Fills letterbox areas behind a clip that doesn't fill the canvas. | R |
| 24 | Stabilization | Y | Y | Y | Free | Local (unconf.) | Removes shake with a level slider (e.g. recommended / most stable / minimum crop). | C |
| 25 | Opacity | Y | Y | Y | Free | Local | Per-clip transparency, keyframable. | C |
| 26 | Picture-in-picture / overlay | Y | Y | Y | Free | Local | Put media on overlay tracks above the main track. | C |
| 27 | Compound clip | ? | Y | ? | Free | Local | Merge selected clips into one nested clip; can be undone (Alt+G / Shift+Alt+G). | R |
| 28 | Markers | ? | Y | ? | Free | Local | Drop markers (M) on the timeline or clips for beats and notes. | R |
| 29 | Snapping | Y | Y | Y | Free | Local | Clips snap to playhead, clip edges and markers. Toggleable on desktop. | U |
| 30 | Linkage / track lock / mute / hide | Y | Y | ? | Free | Local | Lock, mute or hide tracks; link audio to video. | U |
| 31 | Proxy mode | N | Y | N | Free | Local | Low-resolution working copies for smooth playback. | C |
| 32 | Preview quality / render cache | ? | Y | ? | Free | Local | Lower preview resolution to keep playback smooth. | U |
| 33 | Multi-camera clip | N | Y | N | Unconf. | Local | Sync multiple camera angles on one timeline and switch angles. Earlier reviews said multicam was missing, so check the current build. | R (conflicting) |
| 34 | Scene detection / auto split | ? | Y | ? | Free | Local? | Splits footage at detected shot changes. | C |
| 35 | Replace clip | Y | Y | Y | Free | Local | Swap media while keeping edits. | U |
| 36 | Copy/paste attributes | ? | Y | ? | Free | Local | Copy effects or adjustments from one clip to others. | U |
| 37 | Customizable keyboard shortcuts, J/K/L | N | Y | Partial | Free | Local | Full shortcut map; can be customized. | C |
| 38 | Undo/redo history | Y | Y | Y | Free | Local | Standard undo/redo. | C |
| 39 | Project settings: frame rate, resolution, colour space (SDR / HDR HLG/PQ) | Partial | Y | ? | Free | Local | Desktop project settings include a Rec.709 / Rec.2100 HLG / PQ choice. | R |
| 40 | Photo/image editing mode | Y | Partial | Y | Mixed | Local + Cloud-AI | Photo editor with retouch, background removal, collages and layouts. | C |
| 41 | Recording (camera / screen / teleprompter) | Y (camera) | Y (webcam/screen) | Y | Free | Local | In-app capture. Desktop/web have screen/webcam recording. Teleprompter is reported. | U |

Sources: [Speed curve tool page](https://capcut.com/tools/speed-ramp), [Optical flow](https://www.capcut.com/tools/optical-flow), [Keyframe animation](https://www.capcut.com/tools/keyframe-animation), [Keyframes on PC](https://www.capcut.com/resource/how-to-add-keyframes-in-capcut), [CapCut PC page (proxy, shortcuts)](https://www.capcut.com/resource/pc-professional-video-editor), [Desktop AI page (scene detection, keyframes & graphs, shortcuts)](https://www.capcut.com/tools/desktop-ai-power), [Freeze frame](https://www.capcut.com/tools/freeze-frame-video), [Stabilizer](https://www.capcut.com/resource/capcut-stabilizer), [Chroma key](https://www.capcut.com/resource/chroma-key-green-screen), [TourBox compound clip](https://tourboxtech.com/en/news/capcut-what-is-a-compound-clip.html), [Filmora mask comparison](https://filmora.wondershare.com/video-editing/capcut-mask.html), [VideoWizard mask keyframes](https://videowizardtools.com/capcut-mask-keyframes-guide/), [Pixflow (missing slip/slide/3-point)](https://pixflow.net/blog/capcut-2026-update/), [Multicam guide](https://capcut.com/resource/pc-professional-video-editor), [Hollyland HDR](https://www.hollyland.com/blog/topics/capcut-hdr-video-how-to-export-and-create-an-hdr-look)

---

## 3. Audio

| # | Feature | M | D | W | Tier | Dependency | What it does for the user | Conf. |
|---|---|---|---|---|---|---|---|---|
| 42 | Music library | Y | Y | Y | Mixed (premium tracks Pro) | Licensed + online | Curated, licensed music catalogue by mood and genre. Free instrumental tracks; wider library on Pro. Commercial-use rights vary per track. | C |
| 43 | TikTok-linked music / favourites sync | Y | ? | ? | Free | Licensed + online | Use sounds saved from a linked TikTok account. | U |
| 44 | Sound effects library | Y | Y | Y | Mixed | Licensed + online | Categorized SFX (whooshes, UI, ambience, etc.). | C |
| 45 | Extract audio from video / import audio from video file | Y | Y | Y | Free → reportedly Pro on some builds | Local | Pull the audio track out of a clip. A 2026 user report says this became Pro-only. | R |
| 46 | Detach audio from clip | Y | Y | Y | Free | Local | Separate the clip's own audio to its own track. | U |
| 47 | Voiceover recording | Y | Y | Y | Free | Local | Record narration directly onto the timeline. | C |
| 48 | Volume control + volume keyframes | Y | Y | Y | Free | Local | Per-clip gain and automation. | R |
| 49 | Fade in / fade out | Y | Y | Y | Free | Local | Audio fades with duration sliders. | C |
| 50 | Beat detection / auto beat markers | Y | Y | Y | Mixed | Local (unconf.) | Auto-marks music beats so cuts and effects can snap to them. | C |
| 51 | Beat-synced edits (auto velocity / auto beat sync) | Y | Y | ? | Mixed | Cloud-AI? | Auto speed changes or effects that hit the beats. | R |
| 52 | Noise reduction | Y | Y | Y | Pro / Standard | Local on capable PCs; otherwise Cloud-AI | Removes background hiss, wind and hum. | C |
| 53 | Enhance voice | Y | Y | Y | Pro | Cloud-AI? | AI speech clarity enhancer. | C |
| 54 | Vocal isolation / remove vocals | Y | Y | Y | Pro | Cloud-AI | Splits voice from music/noise. Keep vocals only, or keep background only (karaoke). | R |
| 55 | Voice changer / voice filters & characters | Y | Y | Y | Mixed/Pro | Local (filters) / Cloud-AI (AI characters) | Pitch and character voices plus "environment" filters (megaphone, phone, echo). | C |
| 56 | Audio ducking (auto lower music under speech) | ? | ? | ? | Unconf. | — | **Not confirmed**: sources only show manual volume keyframes. | U |
| 57 | Loudness normalization | ? | Y | Y | Standard/Pro | Local | Normalize clips to a target loudness (−23 LUFS stated). | C |
| 58 | Text-to-speech voices | Y | Y | Y | Mixed (premium voices Pro) | Cloud-AI | 200–350+ voices across ~15+ languages (counts vary between CapCut pages). | C |
| 59 | Custom voice / voice clone | Y | Y | Y | Pro/Credits | Cloud-AI | Record 1–2 sentences to build a voice model that reads typed text. | C |
| 60 | AI music / song generation | ? | Y | Y | Pro/Credits | Cloud-AI | Generate background music or songs with vocals and lyrics from a prompt. | C |
| 61 | Speech/voice to song (singing voice) | ? | ? | Y | Credits | Cloud-AI | Turns a spoken voice into a sung track. | C |
| 62 | Remove filler words / pauses | ? | Y | Y | Pro | Cloud-AI | Automatically cuts "um", repeats and silences from speech. | C |
| 63 | Audio speed / pitch | Y | Y | Y | Free | Local | Change audio speed, optionally keeping pitch. | U |
| 64 | Audio export (MP3/WAV/AAC/FLAC) | ? | Y | ? | Free | Local | Export the soundtrack only. | C |
| 65 | Audio waveform display & editing | Y | Y | Y | Free | Local | Visual waveform on the timeline. | C |
| 66 | "Intelligent audio" (AI sound design for generated video) | ? | Y | Coming | Credits | Cloud-AI | Announced at CapCut World LA 2026 for web; details unclear. | R |

Sources: [Loudness normalization](https://www.capcut.com/tools/loudness-normalization), [Text to speech](https://www.capcut.com/tools/text-to-speech), [Custom AI voice](https://www.capcut.com/tools/custom-ai-voice), [AI tools hub](https://www.capcut.com/tools/ai-tools?pageNo=1), [Desktop AI page](https://www.capcut.com/tools/desktop-ai-power), [SlashGear tricks (isolate voice, custom voices)](https://www.slashgear.com/1603789/capcut-video-editing-tricks-guide/), [cursa.app audio guide](https://cursa.app/en/page/audio-enhancements-in-capcut-clean-voice-music-balance-and-sound-effects), [BIGVU (audio extraction report)](https://bigvu.tv/blog/capcut-free-vs-pro-what-2026s-restructure-actually-gives-you/), [CapCut World LA](https://www.capcut.com/newsroom/capcut-world-la)

---

## 4. Text and captions

| # | Feature | M | D | W | Tier | Dependency | What it does for the user | Conf. |
|---|---|---|---|---|---|---|---|---|
| 67 | Add text / text layers | Y | Y | Y | Free | Local | Free-positioned text clips on overlay tracks. | C |
| 68 | Text templates (animated title presets) | Y | Y | Y | Mixed | Licensed | Pre-designed animated titles and lower thirds. | C |
| 69 | Fonts library | Y | Y | Y | Mixed (premium fonts Pro) | Licensed + online | Large downloadable font catalogue plus custom font import (desktop). | C |
| 70 | Text styling | Y | Y | Y | Free | Local | Colour, stroke, shadow, background box, glow, spacing, alignment, bold/italic/underline, opacity. | U (exact list) |
| 71 | Text effects / word art presets | Y | Y | Y | Mixed | Licensed | Preset gradient, 3D and neon styles. | U |
| 72 | Text animations: in / out / loop | Y | Y | Y | Mixed | Licensed | Entry, exit and looping motion presets with duration control. | C |
| 73 | Curved / warped text | Y | Y | ? | Free | Local | Text on a curve. | U |
| 74 | Auto captions (speech-to-text) | Y | Y | Y | Mixed: limited free; full Pro | Cloud-AI (local GPU/NPU possible on desktop per report) | Generates timed subtitles. Stated support is 49 languages (other CapCut pages say 20+). | C |
| 75 | Caption editing (text, timing, split/merge, batch style) | Y | Y | Y | Free | Local | Edit recognized text and timing; apply a style to all captions. | C |
| 76 | Caption templates / dynamic word-highlight captions | Y | Y | Y | Mixed (dynamic often Pro) | Licensed | Animated karaoke-style word highlighting. | C |
| 77 | Speaker-aware captions | ? | Y | ? | Pro | Cloud-AI | Label or style captions per speaker. | R |
| 78 | Bilingual captions | Y | Y | Y | Mixed | Cloud-AI | Original-language captions plus a translated second line. Stated support is 23 languages (desktop page says 15+). | C |
| 79 | Auto-translate captions | Y | Y | Y | Mixed/Pro | Cloud-AI | Machine-translate captions to another language. | C |
| 80 | Import / export SRT | ? | Y | Y | Free | Local | Bring in or export subtitle files. | R |
| 81 | Auto lyrics (lyrics recognition) | Y | N | N | Free | Cloud-AI | Detects sung vocals and generates timed lyric text. Mobile-only; desktop can only edit synced lyric boxes. Region-restricted. | C |
| 82 | Text-to-speech from a text layer | Y | Y | Y | Mixed | Cloud-AI | Turn a text clip into a voiceover track, optionally split into captions. | C |
| 83 | Text tracking (text follows object) | Y | Y | ? | Mixed | Local? | Pin text or stickers to a tracked object. | C |
| 84 | Transcript-based editing (edit video by deleting text) | ? | Y | Y | Pro | Cloud-AI | Delete words in the transcript to cut the video. | U |
| 85 | AI writer / script generation | ? | Y | Y | Credits | Cloud-AI | Generates script options from an idea. | C |

Sources: [Bilingual subtitles help](https://www.capcut.com/help/bilingual-subtitles), [Auto caption app](https://capcut.com/tools/auto-caption-app), [Desktop captions](https://capcut.com/desktop/captions-for-video), [Auto lyrics help](https://www.capcut.com/help/entrance-to-auto-lyrics), [Lyric video guide](https://www.capcut.com/resource/how-to-make-a-lyric-video-in-capcut), [Motion-tracked text](https://www.capcut.com/create/motion-tracking-text-moving-objects-video), [Fluxnote (speaker-aware captions Pro)](https://fluxnote.io/guides/capcut-ai-features-free-vs-paid-2026), [Desktop AI page](https://www.capcut.com/tools/desktop-ai-power)

---

## 5. Visual effects, filters, colour

| # | Feature | M | D | W | Tier | Dependency | What it does for the user | Conf. |
|---|---|---|---|---|---|---|---|---|
| 86 | Filters (preset looks) | Y | Y | Y | Mixed | Licensed + online | Categorized colour looks with intensity slider. | C |
| 87 | LUT import (.cube) | N? | Y | ? | Free | Local | Apply custom LUTs on desktop. | C (desktop) |
| 88 | Basic adjustments | Y | Y | Y | Free | Local | Brightness, contrast, saturation, exposure, temperature, tint, highlights, shadows, whites, blacks, sharpen, clarity, fade, vignette, grain. | R |
| 89 | HSL | Y | Y | ? | Free/Pro | Local | Per-hue hue, saturation and lightness. | C |
| 90 | Curves (RGB + luma) | ? | Y | ? | Free/Pro | Local | Tone curves per channel. | C |
| 91 | Colour wheels (shadows/mid/highlights) | ? | Y | ? | Free/Pro | Local | Lift/gamma/gain style wheels. | C |
| 92 | Skin-tone protection | ? | Y | ? | Unconf. | Local | Keeps skin natural while grading. | R |
| 93 | Auto adjust / AI colour correction | Y | Y | Y | Pro | Cloud-AI? | One-click balance. Reported as a paid colour tool. | R |
| 94 | Colour match | Y | Y | ? | Pro | Cloud-AI? | Matches a clip's colour to a reference image or clip. | C |
| 95 | Adjustment layer | ? | Y | ? | Free | Local | Apply adjustments to everything beneath the layer. | U |
| 96 | Video effects (scene effects) | Y | Y | Y | Mixed | Licensed + online | Large catalogue: glitch, blur, retro/VHS, light leaks, lens flares, shake, zoom, 3D, party, frames, etc. "Thousands" claimed; no official count. | C |
| 97 | Body effects | Y | Y | ? | Mixed | Licensed + Cloud-AI? | Person-aware effects (outline, glow, clones, body particles) that follow a detected body. | U |
| 98 | Face effects / AR face stickers | Y | Y | ? | Mixed | Licensed | Effects bound to facial landmarks. | U |
| 99 | Style / AI style effects (cartoon, anime, painting) | Y | Y | Y | Pro/Credits | Cloud-AI | Restyles footage. Applying a style may upload the video to ByteDance servers. | R |
| 100 | Transitions | Y | Y | Y | Mixed | Licensed + online | Categories: basic (dissolve, fade, black/white), camera/zoom, slide/wipe, glitch, blur, light, 3D, mask/shape, overlay, MG/graphic, social. Only one transition per cut; can't apply to all at once (reported). | C/R |
| 101 | Stickers (static + animated, GIF search) | Y | Y | Y | Mixed | Licensed + online | Large sticker library plus image/GIF import. | C |
| 102 | AI sticker generator | ? | ? | Y | Credits | Cloud-AI | Generate stickers from a prompt. | C |
| 103 | Clip animations (in / out / combo) | Y | Y | Y | Mixed | Licensed | Preset motion for clips (zoom, spin, slide, bounce). | C |
| 104 | Motion / camera movement effects | Y | Y | Y | Mixed | Local | Simulated camera moves (zoom, shake). Also "AI movement" on web. | C |
| 105 | Light / glow / lens flare overlays | Y | Y | Y | Mixed | Licensed | Overlay elements for compositing. | C |
| 106 | Cutout presets (shape, frame overlays) | Y | Y | Y | Mixed | Licensed | Frames and borders. | U |
| 107 | Vignette / grain / film looks | Y | Y | Y | Free | Local | Part of adjustments or effects. | U |

Sources: [Effects & filters](https://www.capcut.com/tools/video-effect-and-filter), [Transitions](https://capcut.com/tools/free-video-transitions), [Colour grading](https://www.capcut.com/tools/color-grading), [Colour match](https://www.capcut.com/tools/match-color-with-ai), [Colour grading guide](https://capcut.com/resource/capcut-color-grading), [Desktop AI page (LUTs, colour wheels, skin-tone protection)](https://www.capcut.com/tools/desktop-ai-power), [SlashGear (styles)](https://www.slashgear.com/1603789/capcut-video-editing-tricks-guide/), [Pixflow (paid colour tools)](https://pixflow.net/blog/capcut-2026-update/)

---

## 6. AI features

| # | Feature | M | D | W | Tier | Dependency | What it does for the user | Conf. |
|---|---|---|---|---|---|---|---|---|
| 108 | AutoCut / auto highlight edit | Y | Y | N | Mixed | Cloud-AI + Licensed templates | Pick clips (plus optional text instructions); AI selects highlights and assembles a music-synced montage. Not on web. | C/R |
| 109 | Background removal (auto cutout) | Y | Y | Y | Mixed (basic free; advanced Pro) | Local on capable PC/NPU; else Cloud-AI | Removes a person's background from video. A custom brush cutout refines it. | C |
| 110 | Custom/brush cutout | Y | Y | ? | Mixed | Local | Paint to keep or remove areas of the cutout. | C |
| 111 | Auto reframe | ? | Y | Y | Pro | Cloud-AI? | Re-crops to 9:16/1:1/16:9 while following the subject. | C |
| 112 | Camera tracking | Y | Y | ? | Pro | Local? | Keeps a face, body or hand centred by auto-keyframing position and scale. | R |
| 113 | Motion tracking (effects/text follow) | Y | Y | ? | Mixed | Local? | Tracks an object box and attaches text, stickers or blur. | C |
| 114 | Video enhancer / quality enhance | Y | Y | Y | Pro/Credits | Cloud-AI | Improves clarity, denoises and sharpens. | C |
| 115 | Video upscaler | ? | ? | ? | Unconf. | Cloud-AI | Image upscaler is confirmed; **video** upscaling not confirmed. | U |
| 116 | Frame interpolation (AI) | Y | Y | ? | Mixed | Unconf. | AI in-between frames for slow motion or higher fps. | C |
| 117 | Retouch / beauty (face, skin, teeth, makeup, body reshape) | Y | Y | Y (photo) | Mixed (many Pro) | Local (face mesh) + Licensed makeup | Face-mapped smoothing, whitening, slimming, makeup presets, body reshape. | C |
| 118 | Relight (AI lighting) | ? | Y | ? | Pro | Cloud-AI? | Re-lights underexposed faces/footage with virtual light. Reported only. | R |
| 119 | AI colour correction / colour match | Y | Y | Y | Pro | Cloud-AI? | See #93–94. | C |
| 120 | Remove filler words | ? | Y | Y | Pro | Cloud-AI | See #62. | C |
| 121 | Smart search (find clips by objects, speech, people, settings) | N | Y | ? | Unconf. | Cloud-AI? | Semantic search over the media bin. | C |
| 122 | Long video to shorts | ? | Y | Y | Pro/Credits | Cloud-AI | Analyses a long video (>1 min, reportedly up to 3 h / 10 GB) and outputs several captioned shorts. | C |
| 123 | Smart highlights / standout moment detection | Y | Y | ? | Mixed | Cloud-AI | Auto-generates highlight reels from clips. | C (app listing) |
| 124 | Script to video / Instant AI video | ? | Y | Y | Credits | Cloud-AI + Licensed stock | Paste a script or idea; get video with stock or generated visuals, captions, TTS and music. | C |
| 125 | AI avatars / AI presenter / AI characters | Y | Y | Y | Pro/Credits (custom avatar from own footage reported at ~$29/mo each) | Cloud-AI | A stock or custom digital presenter lip-syncs a script. | C/R |
| 126 | Text-to-video and image-to-video generation | Y | Y | Y | Credits (Pro/Ultra) | Cloud-AI (third-party/ByteDance models) | Generative clips. 2026 models include ByteDance Seedance 2.0/2.5 (up to ~30 s, up to 50 references), and selectable third-party models (Sora 2, Veo 3/3.1, Kling 3.0, PixVerse reported). | C/R |
| 127 | AI Extend (extend a clip) | ? | Y | Coming | Credits | Cloud-AI | Generates extra frames past a clip's end to fix awkward cuts or add room. | C |
| 128 | AI Edit / interactive (generative) edit | Y? | Y | Coming | Credits | Cloud-AI | Select a region in the preview and change it by prompt (colour, object) without re-editing the sequence. | C |
| 129 | EditPilot (conversational timeline editing) | N | Y | N | Pro/Credits (unconf.) | Cloud-AI | Natural-language commands carry out real timeline edits (trim, filler removal, captions, voice enhance, highlight cut). Desktop only. | C |
| 130 | Agentic creation (goal → first draft) | Pilot | Pilot | Pilot | Unconf. | Cloud-AI | Announced Oct 2026, rolling out "in coming months". | C |
| 131 | AI Lab (mobile chat-to-vlog) | Y | N | N | Unconf. | Cloud-AI | Conversational space turning photos and clips into vlogs or recaps, then opened in the editor. | C |
| 132 | Video Studio / Director mode | N | Y | Y | Credits | Cloud-AI | Generation workspace with character, scene and prop management for continuity. | R |
| 133 | AI image generation | Y | Y | Y | Credits | Cloud-AI | Text-to-image (Seedream 5.x, GPT Image 2 listed). | C |
| 134 | AI image editing: inpainting, text remover, people remover, face cutout, upscaler | ? | ? | Y | Mixed/Credits | Cloud-AI | Image-side object removal and fill. | C |
| 135 | Object removal in **video** | ? | ? | ? | Unconf. | Cloud-AI | Not confirmed for video (only image). | U |
| 136 | AI video translator + dubbing | Y | Y | Y | Credits (region-limited) | Cloud-AI | Translates speech, dubs in a cloned/preserved voice. Languages: ~6 in-app per SlashGear (EN, ZH, JA, ES, ID, PT); marketing claims 20–28+. | C/R |
| 137 | Lip-sync (for dubbing and avatars) | Y | Y | Y | Credits | Cloud-AI | Re-times mouth movements to new audio; optional toggle before translating. | C |
| 138 | Voice clone | Y | Y | Y | Pro/Credits | Cloud-AI | See #59. | C |
| 139 | AI music / song maker | ? | Y | Y | Credits | Cloud-AI | See #60. | C |
| 140 | Auto captions | Y | Y | Y | Mixed | Cloud-AI | See #74. | C |
| 141 | AI fashion model / outfit changer | ? | ? | Y | Credits | Cloud-AI | Places garments from product photos onto models (commerce). | C |
| 142 | AI template generator / personalized templates | Y | ? | Y | Unconf. | Cloud-AI | Builds templates adapted to user content and style. | C |
| 143 | Skills (save and share reusable AI workflows/styles) + Skill Market | ? | ? | Y | Free to browse; generations via credits | Cloud | Package a style or workflow and share or remix it. | C |
| 144 | Design Studio 2.0 (infinite canvas AI design agent, "pencil prompting") | N | N | Y | Free (20 free generations/day reported) | Cloud-AI | Poster, thumbnail and logo design workspace. | R |
| 145 | CapCut for ChatGPT / Codex plugin | — | — | — | Unconf. | Cloud | Build editable drafts from a ChatGPT conversation. | C |
| 146 | AI transparency checker (pilot) | N | N | Y | Free | Cloud | Upload a file to check if CapCut-family AI tools were used. | C |
| 147 | AI content labelling (C2PA + invisible watermark + visible AI label) | Y | Y | Y | Automatic | Cloud | Generated content is labelled (EU AI Act Art. 50 from Aug 2026). | R |
| 148 | On-device AI on Copilot+/GPU (captions trimming, BG removal, STT) | N | Y | N | — | Local | Some AI can run locally on GPU/NPU; most AI is server-side. | R |

Sources: [Desktop AI page](https://www.capcut.com/tools/desktop-ai-power), [AI tools hub](https://www.capcut.com/tools/ai-tools?pageNo=1), [CapCut World LA newsroom](https://www.capcut.com/newsroom/capcut-world-la), [Seedance 2.5 on PC](https://www.capcut.com/resource/seedance-2-5-is-now-on-capcut-pc), [Seedance 2.5 / Seedream 5.0 Pro newsroom](https://www.capcut.com/newsroom/giving-creators-more-control-with-dreamina-seedance-2-5-and-dola-seedream-5-0-pro), [Seedance 2.0 newsroom](https://www.capcut.com/newsroom/dreamina-seedance-2), [EditPilot](https://www.capcut.com/tools/edit-pilot), [EditPilot guide](https://www.capcut.com/resource/how-to-use-editpilot-in-capcut-pc), [AI video translator](https://www.capcut.com/tools/ai-video-translator), [AI dubbing](https://www.capcut.com/tools/ai-dubbing), [Motion tracking](https://capcut.com/tools/motion-tracking), [AI video generator guide](https://www.capcut.com/resource/ai-video-generator-guide), [Long video to shorts](https://www.capcut.com/resource/turn-long-video-to-short-video-with-ai), [SlashGear](https://www.slashgear.com/1603789/capcut-video-editing-tricks-guide/), [passionfru.it (relight)](https://passionfru.it/?p=104982), [AlternativeTo: Design Studio 2.0](https://alternativeto.net/news/2026/5/capcut-unveils-design-studio-2-0-with-infinite-canvas-ai-design-agent-and-pencil-prompting/), [Pixflow (on-device AI, labelling, models)](https://pixflow.net/blog/capcut-2026-update/)

---

## 7. Templates and assets

| # | Feature | M | D | W | Tier | Dependency | What it does for the user | Conf. |
|---|---|---|---|---|---|---|---|---|
| 149 | Template library (one-tap "replace your clips") | Y (largest) | Y (smaller) | Y (limited, different) | Mixed (premium templates Pro) | Licensed + online | Pre-built edits with replaceable media slots; trending, social-driven. | C |
| 150 | Template search | Y | **N** on desktop (help center, Jan 2026) | Y | Free | Online | Browse and search templates. | C |
| 151 | Template creation and publishing (creator program) | Y | Y? | Y | Free (requires approval) | Online | Approved creators publish templates; US program tiers by account level; earnings by performance. | C |
| 152 | Paid templates | Y | ? | ? | Pro | Licensed | Creator templates can be converted to paid. | C |
| 153 | Project sharing as a file (send project) | Y | ? | ? | Free | Local/online | Share a reusable project/template file with another user. | R |
| 154 | Photo/collage templates | Y | ? | Y | Mixed | Licensed | Templates for photos, covers, thumbnails and collages. | C |
| 155 | Stock media (video/images) | Y | Y | Y | Mixed | Licensed | Royalty-free stock footage and images in the media panel. | C |
| 156 | Brand kit (logos, colours, fonts) | ? | Partial (use) | Y (manage) | Teams/Pro | Cloud | Central brand assets; only admins edit (from Mar 2026). | C |
| 157 | Team / brand templates | Y (view/use) | Y (use) | Y (manage) | Teams | Cloud | Shared templates for consistent brand output. | C |
| 158 | Favourites / "my assets" | Y | Y | Y | Free | Cloud | Save effects, stickers and music to favourites synced to the account. | U |
| 159 | Custom asset import (fonts, LUTs, overlays) | Partial | Y | Y | Free | Local | Bring your own assets. | R |

Sources: [Template creator program (US)](https://capcut.com/partners/template-creator-us), [How to post a template](https://www.capcut.com/help/how-do-i-post-a-template), [Paid templates](https://www.capcut.com/help/paid-template), [Use and export templates](https://www.capcut.com/help/use-and-export-templates-in-capcut), [UI change help (no desktop template search)](https://www.capcut.com/help/capcut-ui-update-changes), [Team collaboration changes](https://www.capcut.com/help/team-collaboration-feature), [JackRighteous platform comparison](https://jackrighteous.com/blogs/mont-real/capcut-desktop-mobile-web-2026)

---

## 8. Export and sharing

| # | Feature | M | D | W | Tier | Dependency | What it does for the user | Conf. |
|---|---|---|---|---|---|---|---|---|
| 160 | Resolution 480p/720p/1080p | Y | Y | Y | Free (1080p/60 free per BIGVU test; some reports claim 1080p/60 paywalled on some builds) | Local (web renders in cloud) | Standard exports. | C/R |
| 161 | 2K (1440p) / 4K (2160p) | Y (device-dependent; many mid-range Android phones capped at 1080p/2K) | Y | Y (Pro for unrestricted 4K) | Pro per App Store/FAQ; device-dependent | Local | High-res export; 4K hidden if all sources ≤1080p. | C |
| 162 | 8K | ? | ? | ? | Unconf. | — | A CapCut marketing page claims "up to 8K", but no help page confirms it. | U |
| 163 | Frame rates | Y | Y | Y | Mixed | Local | 24/25/30/50/60 fps; maximum 60 fps confirmed. Higher fps can reduce available resolution on mobile. **No 120 fps export confirmed.** | C (60) / U (list) |
| 164 | Bitrate (Lower/Recommended/Higher/Custom Kbps) | Partial | Y | Y (free may be limited at 4K) | Mixed | Local | Controls quality vs size. | C |
| 165 | Codecs: H.264, HEVC (H.265) | Y (HEVC on capable devices) | Y | ? | Free | Local | HEVC needed for HDR. AV1 / ProRes **not confirmed**. | R |
| 166 | Container: MP4 / MOV | Y | Y | Y | Free | Local | Video formats. | R |
| 167 | HDR export (Rec.2100 HLG / PQ, HEVC) | Y (toggle on compatible devices + HDR footage) | Y | ? | Unconf. | Local | Keeps HDR; can't create HDR from SDR. May not be available to all users. | R |
| 168 | Smart HDR (mobile) | Y | N | N | Unconf. | Local | Device-level HDR toggle. | R |
| 169 | GIF export | ? | Conflicting | ? | Unconf. | Local | Sources conflict on whether desktop exports GIF. | U |
| 170 | Audio-only export | ? | Y | ? | Free | Local | MP3/WAV/AAC/FLAC. | C |
| 171 | Still frame / cover export | Y | Y | Y | Free | Local | Export a frame or set a cover thumbnail. | U |
| 172 | Direct share / publish to TikTok, YouTube (Shorts), Instagram Reels, Facebook, WhatsApp | Y | Y | Y | Free | Online (OAuth) | Post directly; web has free scheduling for TikTok, YT Shorts, FB Page, IG Reels. | C/R |
| 173 | Watermark / ending clip | Y | Y | Y | — | — | Default CapCut outro clip at project end (deletable; settings toggle reported). Premium assets in a free project block export or watermark it. Template videos can carry watermarks. | C |
| 174 | Export captions (SRT/TXT) | ? | Y | Y | Free | Local | Export subtitle files. | R |
| 175 | Export settings memory / presets per platform | ? | Y | ? | Free | Local | Remember last export settings. | U |
| 176 | Web cloud rendering | N | N | Y | Mixed | Cloud | Web exports render server-side. | C |

Sources: [Export 2K/4K help](https://www.capcut.com/help/export-videos-in-capcut), [No 2K/4K option help](https://www.capcut.com/help/no-2k-or-4k-option-for-export), [Watermark-free export help](https://www.capcut.com/help/how-to-export-video-without-watermark), [Template watermark help](https://www.capcut.com/help/remove-watermark-when-exporting-video), [Hollyland HDR guide](https://www.hollyland.com/blog/topics/capcut-hdr-video-how-to-export-and-create-an-hdr-look), [CapCut codec article](https://www.capcut.com/create/video-codec-for-editing-h264-vs-h265), [Audio export guide](https://www.capcut.com/resource/how-to-convert-video-file-to-audio), [App Store listing (4K/60 no watermark for subscribers)](https://apps.apple.com/SA/app/id1500855883), [BIGVU (publishing/scheduling)](https://bigvu.tv/blog/capcut-free-vs-pro-what-2026s-restructure-actually-gives-you/), [Standard vs Pro (8K claim)](https://capcut.com/resource/capcut-standard-vs-pro)

---

## 9. Collaboration, cloud and cross-device sync

| # | Feature | M | D | W | Tier | Dependency | What it does for the user | Conf. |
|---|---|---|---|---|---|---|---|---|
| 177 | Cloud space ("Spaces") for projects/media | Y | Y | Y | Paid. Free storage ended 5 Aug 2024; free quota for new spaces is 0 GB (Mar 2026). Pro ~1 TB; Standard ~100 GB. | Cloud | Store projects and media on CapCut servers. | C |
| 178 | Cross-device project sync (phone ↔ PC ↔ web) | Y | Y | Y | Needs cloud space (effectively paid) | Cloud | **File/upload-based, not real-time**: upload a project to Spaces, then open it on another device with the same account (QR-code login linking). Local projects stay local. Media may not travel with the project. Mobile-only effects/templates may not render on desktop. | C/R |
| 179 | Account linking via QR code | Y | Y | — | Free | Cloud | Scan a code from the phone to log in on desktop. | C |
| 180 | Team spaces / workspaces | Y (limited) | Y (open/edit only) | Y (full management) | Free: owner + 1 member. More seats need Teams (5/10/custom). | Cloud | Shared projects and assets with Owner/Admin/Member roles and upload/edit/delete permissions. | C |
| 181 | Concurrent editing | — | — | — | — | — | **Single active editor per project** per several sources. CapCut marketing claims "real-time" collaboration, so this is conflicting. | R (conflicting) |
| 182 | Comments / review links | ? | ? | Y | Unconf. | Cloud | Timestamped review comments are reported for web; not confirmed in an official help page. | U |
| 183 | Media asset management | — | — | Y | Teams | Cloud | Central library of brand and media assets. | C |
| 184 | Cloud backup after Pro expiry | Y | Y | Y | — | Cloud | Can view/download; uploads blocked beyond the free limit; purchased extra storage frozen until re-subscribing. | C |
| 185 | Lark integration | — | — | Y | Unconf. | Cloud | Linked productivity platform (ByteDance). | C (link only) |

Sources: [Link mobile & PC account](https://www.capcut.com/help/link-capcut-mobile-and-pc-account), [Access cloud space on PC](https://www.capcut.com/help/access-cloud-space-capcut-pc), [Free quota for cloud storage](https://www.capcut.com/help/free-quota-for-cloud-storage), [TechCrunch: free cloud storage ending](https://techcrunch.com/2024/07/12/capcut-will-stop-offering-free-cloud-storage-from-august-5), [Download after Pro expires](https://www.capcut.com/help/download-videos-after-pro-expires), [Team collaboration changes (Mar 2026)](https://www.capcut.com/help/team-collaboration-feature), [Benefits of Teams](https://www.capcut.com/help/benefits-of-capcut-teams), [Collaborate on CapCut](https://www.capcut.com/resource/collaborate-on-capcut-online/), [Media asset management](https://capcut.com/tools/media-asset-management), [Skool: cloud sync vs copy media](https://www.skool.com/video-bubble-4380/capcut-projects-across-devices-cloud-sync-vs-copy-media-to-project), [invideo comparison (single editor)](https://invideo.io/blog/invideo-editor-vs-capcut-collaborative-video-editing/)

---

## 10. Platform-exclusive features (summary)

| Desktop-only (or desktop-first) | Mobile-only (or mobile-first) | Web-only (or web-first) |
|---|---|---|
| Proxy mode | Auto lyrics | Design Studio (infinite canvas, AI design agent) |
| EditPilot conversational editing | AI Lab chat-to-vlog | Team/brand-kit administration, roles, seats |
| Compound clips, markers, customizable shortcuts | Largest template library + template search | Skill Market |
| Multi-camera clip (status conflicting) | Smart HDR toggle, device-camera capture | AI transparency checker |
| Curves, colour wheels, LUT import, skin-tone protection | Standard plan (store-only) | Cloud rendering for export |
| Smart search over media; scene detection | Photo editor + collages emphasis | Free social scheduling (TikTok, YT Shorts, FB, IG) |
| Audio-only export (MP3/WAV/AAC/FLAC) | No AI credits on mobile (credit features unavailable) | Image tools (inpainting, text/people remover, upscaler) |
| HDR project colour space (HLG/PQ) | Simpler single-track UX on phones; iPad gets full multitrack | AutoCut **not** on web |
| On-device AI on GPU/NPU (Copilot+ PCs) | — | — |
| No template search on desktop (help center) | — | — |

Sources: as cited in sections 2–9, plus [Desktop vs Mobile (CapCut)](https://www.capcut.com/create/mobile-vs-desktop-video-editing) and [JackRighteous 2026 comparison](https://jackrighteous.com/blogs/mont-real/capcut-desktop-mobile-web-2026).

---

## 11. 2025–2026 timeline of notable changes

| Date | Change | Platforms | Conf. |
|---|---|---|---|
| Jan 2025 | US disruption under PAFACA; service restored within days, app stores later | All (US) | R |
| Jun 2025 | Terms of Service update sparks backlash over broad, perpetual, royalty-free licence to user content (incl. name, likeness, voice); CapCut says the clause didn't change | All | R |
| Jan 2026 | UI and feature locations reshuffled; 2K/4K availability clarified as device-dependent | All | C |
| 22 Jan 2026 | TikTok USDS Joint Venture closes; covers CapCut in the US | US | R |
| Late Jan 2026 | Multi-hour outage across web and desktop; price-increase complaints | All | R |
| Mar 2026 | Apple reportedly geoblocking downloads/updates of ByteDance apps for some accounts (unclear status) | iOS | R |
| 25 Mar 2026 | Credit system formalized (3 credit types). Team collaboration rules: free teams = owner + 1; brand kit admin-only; new space free quota 0 GB | Desktop/Web | C/R |
| Apr 2026 | Plan restructure: Standard added; Pro credits 550→1,200; Pro storage 100 GB→1 TB. Seedance 2.0 rolled into CapCut | All | R/C |
| 15 Apr 2026 | Privacy policy update (single policy for mobile, desktop, web) | All | R |
| May 2026 | Design Studio 2.0 (infinite canvas, AI agent, pencil prompting) | Web | R |
| ~Jun 2026 | Ultra tier (~$79/mo); Director Mode in Video Studio | Web/Desktop | R |
| Jul–Aug 2026 | Seedance 2.5 (30 s clips, 50 references, timestamp-level edits); Seedream 5.0 Pro; AI Edit / AI Extend on PC; Skills system | Desktop/Web | C |
| Aug 2026 | Third-party models (Kling 3.0, Veo 3/3.1, PixVerse) selectable; EU AI Act labelling (C2PA, invisible watermark) | Desktop/Web | R |
| Sep 2026 | CapCut World Singapore: "85+ AI tools"; EditPilot showcased | Desktop | R |
| Oct 2026 | CapCut World LA: EditPilot, Generative/Interactive Edit, web editor upgrade (AI Extend, Intelligent Audio coming), AI Lab (mobile), personalized templates, agentic pilot, ChatGPT/Codex plugin, Skills Marketplace, AI transparency tool | All | C |

Sources: [CapCut World LA](https://www.capcut.com/newsroom/capcut-world-la), [CapCut World Singapore](https://www.capcut.com/newsroom/capcut-world-singapore), [Pixflow 2026 changelog](https://pixflow.net/blog/capcut-2026-update/), [Seedance 2.5 on PC](https://www.capcut.com/resource/seedance-2-5-is-now-on-capcut-pc), [Technology Magazine: Design Studio](https://technologymagazine.com/globenewswire/3345553), [9to5Mac geoblocking](https://9to5mac.com/2026/03/05/apple-reportedly-geoblocking-downloads-and-updates-of-bytedance-owned-apps-in-the-us/), [PiunikaWeb outage](https://piunikaweb.com/2026/01/26/capcut-app-down-not-working/), [TechRadar on ToS](https://www.techradar.com/pro/popular-video-editing-app-capcut-wants-to-use-any-content-you-produce-for-free-forever-heres-what-you-should-know)

---

## 12. Weaknesses and user complaints → EditForge opportunities

| # | CapCut weakness | Evidence | EditForge opportunity |
|---|---|---|---|
| W1 | **Paywall creep**: features move from free to Pro without notice (colour tools, auto captions, vocal isolation, reportedly audio extraction, 1080p/60 on some builds, dynamic captions); old projects using now-premium assets can't export cleanly | CapCut help pages admit features become paid; Trustpilot/Reddit complaints; Pixflow, BIGVU | Clear, stable pricing; never retro-lock features; let old projects always export |
| W2 | **Cloud-dependent AI**: most AI (captions, BG removal, enhance, translation, styles) uploads media to ByteDance servers; credits burn per use; mobile can't use credit features at all | Pixflow/PCMag summary; SlashGear; credit docs | On-device AI (Whisper-class STT, segmentation, denoise, upscale, interpolation via NNAPI/GPU/DirectML/ONNX) that works offline with no credits |
| W3 | **Privacy / ToS**: broad perpetual licence over uploaded content incl. drafts, likeness and voice; data in MY/SG/US; EU fine over China transfers; government-device bans | TechRadar, Digital Camera World, Pixflow | Local-first, no content licence grab, no account needed to edit, transparent data policy |
| W4 | **Regional bans / availability risk**: banned in India since June 2020; US disruption Jan 2025; reported iOS geoblocking 2026; features vary by region (auto lyrics, dubbing) | Wikipedia/secondary reports; CapCut help (regional) | Works everywhere; no region-locked features |
| W5 | **Online requirement and login**: internet needed to save/edit in some builds; effects/transitions download on demand; frequent logouts; outages block export | App Store reviews; PiunikaWeb outage; Pixflow | Full offline editing; bundled or downloadable-once asset packs; export never needs a server |
| W6 | **Sync is not real-time and is paid**: free cloud storage gone (0 GB for new spaces); projects must be manually uploaded; media may not travel; mobile-only effects break on desktop; single editor per project | CapCut help, TechCrunch, community posts | Free/self-hosted or BYO-cloud (Drive/OneDrive/WebDAV) sync with media; same feature set on Android & Windows so projects round-trip losslessly; optional real-time co-editing |
| W7 | **Watermark / ending clip** behaviour and premium-asset watermarking | CapCut help | No watermark, no outro, ever |
| W8 | **Missing pro editing tools**: slip/slide/roll/three-point edits; unclear multicam; no confirmed 120 fps, AV1, ProRes, GIF; ducking not confirmed; only one transition per cut; can't stretch music to fit | Pixflow/PCMag; export research gaps | Pro trim modes, multicam, auto-ducking, 120 fps/AV1/HEVC/ProRes(-like)/GIF/WebM export, batch transitions, music retime-to-fit |
| W9 | **Stability**: crashes on >10 min edits, failed project loads after updates, 3 GB+ desktop install | Trustpilot, Pixflow | Robust autosave/crash recovery, project versioning, lean install |
| W10 | **Platform fragmentation**: auto lyrics only on mobile; EditPilot only on desktop; template search missing on desktop; team admin only on web; Standard plan mobile-only; prices differ by platform | CapCut help pages | Single feature set on both platforms |
| W11 | **Desktop not a "pro" tool**: limited colour management, audio post, archival, review controls | Reviews (TechRadar, diyai) | Scopes (waveform/vectorscope/histogram), loudness meters, EDL/XML/OTIO interchange, proper colour management |
| W12 | **Opaque credit pricing** for generative AI (per-second billing, three credit types, expiry) | Pixflow, Seedance PC page | Local generation where feasible; if cloud AI is offered, BYO API key or transparent flat pricing |

Sources: [Trustpilot reviews](https://uk.trustpilot.com/review/capcut.com), [PiunikaWeb outage](https://piunikaweb.com/2026/01/26/capcut-app-down-not-working/), [PiunikaWeb price complaints](https://piunikaweb.com/2026/01/27/capcut-pro-price-increase-100-dollars-outage/), [Digital Camera World on ToS](https://www.digitalcameraworld.com/tech/social-media/capcuts-new-terms-of-service-are-angering-the-internet-and-so-confusing-that-video-editors-are-asking-chatgpt-to-decipher-them), [TechRadar on ToS](https://www.techradar.com/pro/popular-video-editing-app-capcut-wants-to-use-any-content-you-produce-for-free-forever-heres-what-you-should-know), [Hooked: US ban status](https://www.hooked.so/guides/is-capcut-getting-banned), [India ban explainer](https://dicloak.com/blog-detail/is-capcut-banned-in-india-in-2026-what-users-need-to-know), [Wikipedia: CapCut](https://en.wikipedia.org/wiki/CapCut), [Pixflow](https://pixflow.net/blog/capcut-2026-update/), [Filmora on paywall update](https://filmora.wondershare.com/answers/is-capcut-worth-using-after-latest-paywall-update.html) (competitor source), [TechRadar review](https://www.techradar.com/pro/software-services/capcut-review)

---

## 13. Parity priorities for EditForge (top 10)

1. Multitrack timeline with main-track magnet, split/trim/ripple, snapping, compound clips, markers and proxy (rows 1–5, 27–31).
2. Keyframes on all properties with easing, plus masks, chroma key, blend modes and PiP (rows 14–20, 26).
3. Speed: constant, curve presets, custom curves and optical-flow smooth slow-mo (rows 9–12).
4. Auto captions with styling, word-highlight templates, translation and bilingual captions, run on-device (rows 74–79).
5. Background removal / auto cutout, plus camera and motion tracking (rows 109–113).
6. Audio suite: noise reduction, voice enhance, vocal isolation, beat detection, loudness normalization, auto-ducking, voice changer (rows 50–57).
7. Text system: templates, fonts, styles and in/out/loop animations, plus TTS (rows 67–73, 58).
8. Filters, LUTs and full colour tools (HSL, curves, wheels, colour match), effects, transitions and clip animations (rows 86–104).
9. Export: up to 4K/60 with bitrate control, HEVC/HDR, GIF, audio-only, direct share, never a watermark (rows 160–173).
10. AutoCut-style highlight montage and long-video-to-shorts with auto reframe (rows 108, 111, 122–123).

---

## 14. Items explicitly unconfirmed (verify in-app before spec'ing parity targets)

- 8K export (marketing claim only); 120 fps export; AV1/ProRes codecs; GIF export on desktop.
- The exact blend-mode list, canvas ratio list and frame-rate list.
- Audio ducking (auto).
- Video (not image) upscaler and video object removal.
- AI relight (third-party reports only).
- Multicam status (CapCut guides say yes; earlier reviews say missing).
- Real-time co-editing vs single-editor lock; timestamped review comments.
- Exact Free/Pro boundary per feature, which varies by region, app version and date.
- Auto-caption language count (49 vs "20+") and translator/dubbing language count (6 in-app per SlashGear vs 20–28 claimed).
- Current US App Store status after the reported March 2026 geoblocking.

---

## 15. Feature count

185 numbered feature rows across sections 2–9 (some rows are cross-references to the same capability in another section, e.g. auto captions under both Text and AI; rows 119, 120, 138, 139 and 140 are such cross-references, leaving 180 distinct features). Section 12 adds 12 weakness entries.
