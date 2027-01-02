# Changelog

## v1.7.0
### Performance & Engine Overhaul (Windows & Android)
- **71.7× Faster Target-Size Auto-Optimizer (Windows)**: Rebuilt target-KB / Discord upload-limit optimization to decode video frames once into a shared in-memory buffer and run physics-seeded 16-thread probes (`84.99s` → `1.18s` on 720p 4s `target_kb=600`), guarded by a **512 MB RAM cap** that automatically falls back to bounded 16-thread streaming probes on long or high-resolution clips.
- **151.9× Faster Lossless Library WebP Trimming (Windows & Android)**: Trimming full-canvas animated WebPs now slices raw RIFF `ANMF` frame chunks directly without decoding or re-encoding pixels (`744 ms` → `4.9 ms` on Windows, zero generation loss), with automatic multi-core fallback for delta-blended frames.
- **Zero-Disk 16-Thread Video-to-WebP Pipeline (Windows)**: Replaced temporary PNG extraction on disk with a backpressured FFmpeg `rawvideo` RGB24/RGBA pipe feeding up to 16 parallel `libwebp` workers (`0.72s` → `0.20s` on 720p 6s MP4 → WebP, `0.72s` → `0.18s` on Boomerang → WebP, and `2.6×` faster frame-skipping encodes). `Max` effort retains `libwebp_anim` inter-frame sub-rectangle compression.
- **Zero-Decode Media Probing & Faster Local UI Transport (Windows)**: Added O(chunks) binary RIFF WebP and GIF header scanners (`1.04 ms` → `0.34 ms` on 80-frame WebPs, `0.73 ms` at 400 frames), enabled `TCP_NODELAY` on the local HTTP bridge, eliminated redundant frame copies, and fixed cancel-event propagation during single-pass conversions.
- **Android Native Engine Acceleration**: Upgraded `HardwareVideoDecoder` to 2×2 pixel-quad BT.601 YUV420→ARGB with hoisted rotation loops and reusable scratch buffers (`14.0 ms/frame` at 1080p), rewrote `WebpMuxer` to a single-allocation zero-copy RIFF muxer (`1.23 ms` for 50 frames), made `GifEncoder` median-cut quantization allocation-free with a shared daemon thread pool, and added parallel frame downscaling + analytical ratio skipping to Target-KB optimization.

## v1.6.3
### What's New & Improvements
- **Direct `+ Add` Import in Library (Windows & Android)**: Added a **`+ Add`** button in the Library toolbar to import one or more existing `.webp` or `.gif` files straight into the active folder (or Unsorted) without going through the Converter.
- **One-Click `Add to Library` for Loaded WebPs (Windows & Android)**: Opening or fetching a file that is already a `.webp` now shows a direct **Add to Library** shortcut (stage toolbar on Windows, action pill on Android) to save it straight to your Library without re-converting.
- **Auto-Save to Library Default & Subtle First-Convert Popouts (Windows & Android)**: Enabled Auto-save to Library by default on Windows (matching Android), and added subtle, non-blocking floating popout cards after your first converted WebP to confirm auto-save (`Keep on` / `Turn off`) and optionally turn on Auto-copy (`Yes, turn on` / `No thanks`).
- **Emote Maker Library Hover-to-Play (Windows)**: Animated items in **Emote Maker → From Library** now stay paused on their first frame with a `▶` badge and only play the hovered or focused card, matching the main Library.

## v1.6.2
### Fixes
- **Trimmed Animated WebP / GIF Playback (Windows & Android)**: Playing a trimmed or scrubbed animated WebP/GIF now loops strictly inside your `[In, Out]` selection in lockstep with the playhead (with browser-cached versioned frame responses on Windows and in-memory `MediaScrubSession` frame playback on Android) instead of replaying the full source clip.
- **Source / Output Tab & MP4 Loop Sync (Windows & Android)**: Pausing/syncing the source timeline when viewing `WebP Output` / `Output`, automatically switching back to `Source` on any timeline interaction, fixing MP4 `<video>` start-trim wrap-around (`In > 0`), and preserving paused state in Emote Maker.

## v1.6.1
### Fixes & Performance
- **10×–30× Faster Timeline Scrubbing (Windows & Android)**: Single-pass background frame pre-caching and single-flight request coalescing for animated WebP/GIF scrubbing across Converter, Emote Maker, and Library Trim, coalesced `fastSeek()` video scrubbing on Windows, and a persistent reusable `MediaScrubSession` (`360px` sync frames while dragging, `720px` exact on release) plus in-memory GIF/WebP scrub caching on Android.
- **Filmstrip Thumbnails Everywhere (Windows & Android)**: Added horizontal filmstrip thumbnail strips inside Converter, Emote Maker, and Android Editor/Library Trim timelines, plus fixed left-edge clipping on the `0:00` ruler label.

## v1.6.0
### What's New
- **Visual Trim Timeline Everywhere (Windows & Android)**: Upgraded **Converter**, **Emote Maker**, and **Library Trim** on both platforms to a unified timeline with a time ruler, dimmed hatched cut-out zones, bold draggable trim brackets, scrubbable high-contrast vertical playhead cursor, Play/Pause, **`Set Start`** / **`Set End`** at playhead, live `Clip` duration pill, frame-accurate animated GIF/WebP scrubbing, and keyboard shortcuts (`Space`, `I`, `O`, `←`/`→`).
- **Unified EzWEBP Emerald Color System (Windows & Android)**: Reworked and aligned every theme token hex-for-hex across Editor, Library, Emote Maker, and Trim Timeline to match the brand logo across Dark and Light themes.
- **Smooth Android Timeline Scrubbing**: Replaced gesture-cancelling drag handlers with a continuous 1:1 touch loop and a conflated decode queue (`OPTION_CLOSEST_SYNC` during drag, exact `OPTION_CLOSEST` on release).
- **Cross-Platform Benchmarks**: Added real measured Windows vs. Android launch and conversion benchmarks to `README.md`.

## v1.5.0
### What's New
- **Discord Upload Limit Presets (Windows & Android)**: Choose your Discord plan at startup or in **Settings** (`Non-Nitro · 20 MB`, `Nitro Basic · 50 MB`, `Full Nitro · 1 GB`, or `No limit`) to automatically optimize quality, dimensions, and frame rate to stay under your limit. Shows the active limit above **Convert** with a 1-click **No limit** override for any clip.
- **Save Original File (Windows & Android)**: Download or save the untouched source media (`.mp4`, `.gif`, `.png`, `.webp`, etc.) directly without converting it first.
- **7TV Emote Maker & Emotes Library (Windows)**: New **Emote Maker** tab next to Library with 7TV presets (`128×128` Standard Box, `256×128` Wide, `312×128` Extra Wide, `384×128` Mega Wide) plus custom `W × H`, **Stretch to fit** / **Contain** / **Crop** modes (with interactive drag-to-reposition panning in Crop mode), visual **Crop** & inline **Trim**, 7TV limit checks & auto-fit (`7 MB`, `1000×1000`, `1000 frames`), live `1× / 2× / 4×` chat preview, Converter/Library handoffs, saved preferences, and automatic saving into a dedicated **Emotes** section in Library.
- **Optional Sign in to X (Android)**: Optional local-only X sign-in in **Settings → X / Twitter account** (and directly from restricted link errors) to fetch age-restricted posts on mobile with your own account, plus one-tap **Sign out** and clearer error hints. Public posts still fetch anonymously without using your account.

## v1.4.3
### Fixes (Android)
- **Built-In MP4 Demuxer for X / Twitter Clips**: Added a pure-Kotlin MP4 demuxer that bypasses Android's `MPEG4Extractor` when it rejects `Twitter-vork` / `iso5` MP4 containers (fixing `640×360 · 1.0s` blank previews and "Could not decode any frames" on X/Twitter GIF MP4s like `320×244`), plus `FileDescriptor` loading and raw `ByteBuffer` YUV fallback.

## v1.4.2
### Fixes (Android)
- **Twitter / X GIF & Odd-Resolution MP4 Decoding Fixed**: Added automatic Google software `MediaCodec` streaming fallback (`c2.android.*`), edit-list (`elst`) timestamp anchoring, `MediaExtractor` metadata fallback, and `getFrameAtIndex` fallback so small/odd-dimension X/Twitter GIF MP4s (like `320×244`) always decode cleanly instead of failing with "Could not decode any frames".
- **Platform-Smart Android Updater**: Android now checks only releases that include an `.apk` asset, so Windows-only releases (like `v1.4.1`) never trigger mobile update prompts.

## v1.4.1
### What's New (Windows)
- **Custom Frameless Toolbar**: Replaced the standard Windows titlebar with a unified custom command bar featuring integrated Minimize, Maximize/Restore, and Close controls, native-smooth dragging, drag-down restore from maximized, drag-to-top snap, and 8-edge resizing.
- **Platform-Smart Updates**: Windows and Android now check updates independently by platform release assets, so Windows-only releases won't prompt Android devices (and vice versa).

## v1.4.0
### What's New
- **Hardware & Multi-Core Acceleration (Windows & Android)**: Android now streams video frames in a single hardware `MediaCodec` pass (skipping unsampled frames on hardware with automatic `MediaMetadataRetriever` fallback) and runs frame crop/resize, WebP encoding, and GIF quantization/LZW across up to 6 CPU cores. Windows now runs multi-core parallel animated WebP encoding (Fast/Balanced effort; Max keeps inter-frame size minimization), parallel frame crop/resize, parallel GIF quantization, and multi-threaded `ffmpeg` (`-threads 0`).
- **Instant Cancel Button**: Cancel long conversions immediately on both Windows and Android — plus cancel active link downloads on Android — without closing the app.

### Conversion Speed Comparison (Old vs. New)
- **Animated WebP re-encode (120 frames, 640×360, Balanced — Windows 8 workers)**: `1.11s` → `0.31s` (**3.6× faster**)
- **GIF → WebP resize & convert (100 frames, 720p → 480p — Windows 8 workers)**: `0.94s` → `0.27s` (**3.4× faster**)
- **Video Boomerang to WebP (6s 720p → 480p, 15 fps, ~178 frames — Windows 8 workers)**: `2.84s` → `0.88s` (**3.2× faster**)
- **Animated GIF export (80 frames, 480×360 — Windows 8 workers)**: `0.27s` → `0.14s` (**1.9× faster**)
- **MP4 → WebP direct video (10s 1080p → 480p, 15 fps — Windows multi-threaded ffmpeg)**: `0.78s` (kept GPU-to-RAM readback off to avoid a 22% slowdown on Windows)
- **Android Video & Multi-Core Pipeline**: Replaces per-frame keyframe seeking (`MediaMetadataRetriever`) with single-pass hardware `MediaCodec` streaming plus up to 6-core parallel crop/resize, WebP, and GIF encoding.

### Fixes
- **Android Library Storage Hardening**: Added a writability probe with automatic internal-storage fallback and error-safe auto-save so conversions never crash on restricted or mismatched external folder permissions.

## v1.3.1
### Fixes & Polish
- **Redesigned Android Icon**: Updated the Android adaptive launcher icon to the new **Dark Glass Stack** design sized cleanly for circular and rounded-square launchers (with Material You monochrome support).
- **Android Settings & Trim Sheets Fixed**: Pinned sheet headers, added status-bar padding and drag handles, and tightened spacing so sheets never overlap the status bar or block taps.
- **Android Media Engine Fixes**: Fixed animated WebP `ANMF` frame disposal order, accurate source frame mapping when trimming >180-frame animations, EXIF orientation on portrait phone photos, and highest-bitrate MP4 variant selection on X / Twitter links.
- **Android Library & Resize Polish**: Added custom `W × H` sizing dialog, **Default save folder** in Settings, **Move to folder…** in card menus, long-press **Rename / Delete** on custom folder chips, and What's New persistence on dismiss.
- **Windows Polish**: Pressing **New** clears prior fetch errors cleanly, and theme toggling behaves consistently across modes.

## v1.3.0
### What's New
- **Android App**: Native Android companion app (`EzWEBP-v1.3.0-android.apk`) with Share Sheet support, visual Crop & Trim, sticky Resize slider, Optimize + Target file size, Boomerang, WebP/GIF export, folder Library with Favorites & bulk select, and in-app APK auto-updates.
- **Library Favorites**: Star any clip in your Library to pin it into the dedicated **★ Favorites** filter rail (synced across renames, moves, and folder changes).
- **Auto-Copy After Convert**: Optional setting in **Settings** to automatically copy finished outputs right after conversion.
- **Interactive Guided Tour**: Spotlight tutorial that steps across Converter and Library and highlights each button directly.
- **Automatic What's New Popup**: Shows a quick summary of new features automatically after updating to a feature release (or anytime by clicking the version badge in Settings).
- **Polish & Fixes**: Clears the previous fetch link when pressing **New**, 2-click confirm for bulk deletes, GIF-aware Library copy, and short-clip boomerang guard.

## v1.2.1
### Fixes
- **File & Folder Dialogs Fixed**: Fixed **Open**, the dropzone, **+ Add**, **Save As…**, and **Browse** buttons not opening the Windows file picker (fixed an invalid filter string and ran dialogs on the Windows UI thread, with a safe browser picker fallback).
- **Cleaner In-App Updater**: Fixed git-based updates failing when upstream branch tracking isn't configured, stripped noisy git fetch text from error messages, and clamped long toast/status messages so they stay compact.

## v1.2.0
### What's New
- **Windows Setup Installer**: Per-user `EzWEBP-Setup.exe` installer (no Python or admin password needed) with Start Menu & optional Desktop shortcuts and clean uninstall.
- **1-Click In-App Auto-Updater**: Standalone installer and portable builds now download, apply, and restart automatically on the latest version straight from inside EzWEBP.
- **Automated Release Builds**: GitHub Actions builds and publishes both the Setup installer and portable ZIP automatically on version tags.
- **Updated Guide & README**: Refreshed the 4-step first-run tutorial and user-facing README to cover all new tools.

## v1.1.0
### What's New
- **Hover-to-Play in Library**: Animated cards rest on cached first-frame thumbnails and play smoothly on hover (toggleable in **Settings → Folders & Preferences**).
- **Boomerang (Ping-Pong) Loop**: Seamless forward-and-back loop option inside **More options** for videos, GIFs, WebPs, and image sequences.
- **GIF Export**: Optional **GIF** output format in **More options**, with full Library support (hover-to-play, rename, move, Trim, and switching between `.webp` and `.gif` when editing).
- **Decluttered Save Menu**: Clear auto-save / save status strip with quick **View** / **Show** links, a crisp ready animation on **Copy**, and collapsible rename/extra save options.
- **UI & Polish**: Semantic hover colors across actions, original FPS shown in the FPS box placeholder, sticky Resize slider snapping (`25%` / `50%` / `75%`, hold `Shift` for free drag), and **Open in Editor** naming throughout.

## v1.0.2
### What's New
- **Library Edit Mode**: Opening a saved WebP from Library now shows **Save Changes**, **Save as Copy**, and **Back to Library**, safely overwriting the original file in place without creating duplicates.
- **Visual Trim Bar for Animated WebPs & GIFs**: The dual-range trim slider now appears directly below the preview when editing animated WebPs and GIFs.
- **Faster Re-encoding**: Animated WebP encoding is up to ~15× faster at Fast and Balanced effort levels, with live frame progress updates.

## v1.0.1
### What's New
- **Interactive Visual Crop Editor**: Draggable/resizable rule-of-thirds crop overlay with aspect-ratio presets (`Free`, `1:1`, `16:9`, `4:3`, `9:16`) and numeric `X / Y / W / H` inputs.
- **Public X / Twitter Download Fix**: Tries anonymous `yt-dlp` and `fxtwitter` fallback before reading browser cookies, avoiding cookie-database lock errors while browsers are open.

## v1.0.0
### Initial Release
- Download videos & GIFs from X / Twitter and other sites, resize and optimize into WebP (with Target file size cap), built-in folder Library with bulk select/move, frame-by-frame Trim editor, 1-click clipboard copy, dark mode default, first-run tutorial, and GitHub update checker.
