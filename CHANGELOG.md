# Changelog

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
