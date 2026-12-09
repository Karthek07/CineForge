# CineForge — round 1

A personal cinematic video editor for Android (built for the Galaxy S25 Ultra).

## What's in round 1
- **Import** any video from your gallery (4K, 8K, HDR10+)
- **18 cinematic looks** with a strength slider: Teal & Orange, Blockbuster, Warm Film, Cool Film,
  Bleach Bypass, Noir, Neo Noir, Moody Forest, Vintage 70s, Night Blue, Desert Gold, Pastel Dream,
  Matte Fade, Cyber Neon, Silver Mono, Arctic, Golden Hour, Thriller
- **Custom LUTs**: import any 3D `.cube` file (from Resolve, packs you own, etc.), up to 65³
- **Light**: exposure (linear light), contrast, highlights, shadows, whites, blacks
- **Color**: temperature, tint, saturation, vibrance
- **Color wheels**: shadows / midtones / highlights
- **Film**: organic animated grain + grain size, halation, bloom, Pro-Mist diffusion, matte fade, vignette
- **Lens**: sharpening, chromatic aberration, cinema bars (1.85 / 2.00 / 2.39 / 2.76)
- **Trim** + remove audio
- **Hold "before"** to compare with the original
- **Export** at the clip's full resolution (4K → 4K, 8K → 8K), HEVC, up to ~200 Mbps,
  10-bit HDR kept (or converted to standard video), saved to `Movies/CineForge`

Engine: one GPU shader pass at full resolution (16-bit float for HDR), anti-banding dither,
same code for preview and export. Built on Media3 1.11.1 (latest stable), AGP 9, Kotlin 2.2,
Compose, Android 16 SDK.

## Build & install (first time ≈ 30–60 min, mostly downloads)
1. Install **Android Studio** (free): https://developer.android.com/studio
2. Unzip this folder somewhere simple, e.g. `C:\CineForge`.
3. Android Studio → **Open** → pick the `CineForge` folder. Wait for "Gradle sync" to finish
   (bottom bar). If it offers to install an SDK or accept licences, accept.
4. On the S25 Ultra: Settings → About phone → Software information → tap **Build number 7 times**.
   Then Settings → Developer options → turn on **USB debugging**.
5. Connect the phone by USB, tap **Allow** on the phone.
6. In Android Studio, select your phone at the top and press the green **Run ▶** button.
   CineForge appears on your phone.

**For the smoothest app:** Build → Select Build Variant → `release`, then Run.

If Android Studio shows a red error, copy the error text and send it to Claude.

## Notes
- Live preview updates while playing; when paused, the frame refreshes after each change.
- HDR grading is marked beta in round 1. Round 2 adds: ND / motion blur, speed ramps,
  transitions, light leaks, more VFX, downscale/upscale export options, saved presets.
