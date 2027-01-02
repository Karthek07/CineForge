# Amarudu (formerly CineForge) — handoff for the next chat

Read this first. It holds the project state, the rules the owner set, and the build plan for the next five rounds.

**App name: "Amarudu".** Renamed in round 3. Everything the user sees says Amarudu (launcher label via `res/values/strings.xml` `app_name`, home title, settings footer, export notification, gallery folder `Movies/Amarudu`, exported files `Amarudu_<project>_<date>.mp4`, release asset `Amarudu.apk`). Use `BuildConfigInfo.APP_NAME` for new user-facing text. **Internal names stay**: package / applicationId `com.cineforge.app`, Kotlin packages, the keystore, the `cineforge` SharedPreferences file (renaming it would lose the user's keys) — so new builds still install as updates.

## The owner's rules (always apply)

1. **High-end quality and top performance in everything** (owner repeated this on 9 Dec). Treat every feature as for a professional editor (Premiere Pro / DaVinci / CapCut Pro level). No basic or placeholder versions, and nothing outdated. Use the latest techniques and APIs. Every effect must stay sharp in 4K/8K export, not just look right in the preview.
2. **Free only.** No paid APIs, credits, subscriptions or trials. Offline / on-device is preferred. Free internet services are fine.
3. **Black-and-white UI**, CapCut / Premiere / VN-style layout, clean and professional.
4. **Personal use** on a Samsung Galaxy S25 Ultra (Android 15+, Snapdragon 8 Elite). The iPhone version is deferred.
5. **Never put API keys or tokens in code or commits.** The Freesound key and the HF token are entered in-app (Settings) and stored on the phone only.
6. The owner likes to see designs before big UI changes. The design canvas artifact slug is `8c062121-5adb-40a5-8049-4e01764fa5f2`, a Design-type artifact. Boards live under `project/*.dc.html`, and a Transitions / Keyframes / Masks / Overlay / Text row already exists at y=2560.
7. Watch usage. Keep rounds focused, batch work, and avoid re-reading huge files without need.

## Project state (now v3.0, versionCode 22 — see the round status sections below)

Repo: `Karthek07/CineForge`. Each push to `main` makes GitHub Actions build a signed APK and publish a release `build-N` with `Amarudu.apk` (it was `CineForge.apk` up to build-13/15). The keystore is committed (`app/cineforge.keystore`, pass `REMOVED`, alias `cineforge`), so updates install over the old app. **Bump `versionCode` / `versionName` in `app/build.gradle.kts` and `BuildConfigInfo.VERSION` in `MainActivity.kt` each round.**

Note: the cloud sandbox can't reach Google Maven, so Gradle can't build locally. Push and read the Actions log. Use `gh run list`, `gh run view --log-failed`, and the REST API for dispatch.

Stack:
- AGP 9.0.1, Gradle 9.1.0, built-in Kotlin 2.2, compileSdk / targetSdk 36, minSdk 29
- Compose BOM 2026.05.00 with Material3
- **Media3 1.11.1**: CompositionPlayer for preview, Transformer for export
- kotlinx-serialization

### Code map (`app/src/main/java/com/cineforge/app/`)

- **`engine/GradeParams.kt`**: the `@Serializable GradeParams` (every grade field, plus 8-band HSL), `LOOKS` (19 film looks), and `ParamsHolder` (volatile live params read by the shader).
- **`engine/CineGradeEffect.kt`**: a single-pass GLSL ES 1.00 grading shader (`BaseGlShaderProgram`) that works in linear light. It handles looks, 3D LUT (RGBA16F atlas), HSL, colour wheels, halation, bloom, Pro-Mist, grain, vignette, sharpen, chromatic aberration, bars, dither and an HDR path. The shader was validated headlessly with node `gl` and xvfb (see /tmp/glcheck in the old session; recreate if needed).
- **`engine/CompositionFactory.kt`**: `build(project, holder, shortSide, hdrMode)` turns a Project into a Media3 `Composition`:
  - the main video sequence: Presentation, then CineGradeEffect, plus speed and gain
  - audio-only sequences for each audio layer, with a leading gap and fades
- **`engine/CubeLut.kt`**: the .cube parser. LUT import already works.
- **`model/Project.kt`**: `VideoClip`, `AudioClip` and `Project` (all `@Serializable`). Autosave goes through `ProjectStore` (JSON in `filesDir/projects`).
- **`EditorViewModel.kt`**: the player, autosave, undo / redo, selection, every edit operation, export (HEVC, `ExportService` foreground service) and AI Studio.
- **UI** (`ui/`):
  - `EditorScreen.kt`: top bar, preview, toolbars, tool panels
  - `Timeline.kt`: center playhead, pinch zoom, thumbnails, waveforms
  - `Panels.kt`: sliders, param strips and every tool panel
  - `Glyphs.kt`: Canvas-drawn icons
  - `Theme.kt`: the black-and-white palette
  - other screens: Home, Gallery, Export, AI Studio
- **`audio/`**: Freesound, the voice recorder, waveforms, the Gradio client, and AI audio (Stable Audio 3 for SFX / score, ACE-Step 1.5 for songs).

## Round 1 status: DONE (v1.4, versionCode 6, release build-15)
- `engine/Transitions.kt`: `TransitionType` catalogue (15), `TransitionPlanner` (per-clip windows in composition µs; half = min(T/2, 45% of either clip)), speed-ramp `SpeedProvider` (8 slices averaging 1×, so the timeline length is unchanged).
- `engine/CineTransitionEffect.kt`: one GLSL ES 1.00 pass, placed before `CineGradeEffect`. It only gets added to clips that touch a transition. `uE` = eased envelope (1 at the cut), `uSide` -1 out / +1 in, `uG` = global progress. Effects see composition timestamps in both preview and export (verified in Media3 sources).
- All 15 are Phase A (cut-centred). Push / luma / ink / iris go "through" the cut, with no double exposure. A/B-roll true overlap (Phase B) is still open. If wanted, try `MultipleInputVideoGraph` and test on the device first.
- Shader check: `/tmp/glcheck/run.js` (node `gl` + xvfb). It compiles the shader out of the .kt and renders contact sheets. Recreate it if needed.
- UI: `Selection.Cut(clipId)`, cut markers in `Timeline.kt`, `ui/TransitionsPanel.kt`, and a "Transitions" button on the main toolbar.
- Not done: updating the Transitions board on the design canvas to the final 15.

## Round 2 status: DONE (v1.5, versionCode 7)
- **Per-clip grades:** `VideoClip.grade: GradeParams?` (null = follows `Project.grade`). Colour tools edit the selected clip, or "All clips" when nothing is selected (panel title shows the target). `ParamsHolder.clipParams` + `paramsFor(clipId)`; `CineGradeEffect(holder, clipId)`. `vm.syncHolder(p)` keeps the holder in step (call it after any grade change).
- **`engine/ColorModel.kt`:** `Mask` (Radial, Linear, Mirror, Rectangle, Luma range, Sky; feather, invert, opacity, luma qualifier, exposure/contrast/highlights/shadows/temp/tint/sat, sharpness −blur..+sharp), `CurveSet` (Master/R/G/B, monotone cubic Fritsch–Carlson, baked to a 1024-entry RGBA16F texture). Mask geometry: frame space, y down, sizes in frame heights, rotation clockwise degrees; the shader flips y.
- **Shader:** up to 4 masks as vec4 uniforms (`uMA..uME0-3`), weights computed once on the exposed image, applied after HSL + curves and before look/LUT. Masked **lens blur** = linear-light downsample pyramid (exact 4×4 box to level 2, then 2× tent) + separable Gaussian at the level where σ is 2–4 texels; σ scales with frame height so preview = 4K/8K export. Red mask overlay is preview-only (`holder.overlayMaskId`). Validated with `/tmp/glscripts/run.js` (node `gl` in /tmp/glcheck + xvfb) — recreate if needed.
- **UI (`ui/ColorPanels.kt`):** Masks panel + on-preview handles (drag, pinch, twist, edge/rotation/feather handles, 45° snap, tap to pick a mask), Curves editor (tap to add, drag, drag off to delete), Presets panel (save/apply/delete JSON presets in `filesDir/grade_presets.json`, copy/paste grade, paste to all, grade → all, use project grade), Scopes (Waveform, RGB Parade, Histogram, Vectorscope via `PixelCopy` of the preview SurfaceView, `engine/Scopes.kt`). LUT strength slider already existed (Filters panel).
- Not done: design-canvas boards for Masks/Curves were not updated.

## Round 3 status: DONE — Part A (v1.6, versionCode 8, build-18) + Part B (v1.7, versionCode 9)
- **Rename to Amarudu** (see top).
- **`engine/Keyframes.kt`:** `Keyframe(tUs, v, ease, x1,y1,x2,y2)`, `KeyTrack(id, keys)`, `Ease` (Linear, Ease in, Ease out, Smooth, Hold, Custom = per-key cubic Bézier; exact Newton + bisection solve), `Interp` (LINEAR, LOG for scale = constant perceived zoom speed, CIRCULAR for wheel hues = shortest way round). `Channel<T>` registry: `GRADE_CHANNELS` (all scalar grade values, wheels, look/LUT strength, film/lens, 24 HSL values `hslHue.N` …), `TRANSFORM_CHANNELS` (`tx.x`, `tx.y`, `tx.scale`, `tx.rot`, `tx.cropL/T/R/B`). `gradeChannel(id)` → `maskChannel(id)` hook is a stub for Part B (`m.<maskId>.<field>`).
- **Key times are SOURCE media µs** (Premiere/Resolve style): trim, speed changes and splits never move a key off its frame; both halves of a split keep the full animation. `VideoClip.sourceUsAt(localMs)` / `localMsOf(srcUs)`; `ClipTiming.sourceUs(compUs)` in the effects. The easing on a key shapes the segment that leaves it.
- **Model:** `VideoClip.transform: ClipTransform` (x/y in frame widths/heights from centre, y down; scale 1 = fit; rotation ° clockwise; crop fractions of the clip's own picture; flipH/V) and `VideoClip.keyframes: List<KeyTrack>`. Old projects load (defaults).
- **Engine:** `ParamsHolder.anim` (per clip `ClipAnim`: timing, grade tracks, transform, transform tracks), `paramsAt(clipId, compUs)` (used by `CineGradeEffect.drawFrame`) and `transformAt`. `vm.syncHolder` fills it (timeline starts from `TransitionPlanner.clipLengthUs`).
- **`engine/ClipTransformEffect.kt` replaces Media3 `Presentation`** (first effect of every clip): fit + transform + crop in ONE resample from the decoded source: 9-tap Catmull-Rom bicubic when magnifying, footprint supersampling (2×2 / 4×4 along the rotated axes) when minifying, analytic anti-aliased edges/crop. Output = canvas size, so transitions/grade are unchanged. `TransformMapping.of()` is the shared maths. Validated headlessly (`/tmp/glscripts/tx.js` with node `gl` in `/tmp/glcheck` + xvfb: compiles the FRAGMENT out of the .kt, renders fit / zoom+rotate+crop / flip+downscale) — recreate if needed.
- **VM:** `baseParams` (static) vs `params` (keyframes evaluated at the playhead, what panels show). `update(g)` diffs against `params`: animated channels get a key at the playhead (`writeAnimated`), others stay static — so every existing slider works with keyframes for free. `toggleKey(ids)`, `setKeyEase`, `clearKeys`, `dropKeys` (Reset), `jumpKey(dir, ids)` (empty ids = any key of the clip), `keyUi(id)`, `transformOf(c)`, `updateTransform`, `kenBurns(zoomIn)` (fill-scale start, +18% push, gentle drift, Smooth), `fillScale`, `resetTransform`. Key tolerance = half a frame.
- **UI:** `ui/KeyframeUi.kt`: `KeyControls` (‹ ◆ › — tap ◆ add/remove, long-press on a key → easing menu with curve icons + "Remove all keys"), `TransformPanel` (Scale, Position X/Y, Rotation, Crop ×4 + Ken Burns in/out, Fill, Fit, Flip H/V), `TransformOverlay` (drag / pinch / twist on the preview, centre + 90° snapping with guides). ◆ added to Adjust/Effects/Lens strips (chips show a small ◆ when keyed), HSL, each colour wheel, look/LUT strength. Clip toolbar: "Transform". Timeline: ◆ markers on clips with keys. Tapping ◆ with nothing selected keys the clip under the playhead.
- **Part B — mask keyframes:** per-mask channels `m.<maskId>.<field>` (`cx, cy, rx, ry, rotation, feather, roundness, opacity, lumaLo, lumaHi, exposure, contrast, highlights, shadows, temperature, tint, saturation, sharpness`; rx/ry interpolate in log space) via `maskChannel()` (cached in a `ConcurrentHashMap`, the GPU thread looks them up per frame). Masks panel: ◆ on every mask slider, a "Shape ◆" that keys `MASK_SHAPE_FIELDS` together (Resolve-style window keyframe, for following a subject), keyed chips show ◆. On-preview mask drags write keys automatically once a value is keyed. Deleting a mask drops its tracks (pruned in `vm.update`); duplicating copies them.
- **Part B — keyframe lanes (`ui/KeyframeLanes.kt`, Tool.KEYFRAMES, clip toolbar "Keyframes"):** one lane per animated value (order: transform, grade, masks; labels like "Mask 2 · Feather"), clip length across the width, playhead line, faint value sparkline per lane, Hold keys drawn as squares. Tap ◆ = select + seek; drag = retime (kept between neighbours, snaps to the playhead within 8 dp); tap empty lane = scrub. Selected key: Linear / Ease in / Ease out / Smooth / Hold / Curve… / delete. Header ‹ › jumps across all keys of the clip. Panel Reset = remove all keys (values kept). VM: `lanes`, `trackLabel`, `moveKey`, `setKeyCurve`, `applyCurveToTrack`, `setKeyCurveAtPlayhead`, `keyAtPlayhead`, `deleteKey`, `seekSource`, `trackValue`.
- **Part B — custom curve editor (`CurveEditorDialog` in `ui/KeyframeUi.kt`):** cubic-Bézier graph with two draggable handles (x clamped 0..1, y −0.6..1.6 for overshoot / anticipation, values rounded to 0.01, snap to box edges), live motion-preview dot vs linear reference, `cubic-bezier(…)` read-out, 11 presets (Linear, Smooth, Ease in/out, Expo in/out/both, Snap, Overshoot, Anticipate, Back both), Apply / "All keys". Opened from a lane key ("Curve…") or the ◆ long-press menu ("Custom curve…"). Stored as `Ease.CUSTOM` + x1,y1,x2,y2 on the key.
- Not keyframed yet: curves (needs per-frame re-bake of the curve texture), volume (needs a `GainProvider` on the clip). Masks stay in frame space (they don't follow the clip's Ken Burns transform) — motion tracking is in the backlog.
- Design canvas boards for Keyframes were not updated.

## Rounds 4–5 status: Video stabilization DONE (v1.8, versionCode 10) — not yet tested on the phone
- **Dependency:** `org.opencv:opencv:4.14.0` (Maven Central). `ndk.abiFilters = arm64-v8a` and `jniLibs.useLegacyPackaging = true` keep the APK small. `OpenCVLoader.initLocal()` is called inside the analyzer.
- **`engine/Stabilizer.kt`:**
  - `StabSettings` (on `VideoClip.stab`): mode Off/Smooth/Locked, strength, crop (2–25%, default 8%), `data` = sidecar file name in `filesDir/stab`, analysed source range.
  - `StabAnalyzer.analyze()`: MediaExtractor + MediaCodec (KEY_PRIORITY 1, flexible YUV, `getOutputImage`, 8-bit and P010 luma), box-downscaled to 640 px long side, rotated to display orientation; Shi–Tomasi (400) + pyramidal LK (21×21, 3 levels) with forward–backward check (<0.7 px), `estimateAffinePartial2D` RANSAC 1.5 px; stores centre motion dx/dy (frame heights), da, log-ds per frame; rejects cut/whip frames. Cancellable, progress callback.
  - `StabData` binary sidecar (save/load). `StabSmoother.build()`: per channel minimises Σw(p−c)² + λ₁Σ(Δp)² + λ₂Σ(Δ²p)² with pentadiagonal Cholesky; hard crop bounds via reweighting (×8, 16 passes) + clamp; final per-frame corner test (binary search shrink) so no black edges. Smooth: cut-off period 0.25–3.25 s from strength; Locked: λ₁ = 1e8. Verified numerically (`/tmp/glscripts/smooth.py`): 6 Hz shake jerk ↓ ~300×, corrections within bounds.
- **Apply:** `ClipAnim.stab: StabTrack`; `ParamsHolder.stabAt()` picks the analysed frame NEAREST to the frame's source time (never blends). `TransformMapping.withStab()` prepends C⁻¹ to the clip's mapping, so stabilization + Ken Burns + crop are still ONE bicubic resample from source pixels (4K/8K-safe). `ClipTiming` is now piecewise (`withRamp`) using `TransitionPlanner.rampSegments` — exact inverse of the speed-ramp SpeedProvider, also used by keyframes.
- **VM:** `analyzeStab(clipId)`, `cancelStab`, `setStab` (undo-grouped), `stabProgress` (state map), `stabNeedsReanalysis`; `ensureStab(p)` (called from `syncHolder`) loads sidecars / recomputes tracks in the background when settings change or a project opens (cache keyed by clip id + settings).
- **UI:** clip toolbar "Stabilize" → `ui/StabilizePanel.kt` (Analyze clip, progress + Cancel, Off/Smooth/Locked, Smoothness, Crop margin, Re-analyze, warning when trimmed past the analysed range). Reset keeps the analysis, restores default settings.
- Not done: rolling-shutter (jello) correction; a dynamic (per-shot adaptive) crop; using the phone's gyro (Samsung MP4s don't carry it).

## AI subject tracking DONE (v1.9, versionCode 11, build-23) — not yet tested on the phone
- **Model:** OpenCV Zoo VitTrack (`object_tracking_vittrack_2023sep.onnx`, 715 kB, Apache-2.0). The sandbox can't reach Hugging Face, so **CI downloads it** into `app/src/main/assets/models/vittrack.onnx` (step in `build.yml`, size-checked; folder is git-ignored). To build locally, download it to that path. If missing at runtime, `TrackerMIL` is used.
- **`engine/VideoFrames.kt`** (shared by stabilization + tracking): hardware decode of a source range, display orientation. Fast path wraps the Image planes as zero-copy Mats → `INTER_AREA` resize → `cvtColorTwoPlane` at the small size (NV12/P010/I420); Kotlin per-pixel path is the fallback.
- **`engine/SubjectTracker.kt`:** `TrackerVit` (via `TrackerVit_Params.set_net`) per frame, forward from the anchor frame to the clip end, then backward in 1.5 s chunks to the clip start. Per-frame box + `getTrackingScore()`. `BoxTrack` sidecar in `filesDir/tracks`; `refined()` bridges frames with score < 0.2 from confident neighbours, then zero-phase Gaussian (σ 1.3 frames position, 3.5 frames size).
- **Masks follow subjects:** `VideoClip.maskTracks: List<MaskTrackLink>` (maskId, data, offset, refH, followSize). `ParamsHolder.evaluate()` applies keyframes then tracking; `boxInFrame()` maps the source box through the clip's exact transform + stabilization (`mappingAt`), so tracked masks stay on the subject during Ken Burns / stabilized shots. `vm.params` now comes from `holder.evaluate` (the overlay follows during playback).
- **Editing tracked masks:** dragging moves the offset (`updateMask`), resizing divides by the current subject scale (`stripTracking` in `update`, compared against `paramsUntracked`) so sizes never drift. Deleting a mask drops its link.
- **UI (Masks panel actions row):** Track subject → progress % + Cancel → Tracked ✓ / Follow size / Re-track here / Untrack. Tracking needs a selected clip (it gives the clip its own grade if needed) and the playhead on a frame where the subject is visible; Linear/Mirror/Sky masks track a 0.3-frame-height box at their centre.
- Next ideas: track for text/stickers once those exist (backlog), a box-drawing tool on the preview, optional rotation following.

## Crop & perspective DONE (v2.0, versionCode 12) — not yet tested on the phone
- **Model:** picture-geometry fields live in `ClipTransform` (so keyframes, lanes, undo, Ken Burns all work unchanged): `straighten` (°, ±45), `perspH`/`perspV` (° of a virtual camera turn, ±30; + widens right / top), crop box `cropX0..cropY1` (fractions of the ORIENTED frame, measured in the warped image), `quarter` (90° CW turns), `mirrorH/V`, `cropAspect` (0 = free, editor-only), `autoFill`. Channels `tx.str`, `tx.ph`, `tx.pv`, `tx.cx0/cy0/cx1/cy1` (`CROP_BOX_TRACKS` keyed together). Old `cropL..B` sliders were removed from the Transform panel but still render (old projects).
- **`engine/Geometry.kt`:** source → oriented (quarter turns + mirror) → warped by ONE homography `warp()` = recentre · diag(f,f,1) · Rx(pitch) · Ry(yaw) · roll, f = 0.6·diagonal (~72° FOV). `effectiveRect()` = auto-fill: the user box shrunk about its centre (shape kept) / pulled inwards until all 4 corners are inside the warped quad — evaluated per frame, so keyframed straighten zooms smoothly and never shows corners. `constrainMove()` (bisection) stops dragged boxes at the picture edge. `rotateCw` / `mirrorX` / `mirrorY` carry crop box + keystone (mirror is exact; rotate swaps ph/pv, exact for single-axis). `pictureToSource()` = picture px → source px.
- **`ClipTransformEffect`:** `TransformMapping` is now a 3×3 homography (output px → source px) = stab · geometry · fit/Ken Burns affine — still ONE resample (Catmull-Rom when magnifying, footprint supersampling chosen PER PIXEL from the Jacobian, since keystone squeezes one side). AA edges: crop box in picture space + source bounds in source space. `alphaOut` flag (premultiplied transparent outside) for overlays. `toSource/toOutput/scaleAt` replace the old a,b,c,d fields (tracking uses them). Crop editor view: `holder.cropEditClipId` → the effect shows the whole warped picture at `Geometry.EDIT_ZOOM`.
- **Validated headlessly:** Kotlin compiler zip from GitHub (`/tmp/kotlinc`) compiles `Geometry.kt` + `ClipTransform` + `TransformMapping` (extracted) into a jar that checks auto-fill (0.000 px outside the source in all cases) and writes uniforms JSON; `/tmp/glcheck/tx.js` (node `gl` + `pngjs`, xvfb) renders them with the real FRAGMENT. Recreate if needed.
- **Auto (`engine/AutoStraighten.kt`):** frame under the playhead (`VideoFrames`, or ImageDecoder for photos) in the clip's orientation → OpenCV LSD segments → roll = peak of a length-weighted kernel density of horizontal leans + centre-weighted vertical leans; vertical keystone = pitch that makes verticals parallel, searched through `Geometry.warp` itself, kept only if verticals converge clearly (cost < 0.6×, ≥ 6 lines on both sides).
- **UI (`ui/CropUi.kt`, clip toolbar "Crop", `Tool.CROP`):** aspect pills (Free, Original, Frame, 16:9, 9:16, 4:3, 3:4, 4:5, 1:1, 2.39, 1.85), Auto / Rotate / Flip H / Flip V, Box ◆, three round mode buttons (Straighten / Horizontal / Vertical) + `RulerDial` (drag + fling decay, detent at 0, `SEGMENT_TICK` every 5° and `GESTURE_THRESHOLD_ACTIVATE` at 0 on API 34+, double-tap = 0). `CropOverlay`: dimmed outside, corner brackets + edge bars, thirds grid while dragging, fine 9×9 grid while turning the dial. Reset = `vm.resetCrop()` (Transform panel Reset now keeps the crop work).
- **Frames:** `Project.ASPECT_4_3 / 3_4 / 4_5` + `Project.aspectRatio()`; `canvasSize` is generic; Home has 7 scrolling aspect cards; Cinema panel frame list + "1.33" pillarbox bars.

## Overlays / PiP + green screen DONE (v2.1, versionCode 13) — not yet tested on the phone
- **Why not Media3's multi-input compositor:** verified in the 1.11.1 sources — `CompositionPlayer` needs `setVideoGraphFactory(MultipleInputVideoGraph.Factory())` and Transformer switches to it automatically, BUT `DefaultVideoCompositor` is hard-wired in both (`MultipleInputVideoGraph` line ~251, `VideoSampleExporter` line ~144), blends only straight-alpha "over" (`GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA`) with the PRIMARY (first) input drawn ON TOP, and the primary sets the output timestamps. Blend modes / keying / linear-light compositing are impossible there. So overlays are composited by our own effect, the same code path in preview and export.
- **Model (`model/Project.kt`):** `Project.overlays: List<OverlayClip>`; `OverlayClip(clip: VideoClip, offsetMs, layer 0..1, blend, key: ChromaKey?, shape: OverlayShape, anim: OverlayAnim, follow: OverlayFollow?)`. The overlay's media, trim, transform (incl. crop editor), keyframes, grade and mask tracks live in its `VideoClip`, so every clip tool works on it. Opacity = `ClipTransform.opacity` (channel `tx.op`, keyframable). Helpers: `findClip`, `isOverlay`, `startMsOf`, `mapClip`, `mapOverlay` (VM uses them everywhere a clip was looked up by index). `VideoClip.hasAudio`.
- **Engine (`engine/Overlays.kt`):** `OverlayCompositeEffect` is the LAST effect of every main clip when the project has overlays (`CineGradeEffect(drawBars = false)` then; bars are drawn after the overlays). Per active overlay: `OverlaySources` (per EGL context; `VideoSource` = MediaCodec → SurfaceTexture/OES, frame-accurate: skips earlier frames unrendered, seeks to the previous sync on jumps, decoder rotates via `KEY_ROTATION`; `ImageSource` = ImageDecoder ≤ 4096 px) → PREP pass at source res (chroma-angle keyer in YCbCr: screen-ness = chroma along the key hue − 1.2·off-hue chroma, normalised by the key's saturation; spill pulls the key-hue chroma down to the off-hue level, luma kept) → MORPH (separable erode/dilate = choke) + BLUR (separable Gaussian = softness) on the matte → premultiplied → ClipTransform FRAGMENT (one resample: crop/keystone/Ken Burns/tracking/animation) → optional unpremultiply + `CineGradeShaderProgram(overlayId)` (its own grade, masks, tracked masks) → COMP: analytic SDF shape (rect / rounded / ellipse) + feather + border + analytic drop shadow (frame-space offset; off when keyed), blend (Normal, Screen, Multiply, Overlay, Soft light, Add, Lighten, Darken, Difference) in LINEAR light (`lin()` = same convention as CineGrade) → ping-pong accumulators → final COPY with cinema bars. Matte view = white/black alpha of that overlay. Scratch textures shared (canvas-size ones are RGBA16F only for HDR).
- **Motion:** `ParamsHolder.transformAt(id, t)` applies `OverlayMotion` for overlays: tracked subject (`OverlayFollow` + `boxInFrame` of the main clip) then in/out animation (fade, slide ←→↑↓, zoom, pop = back-out overshoot); `overlayAlphaAt` = keyed opacity × fades. `raw = true` gives keyframes only (editing).
- **VM:** `addOverlays` (at playhead, lowest free layer, scale 0.5), `updateOverlay`, `moveOverlay`, overlay split/delete/duplicate (duplicate goes to the other track), `trackOverlay` (VitTrack on the main clip under the overlay; offset/size kept), `untrackOverlay`, `pickKeyColor` (eyedropper reads the overlay's RAW source frame — ImageDecoder / `getScaledFrameAtTime` — 7×7 average through the exact inverse mapping), `showMatte`, `inheritedGrade` (overlays start from a neutral grade, not the project grade). Overlay audio = an audio-only sequence at its offset.
- **UI:** main toolbar "Overlay" → gallery; two overlay lanes above the main track (`ui/OverlayUi.kt` `OverlayLane`: tap select, long-press drag = move in time / to the other track); overlay toolbar (Overlay, Green screen, Shape, Transform, Crop, Keyframes, Split, Trim, Volume, grade tools, Duplicate, Delete); `OverlayPanel` (opacity ◆, blend pills, In/Out animation rows with direction + duration, Track subject), `KeyPanel` (on/off, swatch + eyedropper, Green/Blue presets, Matte, Strength/Softness/Spill/Choke), `ShapePanel` (Rectangle/Rounded/Circle, border colours, Corner/Feather/Border/Shadow…); preview: `TransformOverlay` (drag/pinch/twist, snaps to centre AND frame edges), `EyedropperLayer`.
- **Validated headlessly:** `/tmp/glcheck/ov.js` compiles PREP/MORPH/BLUR/UNPREMUL/COPY/COMP with node `gl` and checks the keyer on a synthetic green screen (screen α=0, skin/yellow α=1, spill-lit white shirt kept + despilled) and renders shape/border/shadow + blend modes. The OES variant can't compile in headless-gl.
- **Limits / next:** HDR (10-bit) overlay videos are sampled through OES without proper HDR conversion; drop shadow is shape-based (not from a keyed subject's alpha); overlays don't have speed changes or transitions; same-track overlaps aren't prevented when dragging (both still render, bottom first).

## App logo (v2.2, versionCode 14)
- Owner picked **A7 "The cut"** from the design canvas (board `project/AppLogoA.dc.html`, A1–A9; first concepts in `project/AppLogo.dc.html`): a solid white A whose counter is a play-button hole, sliced diagonally and the right half slipped up-right, on black.
- `res/drawable/ic_fg.xml` (vector, evenOdd hole, two clip-path groups, scaled 0.70 into the 66 dp safe zone), `mipmap-anydpi-v26/ic_launcher.xml` + `ic_launcher_round.xml` (background `@color/ic_bg_black`, `<monochrome>` = same drawable for Android 13+ themed icons), `android:roundIcon` in the manifest.

## Preview zoom + full screen (v2.3, versionCode 15)
- Pinch on the preview = viewer zoom 1–8× about the fingers, one-finger drag pans when zoomed, double-tap = 2.5× at that point / back to fit, "2.4× · Fit" chip resets. Done as a preview-only last GPU step (`engine/ViewZoom.kt`, Catmull-Rom from the 1080p preview frame; `CompositionFactory.build(preview = true)` only; `holder.viewZoom` is not in `snapshot()`), so SurfaceView/HDR preview and scopes are untouched. On-preview editing handles sit in a `graphicsLayer` with the same scale/translation, so masks / transform / crop handles line up while zoomed.
- **Resizable preview (v2.4, versionCode 16):** the playback row is a divider (grabber pill): drag down = bigger preview. `vm.timelineDp` (saved in prefs) runs 460 → 60 dp of timeline, then on to −92 where the main toolbar slides down out of view (clipped, `wrapContentHeight(unbounded)`); double-tap the bar = big preview ↔ normal; selecting anything brings the toolbar back; open tool panels keep their full height.
- **Smooth controls (v2.5, versionCode 17):** the bar drag is a draw-time `graphicsLayer.translationY` on the lower section (state read only in the layer lambda → no recomposition/layout while dragging); `vm.setTimelineHeight` is applied once on release, so the SurfaceView / Media3 output surface resizes once. Pinch / pan on a PAUSED frame: `vm.beginViewGesture()` PixelCopies the preview surface into `viewGestureSnap`, Compose transforms it at display rate (scale z/z0, translation (p0−p)·z·frame), the GPU zoom is set + redrawn once in `endViewGesture()` and the snapshot is dropped 140 ms later. While PLAYING the GPU zoom updates directly (no redraw calls).
- Full-screen button (top-right of the preview): hides top bar, timeline and tools; wide frames turn the phone to landscape (`configChanges` added to the activity so it doesn't restart). Back exits.

## Dolby Vision decode fix (v2.6, versionCode 18)
- iPhone HDR (Dolby Vision 8.4) made tracking / auto-straighten / overlays fail: "Failed to initialize video/dolby-vision … NAME_NOT_FOUND". `VideoFrames.openDecoder(format, surface)` (used by `VideoFrames.decode` and the overlay `VideoSource`) tries the track's own MIME, and for `video/dolby-vision` falls back to the base layer (HEVC for profiles 4/5/7/8, AVC for 9, AV1 for 10) with profile/level keys removed. Any new MediaCodec decode path must use it.

## LUTs, presets, compositions, tracker hardening (v2.7, versionCode 19) — not yet tested on the phone
- **Per-clip LUTs:** `GradeParams.lutId` (creative, LutLibrary id; null = legacy project LUT) and `GradeParams.inputLut` (camera Log → Rec.709, applied to the raw sample FIRST, before exposure). `CineGradeShaderProgram` keeps two LUT atlases (units 1 and 4) keyed by id. Log code recovery per clip (`holder.clipTransfer`, `uInMode`): SDR pipeline = raw value; HDR pipeline: HLG → HLG OETF(c), PQ → PQ⁻¹(c), SDR-in-HDR → (c/hdrWhite)^(1/2.2); LUT output (gamma 2.2) is re-linearised for HDR.
- **`engine/LutLibrary.kt`:** LUTs generated on device (no assets). 20 film/cinematic/B&W looks (33³, display→display, built from S-curves, split-toning, hue bends, shoulders) and 5 Log conversions (65³): Samsung Log (≈ S-Log3 curve + BT.2020 — Samsung's real curve isn't published; users can import Samsung's official .cube), Apple Log (Apple's formula, BT.2020), S-Log3/S-Gamut3.Cine, V-Log/V-Gamut, LogC3/AWG3. Gamut matrices are computed from published primaries; tone map = ACES fit (Narkowicz) × 0.6 → 18 % grey ≈ 0.41 display for all five (verified with a kotlinc test, /tmp/lut). `applyCpu` drives thumbnail previews (`ui/LutUi.kt rememberLutThumb`).
- **Filters panel:** LUT + look strength sliders, Camera Log pills, Film LUT cards with real-LUT thumbnails, Looks. **Presets panel:** 16 built-in "Cinematic" presets (`BUILTIN_PRESETS`: LUT + grain/halation/mist/bars…), applying keeps masks, curves and the Log conversion.
- **Tracker:** `SubjectTracker.Follower` = VitTrack + `Reacquirer` (anchor template, NCC search at 5 scales on a half-size frame after 4 low-confidence frames, re-init when match > 0.58); lost frames get score ≤ 0.15 so `refined()` bridges them. **Timeline** follows the playhead per display frame while playing (`withFrameNanos` + `player.currentPosition`).
- **Compositions (`ui/CompositionUi.kt`, `engine/Composition.kt`):** Guides button on the preview (rule of thirds, phi grid, golden spiral (tap again to turn), centre, diagonals + reciprocals, frame lines 2.39/2.00/1.85/16:9/4:3/1:1/9:16 with shaded outside, action/title safe) — preview only, zooms with the view. **Auto-reframe** (clip toolbar "Reframe"): `SubjectFinder` = Android `FaceDetector` (largest face) else spectral-residual saliency (OpenCV DFT) with a centre prior; presets Punch-in, Thirds L/R, Eye line, Dutch 7° (cover scale computed), Slow push-in, Pull-out, Slow pan (keyframed, Smooth), Reset; coverage clamps keep the frame filled. **Templates** (main toolbar): Trailer, Film intro, Montage, Noir, Cinematic vlog, Music video — project grade look (also onto clips that have their own grade), pacing (trim around the middle), transitions on every cut, alternating push-in/pull-out; one undo step.

## Film LUTs rebuilt + Clarity (v2.8, versionCode 20)
- Owner said the v2.7 filters destroyed detail ("no clarity, just total colours"). Film LUTs are now one engine `film(FilmSpec)` in **OKLab**: white balance/exposure in linear, monotonic S-curve on L (`sc`, slope stays within 1 ± k/2, black/white fixed), shoulder only above L 0.95, smooth Gaussian hue tweaks faded on neutrals, chroma × sat with highlight/shadow desaturation, split toning in a/b (zero at black and white), and **gamut mapping by chroma reduction** (binary search) instead of channel clipping. Checked on a frame from the owner's footage (`/tmp/lut`, kotlinc + real crop): detail kept, whites ≈ 0.98.
- **Clarity** (`GradeParams.clarity`, −1..1, channel `clarity`, in Adjust and Lens): mid-frequency local contrast in the shader from two rings of 8 taps (≈0.5 % / 1.1 % of frame height), midtone-weighted, applied as a luma ratio (no colour shift, no halos at that radius). Neighbour taps for sharpen/clarity/glow now go through `samp()` so they see the Log-converted picture too.
- Built-in presets / templates retuned: LUT + clarity + light sharpening + fine grain only (no mist/bloom by default). The old shader "Looks" row is hidden from Filters (old projects keep theirs, with a Remove pill).

## 36 templates (v2.9, versionCode 21)
- `ui/CompositionUi.kt`: `Template(name, note, grade, maxClipMs, moves: Moves, transitions, category, speed)`; `Moves` = NONE, ALTERNATE, PUSH_IN, PULL_OUT, PAN (±0.07 at 1.18× fill), DRIFT (subtle 1.06→1.10 + tiny x/y), DUTCH (±5°, cover scale from frame aspect). Empty transitions = straight cuts; `speed` < 1 = slow motion on video clips (set before pacing). 36 templates in 5 categories (Film, Trailer & action, Travel & vlog, Music & social, Mood & genre), panel = one horizontal row per category.

## 70 templates + 10 more LUTs (v3.0, versionCode 22)
- New LUTs: Blue Hour, Summer 35, Autumn, Nordic, Cross Process, Synthwave, Cyberpunk, Matte, Sepia (toned B&W via split tints on mono), High Key. 34 more templates in 6 new categories (Celebration, Fitness & sport, Brand & product, Retro & stylized, Night & neon, Nature & seasons) → 70 total, 11 rows in the panel. Previews for the owner were rendered with a kotlinc harness (/tmp/lut Main5/Main6: tsv parsed from CompositionUi.kt, LUT + bars + vignette on frames from the owner's screenshots).

## Plan: next five rounds (owner-approved, in this order)

### Round 1 — Cinematic transitions (modern only, no old-style basics)

These 15 transitions, all GPU shaders, sharp at 4K/8K:

**Camera-move**
1. Whip Pan Blur (directional motion blur, 4 directions)
2. Zoom Punch (zoom through the cut with radial blur)
3. Push / Parallax Slide (with motion blur)
4. Camera Shake Impact
5. Speed Ramp (accelerate into the cut, decelerate out, using Media3 variable `SpeedProvider`)

**Lens & light**
6. Light Leak (procedural, organic, warm)
7. Film Burn
8. Anamorphic Flare Sweep
9. Exposure Flash
10. Lens Defocus / rack focus (bokeh blur)

**Stylized**
11. Luma Fade
12. Chromatic Split (RGB split plus lens warp)
13. Glass Refraction
14. Ink / Smoke Reveal (procedural noise)
15. Iris / Shape Reveal (soft-edged)

**Controls:** duration 0.2–2 s, direction, intensity, easing, "Apply to all cuts", and "Random cinematic". Transitions show in the preview and in export, are stored on the project (a `transitions` list keyed by the cut, e.g. the id of the clip *after* the cut), and support undo. **UI:** a small square marker between clips on the timeline; tap it to open the transitions panel (see the Transitions board on the canvas, and update it to these 15).

**Implementation approach (verify against Media3 1.11.1 sources; github.com/androidx/media is reachable):**
- *Phase A, no overlap (keeps timeline length):* split each transition into an "out" half on the last T/2 of clip A and an "in" half on the first T/2 of clip B. Implement as one time-aware `CineTransitionEffect` (a GlEffect) per clip that knows its clip-local time windows. Works for: whip, zoom punch, shake, flash, film burn, light leak, flare, defocus, chromatic split, glass, speed ramp.
- *Phase B, true overlap:* push / slide, luma fade, ink reveal, iris. Use A/B-roll: two video sequences with alternating clips, overlapping by T, combined with `DefaultVideoCompositor` plus a `VideoCompositorSettings` whose per-frame `OverlaySettings` drive alpha, scale and position. Shape reveals: the incoming clip's effect writes an alpha mask (luma / noise / iris), which the compositor blends. CompositionPlayer needs a video graph factory with `supportsMultipleInputs()` for more than one sequence; check this works for preview and Transformer export. If overlap proves unreliable, fall back to Phase A versions of these (e.g. a luma fade through a black frame).

### Round 2 — Masking + advanced colour
- Masks: Radial, Linear, Mirror, Rectangle (and maybe Sky / luma-range), with feather, invert, multiple masks per clip, and on-preview handles (drag, pinch, rotate). Each mask has its own exposure, contrast, temperature, tint, saturation and sharpness/blur. Done in `CineGradeEffect` with mask uniforms (up to 4 masks).
- Colour:
  - curves (Master / R / G / B, a 256-entry 1D LUT texture) with an editable spline UI
  - a histogram and waveform scope (downscaled preview readback)
  - a LUT strength slider
  - saved grade presets (JSON), plus copy / paste grade between clips

### Round 3 — Keyframes
- A ◆ keyframe button next to every adjustable value (grade, masks, transform, volume). A keyframe lane on the selected clip, with jump to previous / next keyframe.
- Clip transform (position, scale, rotation, crop) with keyframes, for Ken Burns moves. Use Media3 `MatrixTransformation` (time-aware).
- Easing: Linear, Ease in, Ease out, Smooth (cubic Bézier), Hold. The effects evaluate keyframes from `presentationTimeUs`.

### Rounds 4–5 — Video stabilization
- "Analyze clip" runs on a background thread with progress:
  1. decode downscaled frames with MediaCodec
  2. track features with OpenCV (Maven Central `org.opencv:opencv` 4.x, arm64 only to limit size): `goodFeaturesToTrack`, LK optical flow, then `estimateAffinePartial2D`
  3. build a cumulative trajectory, then smooth it (Gaussian or L1-optimal)
- Save per-frame correction transforms in the project (a sidecar file). Apply them with a time-aware matrix effect, plus a crop-zoom to hide the edges.
- Modes: Smooth (strength slider), Locked (tripod), and a crop amount. Also rolling-shutter-aware smoothing if feasible. Must work in preview and in 4K/8K export.

### Later (owner's backlog, not now)
Text & titles, auto captions (on-device Whisper), AI background removal (on-device segmentation), motion tracking. The owner plans to add one heavy feature per week. Also proposed and unconfirmed: a "My PC" ACE-Step engine, and offline phone SFX.

## How to work a round
1. Read only the files you need.
2. Implement, then bump the version.
3. Commit (end commit messages with the session attribution lines) and push to `main`.
4. Watch the Actions run and fix errors until it's green.
5. Send the owner the release link (or the APK via SendUserFile) with a short "what's new / how to use". The release asset is `Amarudu.apk`.

## Stability + colour-fidelity round (v3.1, versionCode 23)
Owner report: crashes/freezes/errors; templates & filters "disturb the original video"; quality loss.
- **CrashLog.kt**: uncaught-exception handler → filesDir/diag/crash.txt; main-thread watchdog (4 s) → freeze.txt with main stack; 300-line ring log. On next launch a dialog offers "Share report" (ACTION_SEND). Player and export errors are logged. Ask the owner to share reports.
- **Freeze fix**: LutLibrary no longer uses a global @Synchronized lock (GL thread was blocked behind thumbnail bakes, and 65³ Log LUTs baked on the GL thread). ConcurrentHashMap + computeIfAbsent; `getReady()` for the live preview (never blocks; bakes on "lut-bake" thread, `onReady` → redraw); export snapshot (`holder.realtime=false`) uses blocking `get()`. Project LUTs are prewarmed on composition build.
- ~~16-bit intermediates in SDR~~ REVERTED in v3.2: Media3 uses a GLES2 context for SDR, RGBA16F textures fail → ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED on every frame. Never enable high precision when useHdr=false.
- **Templates**: "Keep my colours" (default) vs "Use template colours" pills; keep = only bars change, no grade. Camera moves gentler (push 1.07×, pan 1.08×, drift 1.03–1.05×, tilt 3°) → less upscaling softness.
- **Filters**: picking a film LUT starts at 70 %; presets at 70 % with clarity ≤0.15, sharpen ≤0.06, grain ≤0.04. Film LUTs have skin protection (OKLab hue ≈58° ±17°: 80 % less hue/sat change, 60 % less tint).

## v3.2 (versionCode 24) hotfix
- Reverted SDR float textures (see above) — fixed "Preview problem: VIDEO_FRAME_PROCESSING_FAILED".
- onPlayerError: auto-recovers once per 15 s (stop + rebuild at same position); otherwise the message shows the root cause class + message.

## v3.3 (versionCode 25): playback, seeking, performance, template frame
- Seeking bug: the 40 ms position loop overwrote positionMs with the player's stale position after a seek (scrubbing mode), so the playhead jumped back to the start. Now `seekTarget`/`seekAt` keep the user's position until the player catches up (≤1.5 s); scrub end does a final exact seek; play re-seeks if the player and the UI disagree; seek on an IDLE player rebuilds.
- Stall watchdog: playing but the clock still for 2 s → CrashLog.stall (stacks of GL/codec/player threads → stall.txt), then seekTo(cur); a second stall within 8 s → full rebuild + play. Player errors → error.txt and auto-recover at lastGoodPos (resumes playing).
- Error dialog has "Share report" (error/stall/crash/freeze reports via ACTION_SEND).
- Perf: Timeline no longer reads vm.positionMs in composition (snapshotFlow) — it was recomposing the whole timeline 25×/s during playback. ClipTransform `uFast` (preview): max 4 taps when downscaling 4K/8K (export keeps 16).
- Templates: bars only with the new "Cinema bars" pill (default "Keep my frame"), so 16:9 etc. stay as they are.

## v3.4 (versionCode 26): templates apply in place + Sunny & vivid
- Owner: templates "randomly apply somewhere between the video" — cause: pacing trimmed every long clip to its middle (maxClipMs). Templates now NEVER trim or re-time footage (maxClipMs/speed ignored). Scope pills: "This clip" (default: selected main-track clip, else clip under playhead) / "Whole video" (project grade + transitions).
- Owner finds the old templates outdated; wants colourful, sunny, shiny. 12 new film LUTs `vivid.*` (Sunkissed, Tropical, Golden Glow, Vivid Pop, Mediterranean, Sunset Fire, Bright & Airy, Citrus, Candy, Peach Glow, Ocean Blue, Sunshine HDR) with skin protection; 12 templates in new first category "Sunny & vivid" (no grain, clarity ≤0.1, bloom/halation for shine).
- Colour pill default is now "Template colours" (owner wants colour). Template cards show the look on the project's own frame (rememberLutThumb).

## v3.5 (versionCode 27): template effects visible again
- Owner: "I don't see any effects" with single-clip templates. Now "This clip" also sets the template's transitions into and out of the clip; speed (slow-mo) restored (no trimming, in/out kept); moves stronger (alternate/push/pull 1.10–1.11×, pan 1.12× ±4.5 %, drift 1.05→1.09, dutch 4°); sunny bloom = 0.08 + 1.6×, halation ×1.5, vignette 0.1. Beach Escape / Sunset Chaser / Peach Dream at 0.75× speed.
- Template effects (TemplateFx.effects()) list moves/transitions/slow-mo/glow on each card and in the confirmation message.
- **Adjust after applying** (owner request): VM keeps `appliedTemplate` (template, target, base project, TemplateTweak). Templates panel shows an "Adjust · name" card: Colour, Camera move (0–200 %), Speed, Glow, Halation, Mist, Vignette, Grain, Transition type (template's / none / 10 types), Transition length, bars. `tuneTemplate` rebuilds from the base project with `commit(undoable=false)` → one undo still returns to before the template. Any other undoable commit or undo clears tuning.

## v3.6 (versionCode 28): HDR looks + visible moves
- Owner screenshot (HDR project): template cards (SDR thumbnail) showed blue sky, preview showed pink-white washed sky and glow halos. Cause: in HDR, display-encoded values exceed 1 (sky ≈1.5–2) → LUT/look clamp to white + highlight tint; bloom summed unbounded HDR highlights. Fix in CineGrade: `hdrIn()` compresses the brightest channel with a knee (0.75 → 1, hue kept) before look/LUT, then expands back by the same ratio; glow taps go through hdrIn too. SDR unchanged.
- No visible camera move on a 33 s clip (10 % over the whole clip). Moves now ping-pong every ~5 s (keys at len·j/beats).
- v3.7 (versionCode 29): curves also go through hdrIn (per-channel clamp at 1 shifted HDR highlight hues). HDR test harness: /tmp/glcheck/hdr.js renders the real FRAGMENT_SHADER on a synthetic HDR frame (SRC env = png; LUT atlases dumped by /tmp/lut/Dump.kt to /tmp/hdrt/<id>.bin); compare old vs new. Verified: v3.5 washed sky/building to white, fixed keeps detail and matches SDR look.

## v3.8 (versionCode 30): full option audit, glow, opening/ending transitions, proxies, toolbar
- Audit: all 71 CineGrade uniforms are set; every GradeParams field reaches the shader. Render test of every effect at strong values, SDR + HDR, on two real frames (/tmp/hdrt/fx.py, uses /tmp/glcheck/hdr.js with env U=json uniforms): all respond, no crush/blow-out — EXCEPT bloom/halation (≈0 change). Fixed: glow taps wider (0.009/0.024), soft threshold smoothstep(0.22,0.9,l)·l, bloom screen-ish ×2.6, halation from edge = luma(glow) − 0.25·luma(d), ×4. Verified visually (glow.jpg).
- Main toolbar now has clip tools (Speed, Trim, Volume, Stabilize, Crop, Reframe, Transform, Keyframes) acting on the clip under the playhead (`selectClipAtPlayhead`) + "Smooth play".
- Opening / ending transitions: Project.intro / outro (Transition with clipId "@intro"/"@outro"); planner adds them as the incoming half of clip 0 / outgoing half of the last clip (full duration ≤45 % of the clip). Timeline markers at both ends; Transitions button picks nearest of start / cuts / end. Templates set intro/outro when applied to the first/last clip or whole video.
- Editing proxies (engine/Proxies.kt): 1080p short side, ≤60 fps (FrameDropEffect), HEVC 14 Mb/s, AAC, HDR kept; filesDir/proxies/p_<hash>.mp4. Made automatically for fps>62 or >9 MP clips on import/open, for all clips after a repeated preview error, or via "Smooth play". Preview uses proxies (CompositionFactory proxyOf); export always originals. Import logs track formats (MediaExtractor) to CrashLog for DJI/Blackmagic diagnosis.
- Owner asked next: cinematic "movie vibe" moments — opening shots, interval shots, ending shots, camera moves. Not built yet; design to be shown first.

## v3.9 (versionCode 31): no auto transitions; opening / interval / ending shots
- Owner: templates must NOT add transitions (the Beach Escape intro light leak showed as a pink/orange smear at 0:00). Templates now default transitionType "none" and never touch intro/outro or existing transitions; Adjust offers None / Template's / 10 types.
- New Shots (ui/CompositionUi.kt SHOTS, ShotsSection at top of Templates panel): 8 openings, 5 intervals, 6 endings. Each is keyframes over a window (seconds) at the start (opening/interval) or end (ending) of the playhead/selected clip, on exposure (fade from/to black or white), new "bars" grade channel (letterbox slit 60 ↔ 2.39 / frame aspect), saturation, bloom, mist, temperature, tx.scale/x/y. `applyShot` keeps keys outside the window, anchors the clip's own value at the window edge, lands on the clip's value (no jumps).

## NEXT (owner report from 3.8, to do next session)
Preview error report: `IllegalStateException: Source not found` at DefaultAudioMixer.getSourceById ← AudioGraph.feedMixerFromInput ← PlaybackAudioGraphWrapper (CompositionPlayer audio path). Clip: IMG_6801, iPhone Dolby Vision 8.4 (video/dolby-vision + hevc tr=7 HLG), 3840x2160 59.97 fps, AAC; clip at 0.75× speed (Beach Escape template), with template intro light-leak. Suspects: SpeedParameters (shouldMaintainPitch) on the audio of a speed-changed item in CompositionPlayer, or the audio source being removed on seek/rebuild while input is still queued. Try: preview with speed-changed clips' audio via SpeedChangingAudioProcessor/pitch off, or drop audio for speed ≠ 1 in preview only; reproduce by applying 0.75× to a DV clip and seeking during playback. Also still pending: owner wants "movie vibe" design review of the shots (v3.9 shipped them untested on device).

## v4.0 (versionCode 32): playback fix — Media3 audio mixer bug
- Root cause of the owner's "playback doesn't work" report: Media3 1.11.1 AudioGraph.feedMixer() calls mixer.queueInput() for inputs whose mixer source was already removed (ended, not yet released) → DefaultAudioMixer "IllegalStateException: Source not found" → player error. Most likely with speed-changed clips (audio ends before video).
- engine/SafeAudioMixer.kt wraps DefaultAudioMixer: queueInput/removeSource/setSourceVolume on a missing source are dropped. Installed on CompositionPlayer (setAudioMixerFactory), export Transformer and proxy Transformer. Remove when Media3 fixes it.
- v4.1 (versionCode 33): "playback freezes after any edit". Cause: the v3.3 stall watchdog treated post-edit re-preparation (BUFFERING, clock still for >2 s on 4K HDR) as a stall and seek/rebuilt, restarting preparation → loop. Watchdog now only when player.isPlaying && STATE_READY, ≥5 s after a rebuild (lastRebuildAt) and ≥3 s after a seek, 3 s threshold.
- Second report (from 3.9, pre-fix): same "Source not found" with DJI_20261209_160959_405_video — 3840x2160 HEVC ~19 fps, tr=3 (SDR), NO audio track. So the trigger also includes clips without audio (Media3 generates silence for them in an A+V sequence). SafeAudioMixer (v4.0+) covers it; if it recurs, consider building no-audio clips' sequences without silent audio.

## v4.2 (versionCode 34): audit fixes
- RULE: never RENDER into RGBA16F unless useHdr (SDR context can't; v3.1 proved it). Sampling 16F textures (LUT atlas, curves) is fine. Fixed: CineGrade blur pyramid/tmp (masked lens blur) now 8-bit in SDR with gamma-encoded storage (DOWN_SHADER uEnc at level 2; main shader decodes with pow 2.2 when uHdr<0.5). Overlays srcA/srcB targets now useHdr (were always float → PiP/green screen would break SDR preview).
- Saves run on Dispatchers.IO.limitedParallelism(1) (ordered; an older snapshot can't overwrite a newer one).
- Shots: "bars" track gets no end anchor (reveal holds scope instead of sliding through pillarbox values); Letterbox close starts from no bars (frame aspect) instead of putting scope bars on the whole clip.
- Checked OK: all GL programs/textures released; player released in onCleared; project save atomic; no main-thread file/bitmap IO; only PlaybackRow/open panels recompose on playhead; shaders compile (FRAGMENT, DOWN, BLUR).

## v4.3 (versionCode 35): visible template moves
- Owner: "no camera movements or effects in the templates". Verified the chain (ClipTransformEffect always added; transformAt animates tx tracks; Media3 passes composition time to effects: TransformerUtil.getOffsetToCompositionTimeUs) — moves were applied but too subtle (≈10 %/5 s) and nothing played after applying. Now: beats every ~3.5 s, alternate/push/pull 1.14–1.15×, pan 1.16× ±6.5 %, drift 1.06→1.13; applying a template or shot seeks to the clip (ending shot: 1 s before) and plays.
- Open question to owner: which visible in-clip effects to add (light leaks, flares, dust/grain, shake, flash pops…) — design first.
- v4.4 (versionCode 36): owner asked to remove the old templates — the 70 pre-Sunny templates and their categories are deleted; only the 12 "Sunny & vivid" remain (plus Shots). Their LUTs stay in Filters.
- v4.5 (versionCode 37): owner wants the moves as first shipped (v3.5): ONE continuous move over the whole clip (beats = 1, no ping-pong wobble), keeping v4.3 strengths (push/pull 1.15, alternate 1.14, pan 1.16 ±6.5 %, drift 1.06→1.13).

## v4.6 (versionCode 38): anamorphic flare (from the Envato "Cinematic Effect" pack)
- Placed anamorphic flare in CineGrade (uAna, uAnaTint blue/white/amber, uFlarePos): thin horizontal line (2.2 px @1080) + wide line, hot core, warm halo, 3 ghosts mirrored through centre; screen blend. GradeParams anamorphic/anaTint/flareX/flareY (keyframable, so it can follow the sun). Effects panel: "Anamorphic flare on the brightest light" → placeFlareOnBrightest() (brightest 3x3 block of a 32x18 grid of the filmstrip thumb at the playhead).
- Auto "Night light streaks" (lightStreaks): EXTRACT (quarter size 4x4 box, highlights ≥0.965 that beat a 12+12-tap ring ×2.6, sqrt-encoded) → 3 STREAK passes (reach 1/5/24 texels, exp falloff uFall 0.14, R = smear×1.9, G = flat row coverage) → main: max(R − 7.5·G, 0)·uAnaGain(300). Reliable on night/point lights; daytime SDR clipped skies can't be told from lamps, hence the placed flare is the main tool. Test harness: /tmp/glcheck/ana.js (runs the passes), frames /tmp/hdrt/{runner,bench,lamp,night}.png.
- 4 "Anamorphic" templates (Blue / Gold / Night / Epic): 2.39 bars on by default, grain, halation, film LUT 80 %, flare auto-placed, slow moves.
- Owner next: "the very best top premium color grading templates".

## v4.7 (versionCode 39): premium grades
- FilmSpec.density (subtractive print density: L *= 1 − d·0.42·min(C/0.22,1)·(1−0.6·skin), highlights spared) — rich film colour instead of bright digital saturation.
- 12 "Premium" film LUTs pro.* (Kodak 2383 Print, Eterna Soft, Blockbuster, Tungsten 500T, Amber Haze, Desert Planet, Crimson Noir, Thriller Green, Nordic Silver, Portra Warm, Clean Commercial, Moonlight) + 12 "Premium grades" templates (LUT 100 %, light grain/halation/vignette, gentle moves) as the first Templates category. Preview: /tmp/lut/Main8.kt with PFX=pro.

## v4.8 (versionCode 40): real film LUTs (owner didn't trust the procedural looks)
- 20 professional film-emulation LUTs bundled from github.com/cyangraphics/clut (CC BY-SA 4.0 — attribution shown in Filters): Pat David film stocks (Portra 160 VC/NC/400/800, Fuji 400H/160C/Reala/Superia, Velvia 50, Provia 100F, Astia 100F, Kodachrome 64, Ektachrome VS, Sunny Rich, Tri-X, HP5) and Juan Melara cinema prints (Kodak 2383/2393, Fuji 3510/3513 constlmap). Prints expect Cineon log: baked as display^2.2·0.8 → Cineon (685/300, black 95) → print LUT (tested exposures 0.5/0.8/1.0; 0.8 best). Stored as 512×512 HaldCLUT PNGs (64³) in assets/luts/film.*.png (3.4 MB); LutLibrary.REAL + loadHald (assets set in EditorViewModel init). Bake script: /tmp/cl/bake.py.
- Filters: new "Real film" row (default 100 %). Premium grades templates now use the real LUTs (12); Anamorphic Blue/Gold use Kodak 2383 / Portra 800.

## v4.9 (versionCode 41): crash fix — mixing HDR and SDR clips
- Owner report: VideoFrameProcessingException ← IllegalArgumentException in DefaultVideoFrameProcessor.checkColors (line 1237: HDR/SDR mismatch without supported tone mapping) right after importing an SDR clip (IMG_3985, tr=3) into a project that had only an HLG clip (IMG_6777, tr=7). hdrMode() correctly switched to TONE_MAP, but a CompositionPlayer keeps the output colour it was first prepared with → SDR input into the HDR output pipeline.
- Fix: `player` is now a replaceable mutableState; rebuild() recreates the CompositionPlayer (same listener, SafeAudioMixer) whenever hdrMode changes (playerHdrMode). PreviewArea's AndroidView `update` re-binds PlayerView.player. Listener is attached in the init block after its declaration (initialiser order!).

## v5.0 (versionCode 42): owner's Shutterstock LUT pack
- 13 Shutterstock free LUTs (33³ .cube, Photon) from the owner's download, bundled as-is in assets/luts/ss.*.cube (13 MB raw text; repo is private, personal use). LutLibrary.SHUTTERSTOCK, loaded with CubeLut.parse; Filters row "Shutterstock", default 80 %.

## v5.1 (versionCode 43): LUT loading fix
- Bug: get() routed every id starting with "film." to the bundled-Hald loader, but 9 generated looks (and the built-in presets) also use "film.*" ids (film.print, film.portrait, film.vivid…) → they failed silently. Bundled LUTs are now routed by membership in REAL / SHUTTERSTOCK, never by prefix. Load failures go to CrashLog ("lut") and LutLibrary.onLoadError → a message to the user (no more silent nulls).
- Owner reports "Real film and Shutterstock not working": APK contains all 33 assets, CubeLut.parse reads the ss files on JVM, Hald layout verified by the Python previews; if still failing on device, the new message/report will name the cause.

## v5.2 (versionCode 44): missing media
- Owner's project referenced a video deleted from the gallery (content://media/external/video/media/164961) → "Source error / FileNotFoundException" on every open. Now open() runs checkMissing(): every clip/overlay/audio uri is probed (openFileDescriptor); missing ones go to `missingUris`, are left out by `playable(p)` in rebuild() and export (not deleted from the project), and the user gets a message naming them. A FileNotFoundException player error re-runs the check and rebuilds.

## v5.3 (versionCode 45): camera angles (incl. back shots)
- Owner wants "camera angles" from one take, including back shots (filmed from behind — no face). SubjectFinder: face → NEW people() (OpenCV HOG default people SVM, frame upscaled to 1280 w, weight > 0.35, head = top 1/7 of the de-padded body box, h = head height) → saliency. Verified on the runner frame (side-on, weight 2.0); the seated bench frame is weak (0.23) and falls to the face path.
- Reframe panel renamed "Camera angles" (toolbar "Angles"); new presets Medium / Close-up / Extreme close-up / Behind the shoulder: zoom so the head is 0.22 / 0.40 / 0.75 / 0.30 of the frame height (clamped), head on the upper third; Behind keeps the person on their current side third. Low/high angle were tried (homography tilt) and dropped: they look fake from a 2D frame.

## v5.4 (versionCode 46): Hollywood two-shot transitions
- Owner: transitions looked basic / TikTok-ish; wants "Hollywood level" only.
- Root cause: every old transition ran on one clip at a time, so the two shots were never on screen together (they only hid the cut behind blur/flash).
- New `engine/CrossTransitionEffect.kt` (after the grade, before overlays): inside the window it decodes the OTHER shot via `OverlaySources.getMedia` (key "x|clipId"; proxy in preview), frames it with ClipTransformProgram + its transform/stab, grades it with its own CineGradeShaderProgram, then blends per pixel in linear light.
- Overlap like an NLE: outgoing tail shows the next shot's frames from BEFORE its in-point; incoming head shows the previous shot's frames AFTER its out-point (handles). No handle → holds edge frame. Intro/outro blend with black. Timeline length unchanged. Decoders are pre-warmed 1.2 s before the window.
- `TransitionPlanner.planCross` + `CrossPlan/CrossSide/CrossOther`; easing via `crossEase` (symmetric S-curves).
- Visible set (CAT_FILM): Film Dissolve (Film/Soft), Dip to Black/White, Luma Dissolve (Highlights/Shadows), Focus Dissolve, Light Dissolve (Warm/Neutral), Flare Wipe, Seamless Whip, Seamless Push (In/Out), Soft Wipe. Old 15 types are `hidden` (still render for saved projects; shown only if a cut already uses one). "Random" renamed "Mix of cinematic" and pool = Hollywood set.
- Tested headless (/tmp/xt/xt.js renders BLEND on owner frames).

## v5.5 (versionCode 47): Hollywood scene templates
- New first template category `HOLLYWOOD` = "Hollywood scenes" (12): Blockbuster, Desert Epic, Night Thriller, Neon Night, Golden Drama, Romance (1.85), War Gritty, Sci-Fi Cold, Period Classic (1.85), Noir, Moonlight (day-for-night), Hero Slow-Mo (0.5x).
- `scene()` helper builds full GradeParams (LUT + exposure/highlight recovery/temp/tint/sat/split-tone + texture + bars). Tuned with the real CineGrade shader on owner frames (/tmp/hw/t.py → /tmp/glcheck/ana.js; ana.js fixed: LUT atlas was unbound by streak FBO textures). LUT bins: /tmp/lut2/d2.jar (DumpKt) for procedural, Hald→bin python for film.*.
- buildTemplate.lookOnto now also copies exposure/highlights/temp/tint/sat/split-tone (scaled by look strength), chromatic, lightStreaks.
- New `Moves.HANDHELD`: smooth random x/y/roll keyframes every ~450 ms, 5–7% cover zoom, seeded by clip id.
- Bars default ON for Hollywood scenes (template's own aspect). Template transitions (only used if picked in Adjust) now reference the Hollywood transition set, incl. Sunny & vivid.

## v5.6 (versionCode 48): audio crossfades + smooth slow motion
- `engine/CrossAudio.kt`: equal-power audio crossfade for two-shot transitions using handles (mirrors video). Main clip envelope (GainProcessor) + one extra audio-only sequence holding tails (after out-point, under next shot) and pre-rolls (before in-point, under previous shot), gaps between. No handle → that side fades fully on its own clip. Intro/outro fade from/to silence. CrossOther.hasAudioTail tells the incoming side whether the previous tail exists. ASSUMPTION: GainProcessor positions are in output (post-speed) time.
- `engine/SmoothMotionEffect.kt`: custom GlShaderProgram (NOT BaseGlShaderProgram) that outputs factor-1 interpolated frames per input. Grey 640-px readback → OpenCV DISOpticalFlow (both directions) → Super-SloMo linear flow approx (Ft0, Ft1) packed 16-bit into an RGBA8 texture (2 texels/pixel, manual bilinear) → GPU bidirectional warp with occlusion lean. One input in flight; pool of 2 output textures; outputs pumped on releaseOutputFrame; EOS deferred until drained. First effect in the chain. factorFor(fps,speed) = ceil(60/(fps*speed)) clamp 1..6. Skipped for images and speed ramps.
- VideoClip.smoothSlowMo (default true), toggle in Speed panel.
- Synthetic test: pan+ball, interp PSNR 27.5 dB vs 17.2 dup frame.
- NEXT (owner): toolbar is congested (26 items in one row) → proposed grouping into tabs (Edit / Cinematic / Colour / Audio); mockup shown, awaiting approval.

## v5.7 (versionCode 49): Floating dock toolbar (owner picked style 1 of 8 mockups)
- Main toolbar and the selected-clip toolbar are now `FloatingDock`: a card (#121212, hairline, r22) with the active section's tools in rows of 4 (round 40dp tiles), above a floating pill dock (#161616) of section icons; active = white circle. Section remembered per toolbar (rememberSaveable).
- Main sections: Edit / Frame / Cinematic / Colour / Audio. Clip sections: Edit / Frame / Look / Colour (clip header + Done inside the card).
- Toolbar area height DOCK_H = 246dp (was 152), black background so the card/dock float. Overlay and audio toolbars still use the old ToolRow.
- Mockups: /tmp/ui/gen.py, gen2.py (playwright screenshots).

## v5.8 (versionCode 50): colour tools edit the right clip; wheel taps
- Owner: "wheels are not working". Cause: templates (default "This clip") give the clip its own grade; main-toolbar colour tools edited the project ("All clips") grade, which a clip with its own grade ignores. Fix: `selectGradeTargetAtPlayhead()` — main-toolbar Cinematic/Colour tools select the playhead clip first when it has its own grade.
- ColorWheel: tap now moves the puck (awaitEachGesture), not only drag after touch slop.

## v5.9 (versionCode 51): Photo editing section
- Home → "Edit a photo" (OpenDocument image/*, persistable permission) → `createPhotoProject` → Project(isPhoto=true) with one image clip. MainActivity routes isPhoto projects to `ui/PhotoEditorScreen.kt`.
- `engine/PhotoRenderer.kt`: ImageDecoder (JPEG/HEIC/PNG/WebP/AVIF/GIF/BMP/DNG, EXIF rotation, sRGB target, F16 kept for 10-bit) → own EGL (ES3) context on "photo-gl" thread → flip into GL orientation → CineGradeShaderProgram(clipId, drawBars) → flip back → readPixels → ARGB_8888. Max side 8192 (50 MP). Save to Pictures/Amarudu as JPEG 98 / PNG / WebP lossless; Ultra HDR gain map re-attached for JPEG (API 34+).
- Photo projects never build a Media3 player: rebuild() just syncs the holder and bumps `photoDirty`; commit() always calls rebuild for photos; redraw() bumps photoDirty. Preview re-renders at 2048 px on photoDirty. Hold photo = original.
- Photo dock: Looks (film looks from TEMPLATES grades via applyPhotoLook, Film & LUTs, Presets), Light (Adjust, Curves), Colour (Wheels, HSL), Effects (Effects, Lens, Bars). Masks/crop not in photo mode yet.
- FloatingDock/Sec/ToolItem/DOCK_H made internal for reuse.

## v5.9.1 (versionCode 52): fast photo preview
- Owner: photo editor too slow. Cause: every edit created a new CineGradeShaderProgram (huge shader compile), re-uploaded, read back 2048² pixels into a Bitmap and re-uploaded it to Compose; requests queued.
- Now `PhotoRenderer.Live`: own EGL (ES3, config kept) with a TextureView window surface; photo uploaded once (1600 px), program kept alive with the LIVE vm.holder; each edit → coalesced requestRender() → grade into FBO → fitted blit to the window → swap. Hold = showOriginal. Save still uses renderBlocking (full res, snapshot holder) on the same GL thread.

## v6.0 (versionCode 53): Lightroom-style masking, stage 1 (photos + shader for both)
- MaskType adds COLOR(6) and raster types SUBJECT(7) OBJECT(8) PEOPLE(9) BRUSH(10) AISKY(11) (`isRaster` = id>=7, `hasShape` = draggable shapes). Mask adds raster/rasterVer, name ("Background" = inverted SUBJECT), colorHue/colorSat/colorTol (colour range qualifier on any mask), and ONE second part: partMode (1 add, 2 subtract), partType/geometry/invert/partRaster.
- Shader: `shapeW` + `colorQ` + new `maskW(A,B,C,F,r, PA,PB,PC,pr, uv,d)`. Rasters: uMaskTex (main) and uMaskTex2 (parts), RGBA 1024², one channel per slot, sampled at (uv.x, 1-uv.y). Units 6/7. `ensureRasters` repacks when any raster path/version changes. Tested Color range + subtract-radial in /tmp/glcheck/ana.js.
- `engine/AiMasks.kt`: ML Kit subject segmentation (Play services module, installModules first) incl. per-subject parts for "tap an object"; ML Kit selfie segmentation for People; Sky = HSV likelihood (blue/overcast/warm) connected to top edge, smoothed, minus subject. Coverage saved as 1024² grey PNG in filesDir/masks.
- VM: addAiMask (photos only; video → message "next update"), pickObjectAt, setAiPart, brushBegin/brushDab/brushCommit/brushEnd (auto edge = colour similarity to the dab centre on the 1024 guide), pickColor (eyedropper), preloadGuide, brush settings state.
- UI: MaskChooser (AI one-tap row for photos; Draw & range row), chips show label and +/− part, Add…/Subtract… part menu, Paint part, brush row (Paint/Erase/Auto edge/Size/Flow), Pick colour. Photo editor: "Masks" dock section; PhotoTouchLayer (brush, object tap, colour pick) or MaskOverlay(frameAspect = photo) for shapes. Hold-to-compare off while masking.
- NEXT (stage 2): AI masks in videos computed per frame in the grade pass (readback → ML Kit; preview async, export sync) + object tracking by overlap.

## v6.1 (versionCode 54): masking stage 2 — AI masks follow motion in videos
- `engine/LiveMasks.kt`: per CineGrade program instance. Slots whose mask is SUBJECT/OBJECT/PEOPLE/AISKY with raster == null are "live". Each frame: grabThumb (THUMB_SHADER → 384-wide RGBA8 FBO → readPixels, rows flipped to top-down) → ML Kit subject (shared client, `AiMasks.subjectsShared`) / selfie STREAM_MODE / OpenCV sky → N=256² coverage, temporal smoothing 0.65/0.35. OBJECT: first frame = subject under the tap (mask cx/cy), then the subject with best IoU vs last frame; lost → keep last.
- Preview (holder.realtime): async on "live-masks" thread, newest result used; holder.onLiveMask → VM redraw. Export: synchronous per frame.
- Shader: uLiveTex (unit 8) + uLiveSel vec4 → R = mix(R, live, sel). ensureRasters ignores AI masks without a file.
- ParamsHolder.appContext (copied in snapshot) + onLiveMask.
- Video UI: AI row ("AI · follows motion") in MaskChooser; Object = tap on the video preview (PhotoTouchLayer reused, now internal); Brush on video (no auto edge: no guide picture).

## v6.2 (versionCode 55): Cinematic focus + Hollywood speed ramps
- Cinematic focus (Tool.FOCUS, FocusPanel; in Cinematic / Look / photo Effects): a mask named FOCUS_NAME = inverted SUBJECT/PEOPLE/OBJECT with sharpness = -blur (uses the existing masked lens-blur pyramid). Videos: live AI mask follows the subject. f/2.8 / f/1.8 / f/1.2 presets. Object = tap (pendingFocusBlur).
- Speed ramps: VideoClip.rampPreset (1-based in TransitionPlanner.RAMP_PRESETS: Hero, Impact, Dramatic, Bullet time, Slow finish). presetSegments: equal timeline slices, factors normalised to mean 1 → clip length unchanged; goes through existing rampSegments/rampSpeedProvider/ClipTiming.withRamp.
- Smooth motion now also runs with ramps (factor from min speed) and inserts per-pair steps = ceil(gap/16.7 ms) (none where the ramp runs fast).
- TODO: rack focus (focus pull between two subjects over time), halo-free masked blur.

## v6.2.1 (versionCode 56): quiet player shutdown errors
- Owner report (from 5.3): "error from player 0" when moving a clip (CompositionPlayer.setComposition releases old sequence players, which emit an error) → auto-recover / error dialog; and "InternalPlayer release timeout" in onCleared.
- Fix: flags `settingComposition` (errors during setComposition are swallowed; prepare() again if the player ended in error) and `releasing` (onCleared: no reports; stop()+release() in runCatching).

## v6.2.2 (versionCode 57): crash on launch — safe report screen
- Owner: app closes on open. Crash happens before the report dialog can show.
- `AmaruduApp` (manifest android:name) installs CrashLog in attachBaseContext (before content providers / library init). MainActivity: if a CRASH report is pending, shows `SafeReport` (Share / Open Amarudu) WITHOUT creating the ViewModel; onStop only saves if the VM was used.
- BuildConfigInfo.VERSION is now read from the package (was hard-coded "5.3" — earlier "5.3" reports were really newer builds).

## v6.3 (versionCode 58): rack focus, halo-free focus blur, sound design, film texture
- Halo-free: renderBlur(…, pm) — DOWN_SHADER level 2 weights taps by the focus mask (raster/live texture channel, inverted per mask.invert) and stores alpha; BLUR_SHADER blurs vec4; main shader divides rgb/alpha when uBlurPm. ensureLive/ensureRasters now run before the blur.
- Rack focus: VM.rackFocus(target) adds mask FOCUS_NAME_2 and opacity keyframes (A 1→0, B 0→1) on the playhead clip over 1.2 s; Object via tap (pendingRackMs). FocusPanel buttons (videos).
- Film texture: GradeParams.weave / flicker; shader uWeave uv offset + uFlicker gain from layered sines of time. Effects sliders "Gate weave", "Film flicker"; Period Classic + Noir use them; lookOnto copies them.
- Sound: `engine/SoundDesign.kt` — analyze() decodes clip audio → RMS/50 ms (cache by uri); activity() → timeline voice activity (−38 dBFS & 2× floor, gaps ≤ 0.5 s bridged); DuckGain provider (look-ahead 250 ms, release ~600 ms) on music items when Project.duckMusic (duckDb −12). Synthesised whoosh / hit WAVs (cache/sfx) placed with the peak on each transition cut (Project.transitionSfx 0/1/2). Every clip without a cross transition gets 12 ms declick fades. Toggles in the Audio dock section.
- NEXT: cut to the beat; restyle remaining old panels.

## v6.4 (versionCode 59): cut to the beat + matching style
- Beats: SoundDesign.decodeMono (~11 kHz) → onset strength (3-band log-energy rises, local mean removed) → tempo by autocorrelation 70–180 BPM with a soft 120-BPM prior → grid phase maximising onsets. Cached per uri.
- VM.cutToBeat(every): music = first KIND_MUSIC track; beat grid on the timeline; each clip except the last (and ramped clips) gets endMs so its cut lands on the grid beat nearest its current cut, within its available footage, ≥0.6 s. One undoable commit. Buttons: Audio dock "Cut to beat" (every 2) / "Fast beat cuts" (every beat); also in the music clip's Sound section. beatMarks stored (timeline markers not drawn yet).
- Templates panel: category tabs (Hollywood / Premium / Anamorphic / Sunny / Shots), one category at a time, one options row.
- Overlay and music toolbars → FloatingDock (Layer/Edit/Colour; Edit/Sound). No ToolbarWithHeader(items=…) left.

## v6.5 (versionCode 60): stability safety nets + Auto-edit
- Stability: SmoothMotion falls back to pass-through (`broken`) if grey readback / DIS / interpolation fails; CrossTransition holds the current shot if decoding the other shot throws (`otherBroken`). Errors logged, playback continues.
- Auto-edit (Edit dock → "Auto-edit", Tool.AUTOEDIT, AutoEditPanel): `engine/AutoEdit.kt` scores each source clip every 0.5 s (MediaMetadataRetriever 160×90: Laplacian sharpness 0.4, steadiness 0.3, exposure 0.15, colourfulness 0.15; cached by uri) and `pick()` fills beat-based slots with the best unused windows (same clip back-to-back ×0.6). VM.autoEdit(look, pace, maxSec): beat grid from SoundDesign.beats, pace patterns (calm 4/4/8, cinematic 2/4/2/2/4, fast 1/2/1/1/2 beats), new project "<name> · Auto-edit" (original untouched) with Dip intro/outro, Film Dissolve (or Seamless Whip on fast) every 4th cut, then applyTemplate(look, cinemaBars, wholeVideo).

## v6.6 (versionCode 61): export upgrades + colour match
- Export: ExportQuality.MASTER (0.8 bpp, cap 300 Mb/s); frame-rate choice (As shot / 24 / 25 / 30 / 60 via Composition effects FrameDropEffect); codec HEVC or H.264 (H.264 forces SDR); export queue — export() snapshots the project and queues behind a running export (pendingExports / exportQueue, nextExport on complete or error); the sheet can be closed while exporting ("Keep editing"), a progress chip shows under the top bar.
- Colour match (Colour dock → Match; clip Look → Match; Tool.MATCH, MatchPanel): `engine/ColorMatch.kt` stats = OKLab mean/std from 5 frames (MediaMetadataRetriever 192×108) → transfer mul/add (L ×0.7–1.4, a/b ×0.5–1.8). VideoClip.match (6 floats) + matchAmount → holder.clipMatch → shader uMatchMul/uMatchAdd/uMatchAmt applied to `lin` right after toLin (before WB/exposure/grade).

## v6.7 (versionCode 62): beat markers + snap, horizon lock, video mask gaps
- Beats: VM.refreshBeats (on every rebuild, keyed by music uri/offset/trim) fills beatMarks; Timeline Ruler draws ticks (bar = every 4th, white). Trim panel: "Snap to beat" (setClipTrimSnapped: out-point moved so the cut lands on the nearest beat within 150 ms; skips ramped clips).
- Horizon lock: StabSettings.horizonLock; StabSmoother.build cancels the full cumulative roll (oa = −ca) and raises zoom to cos+aspect·sin of the max roll (≤0.35 rad, zoom ≤1.8); translation still smoothed / fitted. Pill in Stabilize.
- Videos: AI second parts (Subject / People / Sky) live — LiveMasks slots 4..7 → uLiveTex2/uLiveSel2 mixed into R2. Brush Auto edge in videos: guide = frame under the playhead (MediaMetadataRetriever 640×360).

## v6.8 (versionCode 63): LUT export, speed ramp graph, film looks
- Export LUT (Colour sections): VM.exportLut renders a 33³ identity lattice (1089×33 bitmap) through PhotoRenderer with the grade target's params minus all spatial effects (grain, glow, flares, vignette, clarity, masks, bars); writes .cube (R fastest) to Downloads/Amarudu via MediaStore. Clip transfer (log input) and colour match stay in.
- Speed ramp graph: VideoClip.rampCurve (speed points, overrides rampPreset; hasRamp helper). TransitionPlanner.customCurve = Catmull-Rom in log speed → 16 slices; balanced() keeps the mean at 1× so length is unchanged. Speed panel: "Draw your own" pill + RampGraph (drag points, log 0.2–4×, snaps to 1×, commit on release).
- Film looks (Tool.FILM, in Look / Cinematic): stock presets (500T, 250D, 50D, 2383, Eterna, Bleach, Super 16, 800T, Double-X) = LUT + grain/halation/bloom/fade/weave; anamorphic streak presets (lightStreaks + anaTint); halation presets; gate presets (2.39 / 2.20 / 2.00 / 1.85 / 1.43 / 1.33).

## v6.9 (versionCode 64): pro colour batch (scopes, compare & stills, primaries)
- Owner picked (Dec 24): ALL pro colour (scopes, pro grade, split/stills, HDR & ACES); Sky replacement, Depth camera moves, Atmosphere FX; Cinematic titles, Keyframe graph editor, Multicam sync, Trailer builder; Trailer sound kit. Plan: batch 2 = titles + trailer sound kit + trailer builder; batch 3 = atmosphere FX + keyframe graph + multicam; batch 4 = sky replacement + depth moves + HDR/ACES.
- Scopes already existed (PixelCopy → engine/Scopes.kt, ScopeOverlay top-left of preview, ScopeButton cycles). New "Scopes" panel (Tool.SCOPES, ui/ProColorPanels.kt) picks the mode directly (vm.setScopeMode), plus false colour, split compare and stills. CineGradeShaderProgram(scopes = true for main clips) → feedScopes(): GLES30 blit of the output FBO for Grab still only.
- False colour + split view in shader (uFalse, uSplit/uSplitSrc/uRefTex unit 10), preview only. Stills: holder.stillSink grabs a full graded frame (≤1920 wide) → filesDir/stills/*.jpg; tap to compare (left = still).
- Pro grade (Tool.PRIMARIES): GradeParams lift/gamma/gain/offset (R,G,B,master), printer (points, 12 = 1 stop, folded into the linear gain), lumSat (5 pts). Shader: primaries after contrast, lum-vs-sat after saturation. Hue curves = graph UI over hslHue/Sat/Lum.

## v7.0 (versionCode 65): batch 2 — cinematic titles, trailer sound kit, trailer builder
- engine/Titles.kt: titles rendered as transparent 3840-wide PNGs (filesDir/titles) → image overlay (VideoClip file:// uri, autoFill=false) with fade anim (OverlayAnim 1) + slow push (tx.scale key 1→1.045). Styles: Feature, Epic serif, Trailer card, Opening credit, Chapter, Location (mono), Lower third, Minimal, End credits (tall PNG 2400 wide; scale = height in frame heights; tx.y keys 0.5+h/2 → −(0.5+h/2)). Lower text kept inside the 2.39 area. ImageSource decode cap raised 4096 → 8192.
- engine/TrailerSounds.kt: synthesised 48 kHz stereo WAVs (filesDir/trailer): braam, boom, impact, sub drop, riser (ends at playhead), reverse swell (ends at playhead), whoosh, ticking clock, 40 s drone bed. Schroeder reverb. VM.addTrailerSound places them (KIND_SFX).
- VM.buildTrailer: new project "· Trailer": black PNG clips as cards (neutral grade) with Trailer-card overlays, act 1 (2.6 s shots, dissolves) → boom card → act 2 (1.5 s) → impact card → montage (0.75 s) under riser + ticking → braam/sub drop on the Feature title → end card. Score = project music if any, else drone bed. Shots chosen with AutoEdit.score/pick.
- UI: ui/TitlesUi.kt (TitlesPanel with live preview, TrailerSoundsPanel, TrailerPanel). Main toolbar: Cinematic → Titles, Trailer; Audio → Trailer sounds.

## v7.1 (versionCode 66): batch 3 — atmosphere FX, keyframe graph editor, multicam
- Atmosphere: GradeParams rain/snow/dust/embers/fog/leak; CineGrade shader atmosphere() (procedural cells / fbm, uTime from pts) applied right after the exposure stage so the grade sits on top. Panel (Tool.ATMOSPHERE, Cinematic main + clip Look): sliders + Day for night / Storm / Blizzard / Battlefield presets.
- Graph editor: KeyframesPanel header "Graph" toggles ui/GraphEditor.kt: value-over-time curve (sampled with valueAt), drag keys in time + value (VM.editKey), drag Bézier handles of the selected segment (VM.setKeyHandlesLive → Ease.CUSTOM), ease presets (Easy ease, Cinematic, Strong, In, Out, Overshoot) for one key or the whole track.
- Multicam: engine/Multicam.kt (onset envelope 200 Hz from SoundDesign.decodeMono (now public) → FFT cross-correlation, confidence = peak / 2nd peak). VM.createMulticam → new project with Project.multicam (McAngle offsets), main track from the sound camera (fills with other angles where it has no footage), clip volumes 0, the sound camera as one continuous KIND_VIDEO audio clip. cutToAngle at playhead (split + replace, merges continuous neighbours); while playing, taps are queued and applied on pause (togglePlay/pause → applyPendingCuts). Panel (Tool.MULTICAM, Edit section) shows angle thumbnails at the playhead.

## v7.2 (versionCode 67): batch 4 — sky replacement, depth moves, colour management (ACES)
- Sky: GradeParams skyType (1 golden, 2 blue, 3 storm, 4 night, 5 pink dusk, 6 photo) / skyAmt / skyImage / skyRelight. CineGrade: a second LiveMasks with one synthetic AISKY mask → uSkyMask (unit 12); procedural skyGen() (fbm clouds, sun, stars, moon) or the photo (uSkyImg unit 13). Edge: smoothstep + bright-rim pickup. Scene tint by skyTint * relight.
- Depth: engine/LiveDepth.kt (MiDaS v2.1 small ONNX from HF simonguest/midas_v21_small_256x256-ONNX, fetched in CI to assets/models/midas_small.onnx, OpenCV DNN, 256², ImageNet norm, percentile range smoothed, temporal blend) → uDepthTex (unit 11). Shader: parallax (uParallax × (dep−0.5) × 0.05), dolly zoom (bg scale by 1 + dolly·0.4·(1−dep)), depth fog, depth blur (bw = max(mask, smoothstep(|dep − focus|)) using the existing blur pyramid). Params parX/parY/dolly/depthFocus/depthFog are keyframe channels; VM.depthMove presets write keys over the clip (slide, rise, vertigo, reverse vertigo, rack focus, remove).
- Colour management: GradeParams.toneMap (0 standard, 1 ACES filmic Hill fit ×1.8 exposure match, 2 film shoulder above 0.6), SDR only, via toDisp() (also used after the lens-blur mix). Pro grade panel top.
- Fix: the scene block (sky, depth fog, atmosphere) now runs after the lens blur (it was wiped by the blur mix before).
- v7.2.1: depth warp = fixed-point inverse warp on a smoothed depth (green channel of uDepthTex, box blur ×2 r=10) → no ghosting / tearing (tested on a real MiDaS map from the APK's model via OpenCV 5 python: loads fine, output 1×256×256).

## v7.3 (versionCode 69): film motion, cinematic 24p, look from a movie still, freeze frame
- Owner asked (Dec 24) for all 8 of: 180° motion blur, cinematic 24p, night denoise, AI relight, skin cleanup, look from a movie still, object removal, freeze + push-in. This build = batch A (1, 2, 6, 8); batch B next = denoise, relight, skin, object removal.
- engine/CinemaMotionEffect.kt (first in the clip chain, normal-speed video clips only): DIS flow both ways per frame pair (512 px), raw F01/F10 packed 16-bit; BLUR shader averages 10 motion-compensated sub-frames over the trailing shutter window [t−span, t] (span = shutter/360 of the output frame interval, in pair units, ≤1). cine24: output frames on the 24p grid (t between the pair), export FrameDrop 24 kept. Project.shutterDeg / cine24. Panel Tool.FILM_MOTION (Cinematic).
- Look from a movie still: ColorMatch.statsOf / lookTransfer (wider limits); GradeParams.lookMatch (6) + lookMatchAmt → shader OKLab gain/offset after look/LUT (uLm*). VM.lookFromStill grabs the graded frame via holder.stillSink (with lookMatch cleared), ignores near-black (bars). Panel Tool.LOOK_STILL (Colour).
- Freeze: VM.freezeFrame(style 0 push-in / 1 character intro B&W + lower-third name / 2 colour pop, hold): full-res frame → filesDir/freezes JPEG → image clip inserted at the playhead (split), tx.scale key ×1.12, "flash" transition in, Impact sfx. Panel Tool.FREEZE (Cinematic).

## v7.4 (versionCode 70): batch B — night denoise, AI relight, skin & face, object removal
- engine/DenoiseEffect.kt (BaseGlShaderProgram, first in the clip chain): DIS flow current→previous (480 px), previous CLEAN frame (ping-pong acc textures) warped and blended where it agrees (Gaussian on encoded difference, σ grows with strength) + 5×5 chroma smoothing. VideoClip.denoise; Tool.DENOISE.
- Relight (CineGrade, needs depth): normals from smoothed depth (G), key light (multiplicative shape + additive fill, gated by near depth) and rim light (thin edge gated by sharp depth), warm / cool colour. GradeParams relight/relightAz/relightEl/relightWarm/rimLight; Tool.RELIGHT with presets.
- Skin: YCbCr skin qualifier; bilateral 12-tap smoothing of the high-pass (toDisp(samp)) and chroma direction pulled toward the skin-tone line. GradeParams skinSmooth/skinEven; Tool.SKIN.
- Object removal (Tool.REMOVE): RemovePaintLayer on the preview → strokes (frame coords, radius in frame heights) → VM.removeObject(moving): source-fit mapping, mask dilate + feather (OpenCV); moving = per-pixel median of 17 frames in the bbox, still = Photo.inpaint TELEA; patch PNG (alpha = feather) as an image overlay over the clip with the clip's transform and grade. Requires untransformed clip.

## v7.5 (versionCode 71): toolbar reorganised
- Main dock: Edit / Frame / Story / Look / Colour / VFX / Audio (≤11 tools each). Clip dock: Edit / Frame / Look / Colour / VFX. Tool grid now scrolls (before, rows past 2 were cut off in the 246 dp dock). The dock opens on the last-used section (SharedPreferences "dock", key tab:<dock key>).
- v7.5.1 (pre-test review): overlay PNGs uploaded with straight alpha (ImageSource.straightAlphaTexture; was premultiplied → dark fringes on titles / patches); removal patches graded live like their clip (OverlayClip.gradeLike → holder.clipParams / clipMatch); LUT export also strips sky / depth / relight / atmosphere / skin smoothing; freeze + removal read frames scaled (≤4K / ≤1920) instead of full 8K (OOM); title preview drawn at 960 px in memory (no 4K PNG per keystroke); drone bed darker (2-pole low-pass), trailer WAVs v2. Checked: 104/≈256 uniform vectors, 14 samplers (units 0–13), all synth sounds peak −1 dBFS no NaN.

## v7.6 (versionCode 73): photo crop & rotate, full-resolution (200 MP) photo export
- engine/PhotoGeometry.kt: crop / quarter turns / flipH / straighten (auto-zoom) from the photo clip's ClipTransform (cropX0..Y1 in the oriented + straightened picture, cropAspect = locked shape). Preview: whole picture while the Crop tool is open (PhotoCropOverlay: corners resize, inside moves, rule-of-thirds), cropped otherwise. Dock section "Crop" (Crop & rotate, Rotate 90°, Flip).
- engine/PhotoExport.kt (photos whose long side > 8192, "Full" in Save): ImageDecoder full size (memory budget from ActivityManager.availMem, reduced only if needed) → geometry → colour = 65³ LUT rendered by the real shader (spatial effects zeroed) applied per pixel; spatial = (GPU grade − LUT) on a 2048 px copy, bilinear-upscaled and added; grain regenerated at full res (same value noise / formula as the shader); bars cut exactly; strips of 256 rows on all cores. Gain map kept when not cropped. ≤ 8192 photos: unchanged exact GPU path (+ geometry). Sharpening / clarity are not applied in the full-res path.

## v7.7 (versionCode 74): Auto Grade
- engine/AutoGrade.kt: analyze (5 frames 192×108: luma percentiles, exposure key = mean linear light of the middle 90 %, grey-world cast from ≥3 % near-neutral non-skin midtones, chroma, skin, scene DAY / GOLDEN (R/B > 1.45) / NIGHT) → correction (exposure: lifts up to +1.3 EV, darkens only clipping high-key shots ≤ −0.4; WB partial per scene, clamped; blacks / whites / contrast unless the clip has a log input LUT; saturation nudge) → genre look (8 genres from existing LUTs, night / golden variants) → combine at strength (keeps masks + inputLut), toneMap 2, optional 2.39 bars. VM.autoGrade caches shots by uri+trim; changing style / strength re-grades instantly. Project.autoGenre / autoStrength / autoBars / autoFinish. Panel Tool.AUTOGRADE first in Colour and Look.

## v7.8 (versionCode 76→75): Make it a movie
- VM.makeMovie(genre, length, pace, title, director, stabilize, motionBlur, credits, bars) → NEW project "<title> · Movie": AutoEdit scores → slots on the song's beat (pace patterns) or at a steady film pace (first shot longer for the title) → picks; dissolves every 3/5/7 cuts; Feature title overlay (0.7 s, push-in); end credits crawl on a black card with a dip; song trimmed + faded (0.9 s / 3 s), ducked under voices; intro dip; shutter 180°; then StabAnalyzer on each shot, Smooth stabilisation only where jitter > 0.0025 frame heights / frame; then autoGradeNow(genre, 0.85, bars, finish). autoGrade refactored into suspend autoGradeNow. Panel Tool.MOVIE (Story + Edit), adds a song via OpenDocument if none.

## v7.9 (versionCode 76): AI batch 1 — shot finder, best takes, smart reframe, scene split
- ML Kit face-detection 16.1.7 + image-labeling 17.0.9 (bundled). engine/AiVision.kt: faces (smile / eyes / edge → faceScore), labels, index (1 moment / 1.5 s, cached filesDir/index), sceneCuts (64-bin colour histogram chi² at 2 fps, thr = max(0.28, μ+3σ), local max, ≥1.5 s apart, 3-step bisection refine), subjectPath (faces else ML Kit subject centroid, 2 Hz, moving average + dead zone).
- Best takes: AutoEdit.score × (0.6 + 0.8·faceScore) (affects Auto-edit, Trailer, Make it a movie).
- Shot finder (Tool.SHOTS, Edit): search labels / "people", top-label chips, thumbnails; tap adds a 3 s moment after the clip at the playhead (VM.addMoment).
- Scene split (Edit + clip Edit): VM.splitScenes on the selected clip or all clips ≥ 20 s.
- Smart reframe (Tool.REFRAME_AI, Frame): VM.smartReframe(aspect): scale to fill (max(sa/fa, fa/sa)) + tx.x (wide source) or tx.y keys following the subject, clamped so no edge shows.

## v8.0 (versionCode 77): AI batch 2 — AI upscale (photos), AI generative fill (video)
- CI fetches realesr-general-x4v3.onnx (HF OwlMaster/AllFilesRope mirror, BSD-3) and migan.onnx (HF andraniksargsyan/migan, MIT); tools/prep_models.py (onnx + onnxsim) fixes input shapes (256² / 512²) and folds Shape ops so OpenCV DNN loads them (verified with OpenCV 4.10 python: ESRGAN 1.4 s / tile on 2 cores, MI-GAN 1.2 s / frame; MI-GAN mask 255 = keep, 0 = fill, uint8 inputs "image" + "mask").
- engine/AiImage.kt: upscale(scale 2|4) in 256 px tiles with 16 px overlap (2× = 4× result box-averaged); inpaint(img, keep) at 512².
- Photo Save: "AI 2× / 4× and save" (VM.upscalePhoto: grade first, input ≤ 4000 / 2000 px).
- engine/InpaintEffect.kt: per-frame MI-GAN on an ROI around the painted region (+ context), feathered patch blended over the frame; follows a SubjectTracker box (VitTrack) when "follow". VM.aiFill renders the trimmed clip through Transformer (HEVC, tone-mapped SDR) to filesDir/ai and swaps the clip to it (keyframes shifted, stab cleared). Remove panel: "AI fill: follow the object / fixed spot", Cancel.
- Video AI upscale NOT built: ~15–20 s per 4K frame on the phone CPU.

## v8.1 (versionCode 78): 16-bit exports, AI Ultra HDR photos
- 16-bit: every clip effect (ClipTransform, CineTransition, CineGrade, CrossTransition, OverlayComposite) takes `deep` → BaseGlShaderProgram(useHdr || deep). Exports ≤ 4K short side build the composition with deep = true (Media3 1.11 DefaultVideoFrameProcessor tries ES3 first, so RGBA16F works for SDR); on any export error with deep, VM.runExport retries once with the 8-bit composition (fallback). 8K stays 8-bit + dither (GPU memory). Export sheet shows "Processing".
- engine/UltraHdr.kt (API 34): gain map (≤1024 px) from highlights^1.5 + point lights + AI sky lift, faces (ML Kit) ×0.3, 3×3 soften; ratio max 2^2.3, gamma 1, eps 1/64. Used when saving JPEG without the camera's own gain map (or when cropped), for full-res and AI-upscaled saves too. Save panel toggle "Ultra HDR (AI)".
- Media3 docs confirm SDR→HDR tone mapping is unsupported in multi-asset compositions, so SDR video can't become HDR video.

## v8.2 (build 79)
- User report: "effects don't apply". CineGrade drawFrame now never throws: every uniform/sampler set is guarded, any exception is logged once to CrashLog ("grade-draw") and the frame is still drawn; shader compile failures log "grade-compile". Ask the owner for the in-app report if it persists.
- Mask overlay: red shows only ~1.2 s after a detection, any grade change hides it; eye button on the preview (video: bottom-right next to compare; photo: top-right) toggles it.

## v8.3 (build 80): cinematic shots (new "Shots" dock tab)
- Rack focus: tap A/B (vm.pickPoint + PointPickLayer), keyframe channel rackT; CineGrade samples the CPU copy of the smoothed depth (depthCpu/depthAt) to get the focus depth. Lens profiles add focus breathing.
- Vertigo: uVertigo (c, subject inverse depth, subject point) + uVertZ crop from vertMax. Two-layer warp after the parallax loop: subject rigid, background magnified M=(1-c·ws)/(1-c·w), revealed background steps outward. Positive (fall-away) scaled 0.45, negative 0.8.
- Bullet time: freezeFrame(style 3) with parX/parY/dolly/scale keys + whoosh.
- Matrix slow-mo: rampCurve centred (bisection) so the slow part lands on the playhead's footage moment; SmoothMotion factor cap 6→12; whoosh/boom; optional green grade.
- Day for night: uNight block on linear light (sky mask via ensureSky, else bright top-of-frame heuristic; depth darkens far).
- God rays: RAYS_EXTRACT + 2 RAYS_RADIAL passes at quarter res (sampler unit 14 = 15 samplers total), light auto-follows the brightest spot (32×18 readback every 6 frames) or is placed; screen-blended.
- Hollywood lenses: engine/Lenses.kt profiles applied at draw time only (Lenses.apply) + uLensA distortion/breathing/edge softness, oval blur in renderBlur.
- Render-tested headless (/tmp/glcheck/ana3.js: DEPTH, RAYS env).

## v8.4 (build 81): more Shots
- Split diopter (uDiopter; uses rack A/B, seam halfway, angle), Cinemagraph (still PNG with painted area transparent on overlay track, gradeLike), Clone/twins (next clip → overlay video with OverlayClip.mask greyscale PNG in picture coords; Overlays COMP samples uMaskImg unit 3).
- Lightning storm: engine/Lightning.kt deterministic strikes (same for picture and thunder), uStorm/uStormSeed, bolt masked to sky; TrailerSounds THUNDER; vm.addThunder places one per strike.
- Blade Runner haze (uHaze: 24 wide taps, saturation-weighted neon glow + tinted air, depth thickens), Golden hour (vm.goldenHour preset on relight/rim/wheels/bloom/rays/sky), Rain on lens (uLensRain: 2 drop layers refract uv, uTime-driven).

## v8.5 (build 82): Shots, part 3
- Camera shake (engine/Shake.kt, uShake applied to uv first; channel "shake"; vm.shakeImpact keys a jolt), Film gate & burns (uFilm: gate sdf, dust/scratches/hair, burn channel "filmBurn"), Bars slide (uBarsAmt + channel "barsAmt"; bars now drawn on vTexCoords), POV looks (uPov: night vision, thermal, CCTV 360p, VHS, flashback), Tilt-shift (uTilt band blur via blurTex + sat/contrast), Anamorphic desqueeze (ClipTransform.squeeze: source width × factor in ClipTransformEffect, CrossTransition, ParamsHolder.mappingAt).
- vm.keyPulse(channel, pts) helper for one-tap keyed moments.

## v8.5.1 (build 83): review fixes
- Desqueeze: tracked boxes (boxInFrame) and Smart reframe now use the squeezed width; geometryOnly keeps squeeze.
- Lenses no longer force 2.39 bars (vertical projects went mostly black).
- Rack focus / keyed moments refuse when the playhead is at the clip end (two keys at one time).
- Matrix slow-mo targets the footage moment under the playhead even if the clip already had a ramp.
- Split diopter off no longer raises depth blur.
- All shaders re-compiled headless (CineGrade, rays, overlay COMP).

## v8.6 (build 84): VFX + Hollywood sound
- Fire / sparks / smoke / muzzle flash: 2 slots (vfx*/vfx2*), shader vfxElem(), channels vfxAmt/vfx2Amt, vm.muzzleFlash keys a pulse.
- Lens flare library: flareType 0-5 in the uAna block; flareFollow uses the light tracker (lightPass/trackLight shared with god rays; manual rays no longer move the followed light).
- Hyperlapse: engine/Timelapse.kt bakes with Transformer (speed N, TimelapseEffect blends last 1-8 frames + deflicker by running mean luma, 30 fps FrameDrop), clip replaced.
- 3D titles: engine/PlaneTracker.kt (LK + RANSAC homography, chained, normalised frame coords incl. letterbox) → OverlayClip.plane; Overlays composes m.h with S·inv(H(t))·S⁻¹ (pic linearised).
- Sound (engine/AudioLab.kt, tested headless: LUFS -3.05 for FS sine, denoise -12 dB noise / tone kept, rooms unit-energy IR, music fit exact length):
  dialogue cleanup (spectral subtraction, noise print from quietest 15%), room & space (8 spaces incl. phone/radio), music fit (beat-aligned cut/repeat with similarity search, keeps ending), mastering (offline LUFS of the mix → MasterProcessor on the composition: gain + dialogue EQ + limiter -1 dB).
- AudioClip.original = "uri|start|end|dur" of the untouched sound (Restore original).

## v8.7 (build 85): speed-up, self-test, explosions
- Grade shader variants: 31 effect blocks wrapped in #ifdef F_*; drawFrame collects uniforms (pendF/pendS), featureMask() picks the variant (compiled on first use, LRU 10, absent-uniform cache per program); full program (ALL_DEFINES) is the fallback; failures log "grade-variant". Test tools: ana3.js prepends all defines.
- Effects self-test (Edit → Self-test): PhotoRenderer.selfTest renders 12 effect sets through the real engine offscreen, checks each changes the picture, reads GPU name / limits; Copy report = self-test + CrashLog snapshot.
- Explosions & guns: vfx type 5 explosion (phase = vfx2Amt keyed linear over 2.6 s: flash, fireball → smoke, shockwave, debris), gunshot = muzzle flash pulse + recoil shake + sound; TrailerSounds EXPLOSION, GUNSHOT.

## v8.7.1 (build 86): automatic effects check
- vm.autoSelfTest(): once per app version, 5 s after start, runs PhotoRenderer.selfTest in the background; FAIL/ERR → dialog with Share report (prefs "selftest": ver, last).
- License audit (Dec 2026): OK commercially — Media3, OpenCV (Apache-2.0), MiDaS (MIT), MI-GAN (MIT), Real-ESRGAN (BSD-3; but CI pulls it from a third-party HF re-host, switch to the official release), VitTrack (Apache-2.0), ACE-Step 1.5 (MIT), Stable Audio 3 (Community License: free < $1M revenue), ML Kit (Google terms). Needs action before selling: Freesound API (commercial use needs a license from UPF/MTG; per-sound CC-BY-NC), Shutterstock free LUT pack (personal-use download, remove/replace), cyangraphics film LUTs (CC BY-SA 4.0: attribution + share-alike of the baked LUTs), brand names in the UI (Kodak/Portra/Fuji/Velvia/Panavision/Cooke/Zeiss/Blade Runner/Matrix/Jaws), calling public HF Spaces from a paid app (rate limits, owner's token).

## v8.8 — "double check everything" (device-tested)
Verified on an Android emulator (GitHub Actions, test.yml): 12/12 self-test, 80/80 effect stills, and a full
editing workflow through the real EditorViewModel, with exports compared frame by frame.
Bugs found and fixed:
- AI effects (depth/sky/masks) blanked the first frame of every new grade: the thumbnail/scope readers took
  the framebuffer binding after creating their own FBO. Fixed at the root, plus an `aiGuard` that restores GL state.
- Colour edits went to a stale, different clip (selectGradeTargetAtPlayhead).
- Exports aborted after 25 s of a slow frame (muxer delay now 180 s).
- Exports and the time-lapse bake now release the preview player's decoders first (stalls otherwise).
- Music fit failed whenever the song was much longer (or shorter) than the film; now always finds a cut/repeat.
- Mastering decoded the same take once per use; now once per file (was very slow on long timelines).
- Full 31-effect shader is built only as a fallback (faster start).
Emulator-only leftovers: occasional decoder-init / slow exports on the software GPU.

## v8.9 — Superpowers + genre trailers
- engine/Powers.kt: one target per clip (everyone / tapped person / tapped object; SubjectTracker box track),
  per-frame AI mask (ML Kit selfie or subject segmentation gated by the box), and a clean background plate built
  from the clip itself (camera homography track, masked per-pixel median of ~24 frames, MI-GAN for never-seen holes).
  PowerFxEffect runs in source space before ClipTransformEffect. Events (model PowerEvent): REMOVE, CLOAK
  (vanish dissolve / glass shimmer / reappear), TELEPORT (out / in: charge, flash, light column, shockwave),
  TRAILS (echo ghosts / lightning, ping-pong ghost buffer), PORTAL (spark ring onto a photo or a void).
  UI: Superpowers panel (CinematicUi.PowersPanel), pickPoint "power" / "portal".
- Trailer: genres (Action, Epic, Thriller, Drama, Adventure) with look, auto cards, hero ramp, hit shakes, film burns,
  impacts/whooshes, and beat-locked shot/card lengths when the project has a song.

## v9.0 — Superpowers at cinema quality (personal use: licences no longer restrict model choice)
- ONNX Runtime (onnxruntime-android 1.20.0) + engine/AiModels.kt:
  Matting = Robust Video Matting MobileNetV3 (recurrent; assets/models/rvm.onnx), Sam = MobileSAM encoder/decoder
  (assets/models/sam_enc.onnx, sam_dec.onnx, Acly export: HWC 0..255 encoder input), Lama = big-LaMa 512 (downloaded
  once on request to files/models, 208 MB).
- Powers: people → matting alpha (hair), objects → SAM with the tracked box; tap on an object → SAM point prompt.
  Shader refines the mask edge against the full-size picture (joint bilateral, maskR). Variable mask size
  (preview 384 px async, export 512, cinema 1280).
- Clean plate: frames kept as JPEG, canvas built band by band (up to 6000 px in cinema, source res up to 4K),
  LaMa for never-seen holes when downloaded.
- Project.cinemaFx (holder.cinemaFx, export only). Powers panel: Fast / Cinema quality, Rebuild backgrounds, LaMa download.

## v9.1 — touch-up brush, scene lock, auto captions, freeze / dust / clones
- ClipPowers.fixes (MaskFix): brush add / take-away on the selection, relative to the target box (follows it) or in
  first-frame coords; applied to the mask on the CPU (Powers.applyFixes). Show selection = holder.showPowerMask (preview).
- Locked to the scene: Powers.trackCamera → ClipPowers.cam + lock/lockAtUs. Portal events with f0 = true are drawn in
  first-frame coordinates (perspective follows); grade VFX points (fire, sparks, smoke, explosion, muzzle) are moved by
  the camera track in CineGradeEffect.
- New events: FREEZE (still frame + its target mask saved at add time; live target over the frozen world, time-stop wave),
  DUST (directional crumble + back-advected ash particles), CLONES (ring of 4 half-size past frames, up to 8 copies).
- engine/Captions.kt: Whisper base int8 (onnx-community, downloaded once), log-mel in Kotlin, greedy decoding with
  timestamp rules, captions as Titles.Style.CAPTION overlays named "Caption". Panel: Auto captions.
- Device test: PowersTest covers all of it; test.yml makes a speech clip with espeak-ng for the captions check.

## v9.1.1 — native-crash reports + safe start
- User's screen recording: the app opened the last project (black preview, no thumbnails) and closed ~1 s later with
  no report → a native crash (driver / native library) that bypasses the Java handler.
- CrashLog.checkLastExit: reads ApplicationExitInfo (native crash / ANR / crash) at start and writes crash.txt / freeze.txt
  with the description and the readable lines of the tombstone, so the existing "closed unexpectedly" screen can share it.
- After any crash the editor starts on Home instead of reopening the project (CrashLog.lastExitWasCrash).
- AutoGradeTest (device): all 8 genres grade both clips and the export changes — auto grade itself works.

## v9.1.3 — self-healing for native crashes (S25 Ultra, Android 17)
- User report: SIGSEGV while opening a project (4K59 HDR clip, grade with a subject/object mask). At that moment ML Kit
  subject segmentation (LiveMasks → AiMasks.subjectsShared) and MediaMetadataRetriever thumbnails (MediaProbe.frames)
  were both inside native code.
- NativeGuard (CrashLog.kt): risky native calls run with a marker file; after a native crash with a marker set, that
  engine is switched off and its fallback used (subject → people model; thumbs → own MediaCodec decoder via VideoFrames).
  Settings shows "Safe mode …" with "Turn it back on". Home shows the VM message.
- Tombstone parser: reports name the crashed thread, signal, fault address and its frames.

## v9.1.4 — SafeRetriever (frames from 4K HDR clips on Android 17)
- User: no timeline thumbnails and Auto grade "not working" → MediaMetadataRetriever returns nothing for their 4K59 HDR
  clips. engine/SafeRetriever (drop-in subclass, used at all 18 call sites) falls back to VideoFrames.frameAt (own
  MediaCodec decoder) when the system reader returns null or is switched off by NativeGuard.
- Auto grade reports clips it couldn't read instead of silently changing nothing.

## v9.1.5 / v9.1.6
- Auto grade styles apply on tap. Every slider resets on its own (↺ when changed, or double-tap).

## v9.1.7 — starts on Home, saves like VN
- The app never reopens the last project by itself; "open_project" is only used for the message after a crash.
- Autosave is throttled, not debounced: on disk about 400 ms after a change, also during a long drag.
- MainActivity.onPause / onStop, closeProject and onCleared use vm.saveBlocking() (written and synced before the app
  leaves the screen), so swiping it away from Recents loses nothing. Saves carry a sequence number (no stale overwrite);
  a failed save is logged and shown.
- Device tests (test.yml) now run only on request, never on push. New class: SaveTest.

## v9.2.0 — precise selections, high quality by default
- engine/Select.kt: tap (MobileSAM point → own box → refine), sky (SAM asked along the top and inside sky-coloured areas,
  segments scored by colour hint / texture / position, then a local colour matte for branches, masts, birds), people
  (RVM alpha), subject (RVM for people, SAM in the ML Kit box otherwise), refine (colour guided filter, half-size solve).
  AiMasks.sky is now skyLikelihood (a hint only).
- LiveMasks: 512² maps in the preview, 1024² in the export (was 256²); long side 512 / 1024 picture. State resets on
  seeks and cuts. A paused frame is analysed once (signature), not in a loop. ML Kit is only used for "Subject".
- Object masks in videos: vm.followObject outlines the object at the playhead, tracks it through the clip
  (Mask.track → filesDir/tracks), and LiveMasks prompts SAM with that box per frame, so preview = export. The track belongs
  to one clip: copyGrade / presets / apply to all drop it (unbound()).
- Shader rasterFine(): mask edges snapped to the full-size picture. AI mask feather 0 is near-linear (keeps hair alpha).
- Export: depth edges refined to 512², blur pyramid 16-bit in deep exports, optical flow 800–960 px, denoise 16-bit, audio
  320 kb/s (was the encoder default 128), AI fill / hyperlapse baked at 120–140 Mb/s, preview proxies 32 Mb/s ("q_" files).
- Superpowers: cinema quality is the default (Project.quality migrates old projects once), AI copy keeps the shape of upright
  videos (was squashed to 640 px height), trails / clones full size and float in HDR, portal picture up to 4096 px.
- New test class: SelectTest.

## v9.2.1 — fast mask exports
- LiveMasks runs Segment Anything about 5×/s in exports (one picture encoding shared by all masks) and carries the raw shape
  with DIS optical flow in between (384 px, checked: mean residual > 9 → full model at once); every frame still gets its own
  edges (skyFinish / refine). The preview refreshes the full model every 0.6 s. CrashLog "live-mask" shows ms per frame.

## v9.2.2 — project backup, 16-bit overlays
- engine/Backup.kt: one .zip (projects/*.json with {files}/ and {media}/ paths, thumbs, the app's sidecar files, optional
  originals). Home → ⋮ → Back up; Settings → Back up all / Restore a backup. Restores add new projects into
  filesDir/restored/<stamp>; entry names are checked against path escapes. No keys or settings inside.
- Overlays / titles: working pictures are 16-bit in deep exports (projects with overlays fell back to 8-bit before).
- Test classes: BackupTest. TestKit counts LiveMasks.exported as export progress and prints PIC lines (base64) to the log.
- Known, older than v9.2: PowersTest "action trailer" and WorkflowTest "music fit" fail on the test media; "time" sometimes stalls on the emulator.

## v9.3.0 — overlays that stand in the shot
- OverlayClip.people (0 in front, 1 behind people, 2 inside their silhouette), backdrop, wrap (light wrap), cast / castLen /
  castDir (ground shadow). OverlayCompositeProgram runs its own LiveMasks (People = RVM) on the shot, edges refined in the
  shader; feetOf() finds the ground line from the overlay's lowest visible row (96×96 readback).
- UI: overlay dock "Into scene" (ScenePanel), Shots "Double exposure" (DoubleExposurePanel → vm.addDoubleExposure),
  Titles "Behind people". Test class: SceneTest.

## v9.3.1 — overlays never show the wrong picture
- OverlaySources keyed its textures by the EGL context address; a new context can reuse a destroyed one's address, so a
  kept texture number could mean another picture. Now keyed by GL thread + context (owner()). (Hardening: not seen in practice.)
- LiveMasks / AiMasks.resize load OpenCV themselves (people masks failed when they were the first AI tool used).
- Picture files without a type (restored backups) are recognised by content (MediaProbe).

## v9.3.2
- The Android emulator's driver looks for "samplerExternalOES" in shader text, even inside a disabled #ifdef, and then samples
  the video instead of the picture: photo / title overlays were never really tested on the emulator (old title3d
  change=39). The two PREP shaders are written out per variant now. Real phones were not affected.

## v9.4.0 — pro timeline
- `model/TimelineOps.kt`: every timeline edit as a pure function Project → Project (ripple / roll / slip / slide, move, magnet and
  empty space, tracks, snapping, copy / paste, compound). Checked with a random-edit test that runs on plain Kotlin (no Android).
  Cuts are on whole frames: `frameMs` (rounded down, for cutting), `seekMs` (rounded up, for standing on a frame).
- `ui/Timeline.kt`: one Canvas draws only what's on screen (any length, any zoom); own touch handling; `vm.draft` is what is shown
  while a finger drags, `vm.applyEdit` commits. Track headers: eye / speaker, lock, hold = solo (Project.trackOff / trackLock / trackSolo,
  keys "v", "o0", "a0"). `ui/TimelineBars.kt`: transport, trim modes, two-picture trim view, render cover.
- Overlay layers are unlimited (`TimelineOps.freeLayer`); audio pieces that don't overlap share one sequence.
- Magnet off (`Project.magnetic`): empty space on the main track is a black still, `VideoClip.gap`.
- Adjustment layer: `OverlayClip.adjust`; OverlayCompositeProgram grades what's below it (everything / background / people).
- Compound clips: `VideoClip.nest` + `Project.nested`; rendered once by `engine/Bake.kt` into filesDir/compound (name = hash of what's
  inside, so changed insides are rendered again by `refreshCompounds`). Opening one keeps the film in `vm.outer`; saving goes through `rooted()`.
- Reverse (`Bake.reverse`): all-key-frame encode, then the samples are stored backwards. Detached sound: `AudioClip.link` keeps it in sync.
- An all-HDR project with empty space on the main track is shown and exported in SDR (the black still is SDR).
- Test class: TimelineTest (renders, and real touches with screenshots).

## v9.5.0 — pro colour, titles, sound, passing person
- `ui/GradeRoom.kt` (tool "Wheels"): tabs Wheels (lift / gamma / gain / offset, ring = brightness) | HDR zones | Skin | Curves. The old
  three-way wheels moved to Pro grade ("Split toning").
- HDR zones: GradeParams.zoneExp / zoneSat / zoneWarm, 5 zones (`Zones`, stops from mid grey); `Zones.safe` keeps the curve monotone.
  Shader block F_ZONE. Skin: skinLine / skinHue / skinSat / skinLum, skinKey (tapped Cb, Cr of the footage), skinRange, skinPeople
  (LiveMasks PEOPLE on texture unit 15). Shader block F_SKIN.
- Title animations: `engine/TitleFx.kt` (8), run on the title's own picture inside OverlayCompositeProgram before it is placed.
  OverlayClip.titleFx / titleMs / letters (cells of every letter, from Titles.renderWithLetters).
- Volume lines: AudioClip.env (VolPoint, source ms, dB), drawn and dragged on the selected sound in the timeline. Gains above 1 go through
  BoostProcessor (soft peaks). J / L cuts: TimelineOps.setCutSound, in the transition panel; AudioClip.split marks sound a J/L cut detached.
  TimelineOps.linkedTrim (called by commit) makes detached sound follow trims of its clip.
- FIXED: GainProcessor asks `isUnityUntil` when a gain is exactly 1 and needs an end after the position. DuckGain returned the position
  itself, which froze playback and exports whenever "Duck" was on with music at 100 %. DuckGain now never returns exactly 1.
- FIXED: background sound reading (waveforms, beats, speech) used several decoders at once and never gave up; a starved decoder could
  hold an export still for ever. Now one at a time (Waveform.ONE_AT_A_TIME), 5 s limit.
- (Solved in v9.6.0, see there.) WorkflowTest exports (plain / grade / time) sometimes stall on the emulator with every thread idle, in v9.3.2 as well as
  v9.5.0 (4 of 5 runs on 27 Dec; which export differs). Cause not found. In the app a stalled export stops after 3 minutes and is tried
  once more. "music fit" fails on the test song in both versions.
- FIXED: VideoSource (second shot of a transition, overlay videos) flushed its decoder right after starting it, which loses the set-up
  data on some decoders, and gave no picture past the last frame. It now holds the last frame.
- Transition "Passing Person" (shader 30): the seam hides behind whoever crosses the first shot (LiveMasks PEOPLE).
- `vm.note()` = short tip that goes away by itself; `message` = pop-up, for things that need reading.
- Not done: keeping HDR when SDR clips or photos are mixed in (Media3 can't put SDR input into an HDR composition).
- Checking shaders without a phone: compile and draw them in headless Chromium (WebGL 1 takes the same GLSL); see how the
  constants are cut out of the Kotlin source with str.index('const val NAME = """').
- Test class: LookTest.

## v9.5.1
- Toolbar: each section is ONE row swiped sideways (owner's wish: never squeeze tools into a grid), 54 dp icons, names on up to two
  lines; every row keeps its place (dockScroll). DOCK_H 246 → 218, the rest goes to the preview.

## v9.5.2
- The section bar at the very bottom is swiped sideways too: 72 dp per section, icon + name (eight sections were squeezed into the
  screen width, the last icon was crushed). "Shots" got its own icon (it looked like "Story").

## Where the big plan stands (27 Dec 2026)
All five steps are built: 1 quality + selection (v9.2.x), 2 pro timeline (v9.4.0), 3 pro colour, 4 titles and sound, 5 cinematic shots
(v9.3.x, v9.5.0), 6 project backup (v9.2.2). Waiting for the owner's impressions from the real phone (S25 Ultra).

## v9.6.0 (versionCode 108): the nine features

- **Export hang, found and fixed.** Slow motion (`SmoothMotionEffect`) and film motion used OpenCV before it was loaded. That throws an `Error`, which Media3's GL executor swallows, so the export hung with every thread idle. OpenCV is now loaded in `CompositionFactory.build` and in both effects. A second, separate cause exists only on the emulator (its graphics lose the encoder's buffer: "Failed to find ColorBuffer"). `runExport` now also watches `Pulse` / `LiveMasks.exported` / progress / file size: 45 s without any change = cancel and start again, up to 3 times. `TestKit` prints the app's logcat ("SYS ...") on a stall.
- **Music fit never worked**: `AudioLab.decode` computed `Long.MAX_VALUE + 100_000` (overflow) and read no sound. Fixed.
- **Words** (`model/Script.kt`, `engine/Speech.kt`, `ui/SpeechUi.kt`): captions word by word (`OverlayClip.words / wordFx / accent`, drawn by `TitleFx.words`), Edit by text (`vm.said / cutWords / cutPauses / cutFillers`, `TimelineOps.cutOut`), voice-over script that rolls (`Project.script`).
- **New background** (`engine/PlaceFx.kt`, `engine/Backdrops.kt`, `ui/PlaceUi.kt`): an overlay with `place` on layer 0. People mask from RVM, edge pixels cleaned of the old place, light / blacks matched from small measurements, lens blur, light wrap, ground shadow. "Moves with the camera" = `stickToScene(true)`.
- **3D photo** (`engine/Photo3D.kt`): `VideoClip.cam3d`. Depth Anything V2 small (fp16, fetched at build, Apache-2.0; MiDaS as stand-in), outlines snapped to colour, hidden parts painted by MI-GAN, ray-walked in the shader. Scene files in `filesDir/photo3d`, rebuilt if missing.
- **Own templates** (`TimelineOps.asTemplate / fillTemplate`, `ui/TemplatesUi.kt`): `filesDir/mytemplates`. Never adds transitions of its own.
- **Movie sounds** (`engine/MovieSounds.kt`, `engine/Foley.kt`): labels + movement -> beds, footsteps on the walk, whooshes. Freesound when a key is set, else made by the app. Layers are named "... · film".
- **AI video upscale** (`engine/UpscaleEffect.kt`): Real-ESRGAN every 3rd / 8th frame; its added detail is carried along optical flow in between. `AiImage.upscale` now runs on ONNX Runtime.
- **HDR mix (beta, off by default)** (`engine/HdrMix.kt`, `assets/hdr`): standard clips / photos in an HDR film ride on a black HDR carrier; `PictureEffect` draws the picture. Falls back to standard video if the export fails. The emulator has no HDR: only the carrier logic was tested (in standard video). NOT tested on a real phone. Slow motion is not smoothed on carried clips.
- Tests: `NewTest` (a words, b place, c 3D photo, d templates, e sounds, f upscale, g carrier, z screens).
- Checked on the emulator: WorkflowTest 38/38, SceneTest 9/9, NewTest a to f, h, i. The restart of a stuck export is tested (`testStall`, h_restart).
- STILL OPEN then: (1) TimelineTest a_editsRender: "gap" / "forward" exports still sometimes hang on the emulator with every thread idle (raw Transformer, no restart in the test). Cause not proven; seen since v9.3.2. (2) NewTest g_carrier: a video that follows a photo on carriers came out BLACK (twice); video first or second without a photo is fine. Cause unknown, so HDR mix stays beta and off. Ask the owner how it looks on his phone.

## v9.7.0 (versionCode 109): every kind of video

The owner films with several phones and camera apps and wants everything to work: think in FORMATS, not cameras.

- **HDR10 white was ten times too dark**: Media3 1.11 hands over PQ scaled x10 (1.0 = 1000 nits, `scaleHdrLuminance`). `HdrColor.white()` is now 0.203 for PQ, 0.265 for HLG, and Log input undoes the right scale.
- **`engine/HdrColor.kt`**: one GLSL `intoFilm()` for every second picture (overlay, transition, new place, HDR mix): SDR / HLG / PQ into an SDR or HDR film, same maths as Media3. Before, HDR overlays were drawn flat and SDR ones oversaturated in HDR films. Checked numerically against the reference formulas.
- **HLG + HDR10 in one film**: `HdrMatch` brings the odd one to the kind of the first HDR clip.
- **HDR mix black shots, solved**: `VideoSource` now copies each decoder frame once into its own texture (10-bit for 10-bit video). Drawing the external texture again without a new frame gave black on the emulator. HDR mix is now ON by default (still marked beta, switch on the Export sheet).
- **ProRes** (`engine/ProRes.kt`, `engine/Mov.kt`, `engine/MediaImport.kt`): own decoder, 422 Proxy to HQ and 4444, progressive and interlaced; within 1/1023 of FFmpeg. On import it becomes a near-lossless HEVC copy (10-bit when the phone has a P010 encoder) in `filesDir/imports`. ProRes RAW and other unknown kinds get a plain message.
- **Sound**: 8 / 16 / 24 / 32 bit and float, any byte order (`engine/Pcm.kt`, `Mov.sound`). Files whose sound the phone can't see are re-wrapped: picture copied untouched, sound to AAC 320.
- `VideoFrames.openDecoder` asks for a decoder that knows the profile (10 bit).
- Log: D-Log and Canon Log 3 added. D-Log M has no published curve (import DJI's LUT).
- Tests: `FormatTest` (a ProRes + 24-bit, c carried order). b_hdrKinds can't run on the emulator: its graphics crash on 10-bit video. So real HDR output is NOT tested on any device; ask the owner.

## v9.7.1 (versionCode 110): nothing cut off or squeezed
- `ui/PanelSize.kt`: `panelHeight(tool)` = each tool panel is as tall as its content, up to 396 dp (wheels 428), and never shrinks while open. `Modifier.panelScroll()` = scrolls when there is more, with a fade at the bottom and room under the last row. **Every new panel must use `panelScroll()`**, not `fillMaxSize().verticalScroll()`.
- `PanelShell`: the bar with the tick always sits at the bottom.
- Full names: film looks, transitions and slider chips use two lines; camera angle and template cards show all their text; dock tools are 86 dp wide; "Done" sits at the right edge.
- `PanelTest`: opens every tool, sub-tab, toolbar section, the export sheet, home and the photo editor at 411 dp / 560 dpi (the owner's phone; test.yml picks the pixel_7_pro profile when `only` holds PanelTest), swipes each to its end, and logs CUT / SHORTENED / BROKEN texts with pictures. Run it after any UI change.
- `ZonesTest`: the colour room's other tabs, on the small emulator. At 1440 x 3120 the emulator process itself died when the HDR zones tab opened (no app crash logged).

## v9.7.2 (versionCode 111): incomplete photos open
- The owner's phone logged `ImageDecoder: Input was incomplete` for a photo used as overlay: the layer stayed invisible, and it was decoded again for every frame. Seen in the log only; the file itself was not available.
- `engine/Pictures.kt`: every photo is opened with `Pictures.decode()` (never `ImageDecoder.decodeBitmap` directly). Incomplete file: read once more as a whole; if data is really missing, the part that exists is shown and the user is told once. The log line `[photo]` holds size, first and last bytes of such a file.
- `OverlaySources`: a source that can't be opened is tried again after 2 s, not on every frame. `Backdrops` files are written to a temp name first.
- `PictureTest`.

## v9.8.0 (versionCode 112): big picture while editing, Reset everywhere, steadier playback
- **Picture first** (`ui/Adjusting.kt`, `EditorScreen`): with a tool open the timeline hides (not for `TIMELINE_TOOLS`), a thin `SeekLine` replaces it; drag the play row up or double-tap it to see the timeline (`peek`). While a `ValueSlider` or wheel is dragged (`Adjusting.on`) the panel fades out and the preview is shown larger with a graphicsLayer: the video surface is never resized. No effect when the frame already fills the width (16:9). `PANEL_MAX` 312 dp. Colour wheels: one at a time.
- **9:16**: a new film made only of vertical videos becomes 9:16; an existing one gets a white "switch to 9:16" button.
- **Reset** (`resetTool` in Panels.kt): Filters never cleared `lutId`, Templates did nothing, and "All clips" skipped clips with a grade of their own. Now `vm.eachGrade(reset = true) { … }` works on the clip or on the film and all clips and drops the keyframes of what it sets. Clips keep `before` (state before a template or shot). Tools that make things go back to how the film was when the tool was opened. New tools: add a line in `resetTool`.
- **"All clips" edits** (`update`): changed values also go to clips with a grade of their own (`carryToOwn`).
- **Playback**: `isPlaying` = what the user asked for (also while loading); at the end the player really pauses; edits within 300 ms reload once; loading for more than 15 s restarts the preview; no redraw of a still frame while playing.
- **Dead player** (the real cause of "problems in playback while editing", reproduced on the emulator): when the GPU was busy (compiling an effect) while an edit reloaded the preview, ExoPlayer's release timed out, and `CompositionPlayer` never clears an error: idle for good. `renewPlayer()` replaces it, in `rebuild()` before and after `setComposition`.
- `EditTest`: a_reset, b_playing, c_screens.

## v9.8.1 (versionCode 113): Reset you can see
- The user couldn't find Reset (it was grey text in the corner). `PanelShell`: outlined white button "Reset all" (the whole tool). `ResetOne`: a round button on every `ValueSlider` and on the open colour wheel, always shown, bright when there is something to reset. Volumes, opacity, speed, fades, transitions etc. now have their real default.

## v9.8.2 (versionCode 114): a reset for every single option
- `ParamChip(onReset)`: a white reset badge on every changed circle. `ResetGrade(vm) { … }` / `ResetOne`: a round reset at the start of every row of choices that changes the film or a tool's setting, and next to the headings in Filters and Primaries. "Reset all" in the footer stays for the whole tool. **New options must get one of these.**

## v9.8.3 (versionCode 115): the basics of the main screen
- Video half outside the screen after full screen (seen on the owner's phone): the picture was still drawn for the sideways surface. `attachPreview` redraws a paused picture several times (over ~5 s) after every size change; redraws in the first half second alone could be lost (black preview). After a turn the SurfaceView is hidden and shown once, for a new surface: otherwise the sideways picture could stay and new ones never show.
- **Original** frame is the default (`Project.frameSet` false, `Project.original(w, h)`); vertical films in an unasked 16:9 are converted on opening. The frame is chosen from the top bar (`FrameMenu`).
- The timeline is never lower than 150 dp (a saved smaller height is raised).
- `MainTest`: vertical film, full screen and back, picture in the middle, at the owner's screen size.

## v9.9.1 (versionCode 117): a big picture everywhere, a clear timeline, one row of tools
Asked for with a VN screenshot: the video as large as there (about 47% of the screen high for 9:16), on the main screen and while a tool is open.
- `EditorScreen`: `PICTURE` = the picture's share of the room; `picDp` (less for wide films, which use the full width), `timeH`, `panelMost` are worked out from it. The title bar goes away while a tool is open. `vm.timelineDp` 0 = automatic (new pref `timeline_h`); double-tap the play row goes back to it.
- `Timeline`: rows from top to bottom are sound, text, pictures on top, the film. Empty rows (`EMPTY`) say what goes there and add it on a tap. `Heads` is icons only, with a menu (add, hide / mute, solo, lock). The ruler stays put when the rows scroll.
- `FloatingDock` is one row: sections, then a section's tools with ‹. Magnet, fit, frame steps, scopes, grid, compare and Self-test are in the section View. The trim mode is a tool of the selected clip. The photo editor uses the same row.
- `MainTest` measures the picture's height on the main screen and in tools with a real vertical video (`tall.mp4`).
- `redraw()` waits while the player is loading: Media3's redraw flushes the pipeline, and during loading that lost the first picture of an edit (the old frame shape stayed on the screen).

## v9.10.0 (versionCode 118): smooth playback, exact export frame rates, export screen
- **Preview** (`androidx/media3/effect/SmoothFrameProcessor.java` = Media3 1.11.1's `DefaultVideoFrameProcessor` with `SmoothFrameCache`): four frames ready instead of two, stored at most 1440 px high. When Media3 is updated, copy that class again.
- While playing the effects draw as many pixels as the screen shows (`ParamsHolder.playScale`, `EditorViewModel.playSize`); a paused picture is full size. `meter()` counts the frames shown and steps down (`PlayQuality`, from step 2 on also 30 fps) when the phone can't keep up; View → Playback: auto / best / smooth. The report has a `[play]` line per run.
- `Programs`: compiled effects are shared by all clips on the drawing thread (they were compiled again at every cut).
- **Export** `FrameRateEffect`: constant frame rate, frames repeated only where the footage has none; with "Smooth motion" `CinemaMotionEffect` makes the frames for another rate. `RatedEncoders` tells the encoder the real rate.
- Export screen (`ExportSheet.kt`): Auto / Manual, audio only (M4A, Music/Amarudu), 720p to 8K, 24 to 60 (120) fps, bitrate 1 to 200 Mbps, size estimate. Recommended bitrate replaces the old quality levels (4K30 = 50 Mbps; it was 100).
- `PlayTest`: before / after playback, frame times of exports, the screen.

## v9.10.1 (versionCode 119): "None" in every section
- `ui/Panels.kt`: `NonePill` (white when nothing of the section is on), `NoneGrade(vm){ g -> g.copy(…) }` (only that section's values, keyframes too), `NoneChip` (first circle of Adjust / Effects / Lens / Transform), `NoneTool()` (tools that make something: back to how the film was when the tool opened, from `LocalToolBack`), `ResetWord` (rows that always have a choice: length, style). It is always the FIRST choice; it replaced the "Off", "Clear", "Remove", "Digital", "Full" and icon variants. New panels must use these.
- Filters: None first in Real film, Shutterstock and Film LUTs; takes off a film look, the phone's look and an imported .cube and puts the strength back. Presets and Templates have a None card first; the template in use has a white frame.
- Templates: `noTemplate(whole)` / `hasTemplate(whole)` follow "This clip" / "Whole video". Auto Grade keeps the colours from before (`marked`) and None (`clearAutoGrade`) brings them back.
- Test: `PanelTest#nones0..2` (a third of the tools each) opens every tool with everything on, presses None and checks the values.

## v9.11.0 (versionCode 120): My LUTs (whole packs from the phone)
- Filters → **My LUTs** (`MyLutsSection`, `engine/MyLuts.kt`, `engine/LutPack.kt`): add .cube files or a whole .zip pack (folders, other files and zips inside are fine); one tab per pack (named by its folder), None first, remove a pack. Kept in filesDir/luts/<id> (16-bit, id = hash of the colours, so projects find the same LUT on any phone), list in index.json. Backups carry the ones a project uses. Replaces "Import .cube" (old projects keep their file until removed).
- The owner's ON1 pack (100 LUTs, ON1 + Lutify.me, their copyright) is NOT in the repo: this repo and its releases are public. He adds the zip on the phone. Do not commit third-party LUT files. The 13 Shutterstock LUTs (v5.0) were bundled when the repo was private and are still in assets/luts: decide with the owner.
- `CubeLut.parse` is much faster (no regex per line).
- Test: `PanelTest#myLuts` (made-up pack: import, names, on screen, exact result in an export, backup, removal).

## v9.11.1 (versionCode 121): Google's subject finder removed (native crash)
- Owner's report (9.11.0, S25 Ultra, Android 17): SIGSEGV in thread "drishti_gl_runn" of dl-MlkitSubjectSegmentation, 4 s after opening a 4K59 HDR clip. Same crash as v9.1.3; the NativeGuard switch can miss it, because Google's GPU thread can still be busy after its call has returned (marker already gone).
- `play-services-mlkit-subject-segmentation` is out of the app. `Salient` (AiModels.kt, U2-Net small, Apache-2.0, 4.6 MB, fetched by CI) finds the subject in ONNX Runtime; `AiMasks.subjects` splits it into parts. Everything after it (matting for people, MobileSAM outline) is as before. `Select.subject` no longer takes a band of houses/hills for the subject when somebody stands in front.
- Test: `SelectTest#mainSubject`.

## v9.11.2 / v9.11.3 (versionCode 123): second native crash fixed (decoder memory)
- Found by the emulator (SIGSEGV in NuMediaExtractor::readSampleData): samples were read straight into a decoder's input buffer; when that decoder fails or is taken away in that moment, its memory is gone. All six places now use `engine/SampleReader` (own memory first, then a quick copy). Never pass `codec.getInputBuffer(i)` to an extractor. `VideoFrames.openDecoder` also asks a new decoder for a picture before anything is fed (`healthy`), so one that breaks at once fails with an error and the next one is tried.
- Tests: `DecodeTest#damagedVideos` (four threads reading damaged files), `PanelTest#subjectLive`.

## v9.12.0 (versionCode 124): login with approval
- People sign in with Google, the owner approves in **People** (card on his home screen while somebody waits, also in Settings); before that the app shows only the login / waiting / no access screens (`ui/AccessUi.kt`, `Gate` in MainActivity). Someone removed while a project is open can finish and close it first.
- `access/AccessApi.kt`: Firebase Auth + Firestore over plain HTTPS (no Firebase library). `access/Access.kt`: the state, Google's account sheet (Credential Manager), saved encrypted with a phone-bound key. A yes works 7 days offline (`Offline`), a clock turned back doesn't help.
- The rules that protect the list: `firebase/firestore.rules` (the owner pastes them in the Firebase console with his Gmail in place of YOUR_GMAIL; the address is not in the repo). The app learns that it is the owner from `owner/check`: 404 for him, 403 for everybody else.
- The Firebase values come from the GitHub secret `FIREBASE_CONFIG` (google-services.json), passed as env `AMARUDU_FIREBASE` (Firebase's tools use the name FIREBASE_CONFIG themselves). `tools/check_firebase.py` stops a build whose setup would lock everybody out. test.yml gets no values, so the device tests run without the login.
- If the login ever locks the owner out: run "Build APK" by hand with `no_login` ticked and send him that APK (it installs over). A normal build fails when the secret is missing.
- Tests: workflow "Login check" (`access.yml`, rules + connection against the Firebase test server, 2 minutes); `AccessTest` on the emulator (screens).
- State: the setup check passes with the owner's Firebase; `AccessTest` 12/12 on the emulator against the Firebase test server. Google's own account sheet and the real project were not tried on a phone yet. Still to do with the owner: make the repo private, then decide about deleting old releases (they have no login).

## v9.13.0 (versionCode 125): updates inside the app
- `access/Updater.kt`, `UpdateCard` in `ui/AccessUi.kt` (home screen). Every "Build APK" run puts `update.json` (code, name, notes from **WHATSNEW.txt**, url, size, sha256) next to the APK in the release. The **owner's** app reads it from `releases/latest` and offers the new version to him first; once he runs it he gets "Share with everyone", which writes Firestore `app/update`. Approved people see only that document (rules), waiting/removed people nothing. Settings (owner): Stop sharing.
- For every release: bump versionCode/versionName **and write WHATSNEW.txt** (one or two plain lines, shown on the card).
- Download through Android's DownloadManager (Wi-Fi or mobile data, goes on when the app is closed, resumes; up to 3 fresh starts by itself). Checked: sha256, package, higher versionCode; Android checks the signing key. Installed with PackageInstaller, without a question where Android allows it (12+, after "allow this source" once). Not while exporting or backing up. Afterwards a notification "was updated".
- Only release links of this repository are accepted (`UPDATE_REPO` = GITHUB_REPOSITORY of the build). It needs the releases to be public; if the repository goes private, the APK and update.json need another public place.
- The rules in the owner's Firebase must be the new ones (`match /app/{doc}`); with the old ones nobody sees an update and sharing says so.
- Rescue builds (`no_login`) are never offered. Test: `UpdateTest#card` (also runs `tools/update_test.sh`: the app really replaces itself, project kept; the server breaks the download off once).
- GitHub releases cannot be deleted from a Claude session (blocked); 89 old versions without a login are still on the page, the owner knows and decided to leave it.

## v9.13.1 (versionCode 126): shorter Settings
- The Freesound key and Hugging Face token are no longer in everybody's Settings. Sounds and AI Song ask for them on the spot (`KeySetup`, `TokenCard`); only when one is saved does Settings show "Sound keys" (folded) to change or remove it. Test: `MenuTest`.
- **Preview stopped on a slower phone** (Nothing A142, "Error processing video frames", TimeoutException in `FinalShaderProgramWrapper.setOutputSurfaceInfo`): Media3 waits only 500 ms for the GL thread (`VideoFrameProcessingTaskExecutor.invoke`) when the surface goes away, after a flush, and when closing; preparing a look can take longer. `SmoothFrameProcessor.invokePatiently` waits up to 12 s and lets the surface change go ahead of waiting frames; a slow release is no error. Keep this when the class is copied from a newer Media3. Test: `BusyTest` (also shows the old behaviour with `SmoothPreview.patient = false`).
- "Amarudu closed unexpectedly" is shown only for real crashes and freezes; a preview that recovered is only in the report. Reports go out as a file (`CrashLog.send`, FileProvider): as text, chat apps cut them at 4096 characters. The button is called "Report a problem".

## v9.14.0 (versionCode 127): whole-app bug check
Every existing test, 25 random-use runs of up to 28 minutes (`MonkeyTest`, about 15,000 actions through every tool), Android's code scan (`lint.yml`, "Code scan") and a read-through. No crash report of the app came out of the random runs (several ended early because the emulator itself went away; twice Android's "not responding" with the app at 1–1.7 GB, before the memory fix); found and fixed:
- **Undo / redo**: a selection or mask that is gone is let go; the own .cube look comes back (`settle`, `loadCube`).
- **Limits**: 175 `coerceIn` with bounds that could cross (crash with very short sounds/clips, tiny pictures) use `safeIn` (`Safe.kt`).
- **Export**: cancelling deletes the half file, brings the preview back and starts the next waiting film; no crash when an export ends in its first moment (`ExportService`); "storage full" is said in plain words; leftovers are cleared at start.
- **Slow jobs** (AI, imports …) no longer land in another film that was opened meanwhile (`still(filmId)`).
- **Leaving the app** stops the sound and a recording; calls and other players pause it (audio focus); pulling the headphones pauses.
- **Memory**: AI models (up to 900 MB) stayed for ever once used, and the hidden once-per-version self-test loaded them all while a photo was open. `Ort.busy { }` goes around everything that uses a model; models unused for a minute, or when the app is left, are given back (`Ort.free`, also LiveDepth, AiImage). The self-test at start leaves the AI effects out. Thumbs and waves of closed films are dropped.
- **Storage**: smooth-playback copies, converted ProRes, AI fills/upscales, recordings, freeze frames and originals of restored backups are cleared a day after no film or own template uses them (`Bake.sweepFiles`); before, they stayed for ever.
- **Powers**: the mask thread could read a picture that was just recycled. **Photos**: WebP on Android 10. **Names**: not used twice. **Permissions**: a refused microphone says so; a refused gallery opens the phone's settings when Android doesn't ask any more. End credits no longer name a phone.
- **Behind another app**: `covered()` in onPause silences at once (onStop can come seconds late) and nothing can start playback while `away`.
- **Sky** over the whole picture: endless distance made a negative circle radius (`Select.skyShape`). The big models run without ONNX Runtime's arena (1459 -> 941 MB with three models at work).
- Known emulator-only trouble (not the app): exports sometimes stall. Traced (`DebugTraceUtil` in `TestKit.export`): all pictures are done, but Android loses encoded sound of `c2.android.aac.encoder` ("Failed to receive buffer from bufferpool") when the machine is overloaded, and the muxer waits for sound for ever; the other known cause is "Failed to find ColorBuffer". The app starts a stuck export again after 60 s (`NewTest#h_restart`). "Not enough footage" in PowersTest's action trailer is the test media.
- Tests: `FixTest` (all of the above), `MemTest#models`, `MonkeyTest`. `tools/slow_emulator.sh` gives the emulator longer time limits.

## v9.15.0 (versionCode 128): Memories
The owner sent a reel (silhouette before a sunset, small clips of memories around it, "THANK YOU 2026") and asked for at least ten kinds of such videos. Twelve styles: Memory wall, Flashback, Memory hit, Floating behind, Inside me, Ring, Time tunnel, Film strip, Polaroids, Big year, Old projector, Broken glass.
- **`engine/Memories.kt`** (pure Kotlin): `Memories` on a `VideoClip` (style, items, words, background, sliders), `MemoryStyle`, and `MemoryDirector.at(t)`: pure maths of time -> a `MemScene` of sprites, so preview, seeking and export are identical. The moving sketches in the UI use the same director.
- **`engine/MemoriesGl.kt`**: the renderer, GLES20 + java.nio only. Both files also run on a PC (a JVM with a small GLES20 stand-in), that's how the preview video was made. Keep them free of Android classes.
- **`engine/MemoriesStore.kt`**: files in `filesDir/memories`, made once per picked file and never in backups (made again by themselves): `i_*.flip` = 4 s of a video at 24/s as JPEGs in two sizes (Full HD and 480; photos 3200 and 480) (played there and back; a photo is one picture), `m_*.matte` = the person cut out of every frame of the clip by RVM (named after the stretch it covers; also where the person is). The phone's decoder first, its thumbnail reader when that breaks. Real colours: BT.709 / BT.2020, HLG and PQ toned to SDR (`Colour`). `MemoryPlayer` loads pictures ahead on 4 threads; in an export every picture is waited for. `MemoryLetters`: the words (fonts in `assets/memories`, licences beside them; other scripts use the phone's fonts, joined scripts are written word by word).
- **`engine/MemoriesEffect.kt`**: after `ClipTransformEffect`, before transitions and grade. `MemoriesPainter` is also used by `CrossTransitionEffect`, so both shots keep their memories in a transition. Passes the picture through in the crop editor. HDR films: mixed in display values, colours converted both ways.
- **ViewModel**: `ensureMemories` (called from `syncHolder`) makes what is missing, `memoryRuntime` per clip, an export waits for it (`exportWaits`). Pieces of a split clip with equal memories are one story (`TimelineOps.memoryRun`). A shot whose shape isn't the film's is zoomed to fill the frame and follows the person (`fillMemories`, "Fill the frame"); a close-up gets nine tenths of the width and stands at the bottom. Where a clip still doesn't reach, the renderer goes on with its mirrored, blurred picture (`surround`). `Bake.sweepFiles` clears unused files after a day.
- **UI** (`ui/MemoriesUi.kt`): card on the home screen (style, your video, your memories, Make it), tool "Memories" in Story and in a clip's VFX.
- Tests: `MemoriesTest` (files, all styles wide and upright as exports, editing, split, transition, beat, the app's own export, screens, 5 minutes of changing while playing, photo, compound clip). The emulator can't decode 10-bit HEVC into memory, so HDR memories were only checked by calculation.

- Known: on the emulator the first export after the HDR test files can end with DECODER_INIT_FAILED (its HEVC decoder breaks and takes the others with it for a moment).

## v9.15.1 (versionCode 129): Memories without words
The owner: "i didnt ask for the year 2026. just the photos or videos thats it." All words are gone from Memories: title lines, "++ rec", handwriting, the Words button and the fonts. **Don't add words, years or titles to a style unless he asks.** The style "Big year" is gone too (11 styles left; `MemoryStyle.id` is what films save, 9 stays empty and opens as Memory wall). Small clips of the Memory wall keep off the face (`MemoryDirector.place` reads the head from the cut-out); Floating behind has more and larger pictures.

Sharper in the same version: "are these high quality?" Memory videos are now kept in Full HD (`LONG` 1920; 1280 when less than 4 GB is free), photos up to 3200 px (`PHOTO`); before 1280 / 2048. Texture budget 150 MB live / 300 MB export, spare pictures are limited by size. VERSION 5 (older files are swept). Tests m7 + m8 passed on the emulator (one export ended with DECODER_INIT_FAILED in the emulator's own decoder, "Failed to find ColorBuffer"; the same style exported fine in the other runs).

## v9.16.0 (versionCode 130): the person in Memories, 4K quality, every format
The owner: "memories are fine … but the subject is looking like green screen with lowest quality", "there is no clarity of the subject", "if i add my 4k video there should be no quality loss".
- **Cut-out:** RVM ResNet-50 (`rvm50.onnx`, weights stored as 16 bit by tools/prep_models.py, 54 MB in the APK) instead of MobileNet, for Memories only. 1920 px instead of 960, the model looks at 768 px (576 for clips over 25 s). Every picture up to 60 a second: above 40 a second every other one is cut out and the one between is moved with the optical flow. `PersonGate` keeps the main person (and people about as big and sharp) and drops strangers. New file prefix M3, old cut-outs are made again.
- **Drawing (MemoriesGl):** edge colours come from foreground/background estimation in two steps (PARTS: far = 1/8 size, near = 1/2 size), so no halo of the old background; `match` = the person takes on brightness, colour and haze of the place (MEAN passes, 1×1 px); `uClear` = sharpening measured against the person only; `crisp()` = Catmull-Rom for the slow zoom. The paper-like drop shadow is much weaker.
- **Quality:** Memories work with 16 bits a colour in every export (`deep`), memory videos from 4K files are kept in 2.5K, recommended export bitrate 80 Mbit/s for 4K30 (was 50).
- The preview video for the owner was made from a tiny clip enlarged 3 times: **use sharp footage for previews.** PC check of cut-outs: /home/claude/cut (not in the repo).
- **Every format:** "they should support any type of image or video format." `MediaImport.open` stays the single way in. MP4/MOV/MKV with a decoder on the phone go in as they are (now also checked for 10-bit / 4:2:2 H.264 and 4:2:2 HEVC, and for sound the phone can't play); ProRes by the app; everything else by `AnyFormat`: FFmpeg 9.0.3 (LGPL 2.1+, own build: tools/ffmpeg/build.sh, workflow "Converter library", kept in app/src/main/jniLibs, text in assets/licences) **as its own process** (`libffmpeg.so`/`libffprobe.so` are programs; `useLegacyPackaging` must stay on). Files of other apps are handed over through a server on 127.0.0.1 with a secret name. H.264/HEVC in TS or FLV is only repacked; other pictures come uncompressed through a pipe and the phone's encoder makes the copy (`filesDir/imports/name~hash.mp4`). Photos: FFmpeg, then OpenCV, then the JPEG inside a camera raw. Not possible: BRAW, R3D, JPEG XL, protected files. Gallery has "Files". Test: AnyFormatTest (the workflow makes the sample files with tools/ffmpeg/samples.sh).
- Exports try once more when the phone's decoder doesn't start.

## v9.19.0 (134): Into the eye
Owner picked only the first of three suggestions ("only build the first one with highest quality without any bugs"), from still pictures. Style `EYE` (id 15), next to the others.
- **Story** (`EyeScript.kt`): `EyeTimes` (t0–t1 in, t2–t3 out; only settings and length decide; short clips get a quicker flight so the memories keep about 40 % of what is left), `EyeCamera.shot` (logarithmic zoom through key points that never turns back, the eye slides to the middle, pupil closes then opens, `rush` = motion blur). `MemoryDirector.eye` draws the memories (also what is seen through the pupil). Before t0 and after t3 the clip passes untouched.
- **Finding the eye** (`EyeFinder.kt`, plain Kotlin, no Android): MediaPipe's face detectors, face mesh and iris model (Apache 2.0) converted to ONNX by `tools/eye_models.py` (bit-exact to 1e-6), in `assets/eye` (7.5 MB). `EyeTrack.kt`: path of both eyes, blinks bridged, local-linear smoothing, `best` = open (compared with how this person usually looks), sharp, looking at us, first among the pictures the film shows while the camera sets off: there the still takes over at the very same picture (`inCut`, `outCut`), so nothing doubles. `EyeFinder.seek` finds the iris when somebody looks far to the side.
- **The close-up** (`EyePlate.kt`, plain Kotlin): exact iris by gradient (also far in a corner), Real-ESRGAN x4 around it, lids by guided filter, reflections, colour rings (no violet or pink eyes: coated glasses; very dark eyes are brown unless clearly blue), calmer colours in the dark. Kept with the whole still as `p_*.eye`, paths as `e_*.eye`, in the source's own code values, so the shader turns them into light exactly like the running clip (checked: SDR, HLG in HDR, HLG in SDR, difference about 1 of 255).
- **Drawing** (`EyeGl.kt`): the iris fibres are made by a shader (4096 x 512 round the iris, three sizes), so they're sharp in 4K even from a Full HD clip; skin and lids come from the clip with a macro lens' softness.
- Settings: `eye` 0 best 1 left 2 right (as seen in the picture), `eyeAt` share of the run (-1 = soon after the start), "Time for each memory" = `many`, "Speed of the flight" = `speed`. No eye found: memories come and go without the flight, and the panel says so (`eyeNote`).
- Desk harness (not in the repo): the same Kotlin files run on the JVM with Mesa and a Python model server; tried on about 50 faces incl. 30 dark/noisy ones (28 found), turned heads, glasses, blinks, closed eyes. Not tried: a full side view, real phone speed, real 4K HDR clips.
- Tests: MemoriesTest u_eye, v_eyeMore (split, mirrored, frozen, photo upright, nobody), w_eyeLive.

## v9.18.1 (133)
- The first Broken glass is back as it was (`SHARDS`, id 11, sprite kind `SHARD`; drawn pixel for pixel like 9.17.0); the new one is `GLASS`, id 14, "Cinematic glass". Nothing a user has may ever be replaced: new looks are added next to the old ones.
- Cut-out (`M5`): the model looks closer (1280 for clips up to 12 s, 1024 up to 25 s), 4K clips are cut at 2560, and the soft ramp of its outline is made steep (LUT in `makeMatte`). Against pictures with a known outline the mistakes at the edge went from 0.036 to 0.018. In a film finer than the cut-out the PERSON shader makes the outline thinner once more (`uThin`).
- Preview: it had stepped down to half size for heavy effects and stayed there (`play_step`). With Memories it now never goes below 85 %, the remembered step starts again (`play_step2`), large sharp screens get a 1440 preview, and while playing only 7.5 MB of new memory pictures go to the graphics chip per frame.
- Automatic export size: 4K when the memories are 4K, also when the main clip is Full HD.

## v9.18.0 (132)
- Memories: `GLASS` redrawn after the owner's reference picture (layout traced by eye in `Memories.kt` object `Hang`: memories, clear pieces, gems, pieces out of focus, cracks); new styles `JOIN` (12, "Back together") and `GALLERY` (13, "Glass gallery"). Pieces of a sheet fit together exactly (`pane()`, `sheet()`), `MemSprite.pw/ph/px/py` = a piece cut out of a larger picture.
- `MemoriesGl.kt` SPRITE kind 3/4: edges and cracks are thin rods of glass (`rod()`), clear pieces (`clear`), `cut`, `rough`; POST `uSpeck` = glass dust; BACK `uFall` = only the place gets dark, not the glass.
- `MemoriesStore`: pictures kept in three sizes, large = up to 4096 (photos) / 3840 (videos, less when the phone is filling up); new file format (VERSION 7, index at the end, written by several threads). Old files are made again when a project opens.
- Measured on a desk computer: a 1920 wide cut-out costs nothing visible in a 4K film (mean difference at the edge 0.5 of 255), so cut-outs stay at 1920.

## v9.17.0 (versionCode 131): focus, freeze, exact tracing in Memories
Owner: "any possibility to focus and defocus on the subject? also the memories are not tracing the subject perfectly", "give an option to freeze the subject while memories played. just an extra option. dont remove any other options".
- **Tracing.** Cut-outs exist per picture of the file. Slow motion ("smooth", on by default), film motion and frame filling show moments between two pictures, and those used the nearest cut-out, so it jumped while the person glided. Now every cut-out file (prefix M4) also holds the person's own movement to the next picture (`move`, 1/16 size, only the person's motion, spread past their edge), and `MemoryGl.warp` moves both neighbours to the exact moment (`MatteMix`). `PersonGate.close`: small sharp pieces next to the main person (hands, feet, hat) stay. `BACK.open`: behind a large person the blurred place is filled from further away (was a torn dark edge beside hair).
- **Focus** (`focus` 0 all sharp, 1 you, 2 memories, 3 moving; `soft`, `pull`): `MemScene.softBack/softMe`, `MemShaders.LENS` (44-tap disc, bright points stronger), every layer blurred by itself. Shown only where the person is cut out.
- **Freeze** (`freeze` 0 moves, 1 from `freezeAt`, 2 all the time in the pose of that moment): `FreezeShot` keeps the very picture that is on its way when the film plays into the moment, else reads it from the file in full size and HDR like CrossTransition does. Split clips share one still (`stillUs`, `stillMatte`). The clip's own sound goes on.
- Tests: MemoriesTest o_trace (somebody crosses a green room: green at the edge = tracing error), p_freeze.
