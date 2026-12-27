# OwnlyVault

A personal, offline, Instagram-Reels-style short-form video vault for Android built with Kotlin + Jetpack Compose (`minSdk 26`, `targetSdk 35`), styled in pure AMOLED pitch-black `#000000` and Apple-inspired Liquid Glass surfaces.

Repository: [`onlyillegal/ownlyvault`](https://github.com/onlyillegal/ownlyvault)

## Key Features
- **Strictly Two Categories (SFW & NSFW):** Zero clutter, zero fake social counters, zero text labels on the floating 3-icon Liquid Glass dock.
- **Add-First Launch:** Every cold launch opens on the center **Add** screen with one-tap clipboard detection and instant category queuing.
- **Gallery-Invisible Storage:** Downloads and thumbnails live exclusively in app-private storage (`filesDir/vault/sfw/` and `filesDir/vault/nsfw/`) with `.nomedia` and backup exclusions. Zero writes to `MediaStore`, `DCIM`, or `Movies` unless explicitly exported.
- **Explicit Save to Gallery:** Copy individual clips (or multi-selected batches in 3-column grid mode) into `Movies/OwnlyVault/` via `MediaStore` `IS_PENDING` without storage permissions.
- **Extraction Engine:** Powered by `youtubedl-android` (`library` + `ffmpeg`) behind a clean `VideoExtractor` interface, with anonymous-first extraction for Instagram & YouTube, one-tap nightly `yt-dlp` updates, and an in-app WebView session login / Netscape cookie exporter.
- **Share Sheet & Direct Share:** Translucent `ShareReceiverActivity` overlay (`ACTION_SEND`) plus four `ShortcutInfoCompat` Direct Share targets (Vault, Private, Music, Gallery) with ranking signals.
- **Reels-Grade Playback:** Single pooled Media3 `ExoPlayer` instance with cached thumbnail pre-frame overlay, tap-to-mute, right-edge hold for `2×` speed, double-tap favorite, scrubbable bar, Loop / Auto-Next toggle, Frame PNG export, and `.m4a` audio extraction.
- **NSFW Privacy Hardening:** Mandatory confirmation gate (+ optional Biometric / Device PIN prompt), dynamic `FLAG_SECURE` whenever NSFW confirmation, feed, grid, or export prompts are active, and automatic lock on `ON_STOP`.

## Automated APK Builds
Every push to `main` triggers [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml), which compiles, verifies the signature, publishes a GitHub Release (`OwnlyVault Build #<run_number>`), and uploads `ownlyvault-debug-apk` as a downloadable GitHub Actions artifact.
