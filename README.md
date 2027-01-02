<p align="center">
  <img src="app/ui/logo.svg" width="64" height="64" alt="EzWEBP logo">
</p>

<h1 align="center">EzWEBP</h1>

<p align="center">
  A minimal Windows &amp; Android app to download videos &amp; GIFs from X / Twitter and more, crop, trim on a visual timeline, resize, and optimize them into lightweight WebP or GIF files — complete with a built-in Library and Windows 7TV Emote Maker.
</p>

---

## Features

- **Download from anywhere** — Paste links from X / Twitter (`x.com`, `twitter.com`, `fxtwitter.com`, `vxtwitter.com`, multi-clip posts, and GIFs), Reddit, YouTube, TikTok, Giphy, Tenor, or direct media URLs. Supports drag-and-drop for local videos, GIFs, WebPs, and PNG/JPG image sequences, plus the **Android Share Sheet**.
- **Visual Trim Timeline & Interactive Crop** — Segra-style timeline across **Converter**, **Emote Maker**, and **Library Trim** on both Windows and Android: time ruler, dimmed cut-out zones, bold draggable bracket handles, scrubbable vertical playhead cursor, Play/Pause, **`Set Start`** / **`Set End`** at playhead, and frame-accurate scrubbing for videos, GIFs, and animated WebPs. Includes a rule-of-thirds crop overlay with aspect-ratio presets (`Free`, `1:1`, `16:9`, `4:3`, `9:16`).
- **Resize, Optimize & Discord Upload Limit Presets** — Sticky percentage slider (snaps to `25%`, `50%`, `75%`; hold `Shift` for free drag), quick width presets, aspect-ratio lock, 1-click presets (`Crisp`, `Balanced`, `Small`, `Tiny`), **Discord upload limit presets** (`Non-Nitro 20 MB`, `Nitro Basic 50 MB`, `Full Nitro 1 GB`, or `No limit`) with smart multi-stage auto-optimization, original FPS readout, lossless mode, frame skipping, and custom target size.
- **7TV Emote Maker & Emotes Library (Windows)** — Dedicated **Emote Maker** tab with popular 7TV size presets (`128×128`, `256×128`, `312×128`, `384×128`) plus custom `W × H`, Stretch / Contain / Crop fit modes (with interactive drag-to-reposition panning), visual Crop & inline Trim timeline, 7TV limit checks (`7 MB`, `1000×1000`, `1000 frames`), live `1× / 2× / 4×` chat preview, and auto-save into a dedicated **Emotes** section in Library.
- **Creative & Original Export Options** — Inside **More options**: **Boomerang (ping-pong) loop**, playback speed, loop count, reverse playback, and optional **GIF export** — plus **Save Original** to export the raw source file untouched.
- **Built-in Library & Favorites** — Real folders under `%USERPROFILE%\Pictures\EzWEBP` on Windows (configurable in Settings) and local/device storage on Android. Direct **`+ Add`** WebP/GIF import, one-click **`Add to Library`** for loaded `.webp` files, auto-save to Library by default (with subtle first-convert popouts), lossless instant WebP Library trimming, dedicated **★ Favorites** rail, hover-to-play animated thumbnails, search & sort, inline rename, drag-to-folder, bulk **Select** for move/delete, and **Open in Editor** with in-place **Save Changes**.
- **Hardware & Multi-Core Acceleration + Instant Cancel** — Zero-disk FFmpeg `rawvideo` RGB24 streaming pipe with 16-thread parallel `libwebp` encoding and a decode-once Target-KB optimizer (guarded by a 512 MB RAM cap) on Windows; hardware `MediaCodec` streaming with 2×2 quad YUV420→ARGB conversion, single-allocation zero-copy WebP muxing, and multi-core encoding on Android; plus instant cancellation for active conversions (and Android downloads).
- **1-Click Copy, Platform-Smart Auto-Updates & Unified UI** — Copy outputs straight to your clipboard, custom frameless Windows command bar, unified **EzWEBP Emerald** dark/light theme across both platforms, interactive spotlight tour, and automatic What's New popups after feature updates.

---

## Performance Benchmarks

Measured on identical synthetic inputs (Balanced effort, `q=75`) comparing:
- **Windows PC**: 8-core / 16-thread desktop CPU (`Ryzen 7 9800X3D`)
- **Android Phone**: 8-core mobile SoC (`Snapdragon SM8850`, Android 17)

### Launch times *(median of 3 runs)*
| Metric | Windows PC | Android Phone |
| --- | --- | --- |
| **Cold launch** | `0.26s` server boot + `0.10s` webview import *(`~0.35s` backend+UI init)* | **`0.26s`** (`256 ms`) |
| **Warm resume** | — | **`0.02s`** (`19 ms`) |

### v1.7.0 Engine Speedups *(Windows Before vs. After)*
| Workload | Before (`v1.6.x`) | After (`v1.7.0`) | Speedup | What changed |
| --- | --- | --- | --- | --- |
| **Library WebP Trim** (`80f → 41f`, lossless) | `744 ms` | **`4.9 ms`** | **151.9× faster** | Zero-decode RIFF `ANMF` frame slicing |
| **Target-Size Auto-Optimize** (`720p → 720p`, `600 KB`, 80f) | `84.99s` | **`1.18s`** | **71.7× faster** | Decode-once + 16-thread probes + 512 MB RAM streaming guard |
| **360p MP4 (3s) Boomerang → WebP** (`480w`, `15 fps`) | `0.72s` | **`0.18s`** | **4.1× faster** | Zero-disk `rawvideo` RGB24 pipe + 16-thread `libwebp` |
| **720p MP4 (6s) → WebP** (`480w`, `15 fps`) | `0.72s` | **`0.20s`** | **3.5× faster** | Zero-disk `rawvideo` RGB24 pipe + 16-thread `libwebp` |
| **Animated WebP Metadata Probe** (`80f` / `400f`) | `1.04 ms` | **`0.34 ms`** *(0.73 ms @ 400f)* | **3.1× faster** | Zero-decode binary RIFF/GIF header scanner |
| **720p MP4 (4s) → WebP** (`480w`, `20 fps`, 80f) | `634 ms` | **`241 ms`** | **2.6× faster** | Pipelined streaming decode/encode (`43 Mpx/s`) |
| **Video → WebP** (`drop_every=2`, 40f) | `406 ms` | **`158 ms`** | **2.6× faster** | Streaming pipe + parallel encode |
| **Full Windows Test Suite** (`88` tests) | `105.3s` | **`20.9s`** | **5.1× faster** | End-to-end conversion & probe acceleration |

*(Android `v1.7.0` native engine upgrades — JVM micro-benchmarks: `14.0 ms/frame` 1080p 2×2 quad YUV420→ARGB with hoisted rotation, `1.23 ms` single-allocation zero-copy 50-frame WebP muxing, `71.4 ms` allocation-free 16-frame GIF median-cut, lossless RIFF WebP trim, and parallel Target-KB downscaling.)*

### Compression speed & output size
| Clip | Input | Windows (`v1.7.0`) | Android (`v1.6.0` baseline) | Speed ratio | Output size (Win / And) |
| --- | --- | --- | --- | --- | --- |
| **720p MP4 (6s) → WebP** (`480w`, `15 fps`) | `2.21 MB` | **`0.20s`** | `2.08s` | **10.2×** faster on PC | `516 KB` / `565 KB` |
| **Animated GIF (80f) → WebP** (`480×360`) | `117 KB` *(Win)* / `188 KB` *(And)* | **`0.20s`** | `0.29s` | **1.5×** faster on PC | `77 KB` / `125 KB` |
| **720p MP4 (4s) → GIF** (`360w`, `12 fps`) | `1.50 MB` | **`0.41s`** | `2.45s` | **6.0×** faster on PC | `410 KB` / `317 KB` |
| **360p MP4 (3s) Boomerang → WebP** (`480w`, `15 fps`) | `293 KB` | **`0.18s`** | `0.83s` | **4.7×** faster on PC | `520 KB` / `395 KB` |

*(Windows `v1.7.0` uses zero-disk `rawvideo` piping with 16-thread `libwebp` encoding; Android numbers reflect the `v1.6.0` on-device `SM8850` baseline prior to `v1.7.0`'s Android native optimizations.)*

---

## Download & Install

### Option 1: Windows Installer *(Recommended)*
1. Download **`EzWEBP-Setup-vX.X.X.exe`** from the **[Releases](https://github.com/ArtonGX/EzWEBP/releases)** page.
2. Run it — no Python and no admin password needed. It adds Start Menu & optional Desktop shortcuts and uninstalls cleanly from Windows Settings.
3. Future updates install in one click straight from inside the app.

### Option 2: Portable App
1. Download **`EzWEBP-vX.X.X-win64.zip`** from the **[Releases](https://github.com/ArtonGX/EzWEBP/releases)** page.
2. Extract it anywhere and run **`EzWEBP.exe`**.

### Option 3: Android App
1. Download **`EzWEBP-vX.X.X-android.apk`** from the **[Releases](https://github.com/ArtonGX/EzWEBP/releases)** page.
2. Open the APK on your Android phone (Android 9+) to install.
3. Share any link, video, GIF, or image straight from other apps into **EzWEBP** — includes full visual Trim timeline, Crop, sticky Resize slider, Discord upload presets, Save Original, Boomerang, WebP/GIF export, folder Library with Favorites & bulk select, optional local-only X sign-in, and in-app GitHub auto-updates.

### Option 4: Run Windows from Source
Requires **Windows 10/11** and **Python 3.10+** *(check "Add Python to PATH" during installation)*.

1. Clone or download this repository.
2. Double-click **`launch.bat`**.
   - First run sets up a local `.venv` and installs dependencies automatically.
   - Subsequent runs open immediately with no console window.

---

## Tips

- **Age-restricted or login-gated X / Twitter posts**: On Windows, open **Settings → Browser cookies** and select your browser (`Chrome`, `Edge`, `Firefox`, or `Brave`). On Android, use the optional local-only **Settings → X / Twitter account → Sign in** (public posts still fetch anonymously).
- **Keyboard shortcuts (Windows)**: `Ctrl+V` pastes a URL, `Enter` fetches, `Space` plays/pauses the trim timeline, `I` / `O` sets Start / End at the playhead, `←` / `→` nudges the playhead (`Shift` for larger jumps), `Ctrl+Enter` converts/saves, `Ctrl+S` saves as, `Shift` disables resize slider snap, `Esc` closes modals or exits Crop/Select mode.
- **First launch on Windows**: If Windows SmartScreen pops up for the unsigned installer, click **More info → Run anyway** (only needed once — in-app updates skip this afterwards).

## Updating

- EzWEBP automatically checks GitHub for updates on startup (platform-smart: Windows only checks desktop releases, Android only checks APK releases). You can also click **Settings → Check for updates**.
- Click **Update now** to download, apply, and restart automatically on the latest version.
- Source installs can also run **`update.bat`** to pull the latest changes and update `yt-dlp`.

---

## License

Licensed under the [MIT License](LICENSE).
