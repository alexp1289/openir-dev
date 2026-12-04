# OpenIR

Fast, 100 % offline, MIT-licensed thermal imaging studio for Windows, Linux and Android.
No accounts, cloud sync, telemetry or splash screen: it launches straight into the live view, or into a
**simulated Demo Mode** (moving hot/cold spots, strict native 25 Hz) when no camera is attached.

Supported hardware: Thermal Master **P3** (`3474:45A2`, 256×192) and **P1** (`3474:45C2`, 160×120).
Other cameras plug in by adding a `ThermalCameraDriver` + `CameraDeviceProfile`.

## Features

**Phase 1:** driver architecture (`ThermalMasterDriver`, `DemoCameraDriver`, lock-free triple buffer, 2 s auto-reconnect),
Material 3 UI (system dark/light, Material You on Android 12+), auto-hiding edge HUD (10 s default), nine palettes + invert,
°C/°F/K, spot / min / max markers, PNG snapshots (+ optional `.oir` raw sidecar), persisted settings, folder pickers.

**Phase 2:**

| Area | What you get |
|---|---|
| Android storage | With **All Files Access** (asked once on first launch, sideloaded builds only) files go to `/storage/emulated/0/OpenIR` (`/Photos` + `/Videos` when *Separate photo and video folders* is on). Denied → falls back to `Pictures/OpenIR` (MediaStore). The **Save Folder** picker in Settings (SAF: SD card, USB OTG) always wins when set. |
| Files (HUD button) | Opens the save folder: on Android tries Files / Documents UI directly on the active folder, then a Documents UI picker positioned there. |
| **Diagnostics** | A privacy-safe `OpenIR_Log_YYYY-MM-DD_HH-mm-ss.txt` is written to the save folder (`/OpenIR` by default), capped at 500 KB per file (newest 5 kept). It records app version, OS / device model, screen orientation, USB attach/detach with VID/PID, interface/endpoint layout, permission results, camera handshake, stream start/stop, NUC / gain commands, errors and crash stack traces. Never photos or thermal pixels. Settings → *Diagnostics / Report an Issue*: **Send Debug Log** (Android share / email sheet) and **Clear Logs**. |
| Navigation | Android Back (and `Esc` on desktop) closes Settings / Calibration / the camera panel and returns to the live view. |
| Spot S1 | Tap-to-place S1 is clamped to the visible image, clear of the scale bar; its label never overlaps the bar. |
| **MP4 recording** | The shutter's **Video** mode (hotkey `R`) writes H.264 MP4 at the native 25 Hz: MediaCodec/MediaMuxer on Android, JavaCV/FFmpeg on Windows/Linux. One encoded frame per genuine sensor frame (real timestamps, no interpolation; NUC pauses show as a hold). Optional HUD overlay + scale bar in the video, optional synchronized radiometric stream (`.oirs`, raw 16-bit matrix per frame). Saved to the video folder (or the unified folder). Red `REC mm:ss` badge stays visible when the HUD hides. |
| **Temporal denoising** | Settings → Image quality: `Off` (default, raw zero-latency) / `Low (2-frame)` / `High (4-frame)`. Motion-gated per pixel and reset on scene change, NUC or gain change, so there is no ghosting. Snapshots' `.oir` and `.oirs` always store the unfiltered sensor data. |
| **Calibration & emissivity** | **Settings → Calibrate** (full-screen page). Presets: Matte Tape / PCB 0.95, Skin 0.98, Oxidized Metal 0.80, Bare Solder / Copper 0.15, or custom 0.01–1.00; reflected ambient, distance and humidity. Per camera **and** gain: manual offset, **1-point** and **2-point** wizards (reference temperature + capture on S1 or the centre), *Reset to factory defaults* (slope 1.0, offset 0.0). A `CAL` badge shows only while a non-default correction is active. |
| **3D surface** | HUD **3D View** button (hotkey `3`): software-rendered elevation mesh from the native matrix with the active palette. Drag to orbit, pinch / wheel to zoom, double-tap to reset. |
| **Visible-light overlay** | Settings → *Camera overlay & alignment…*: USB webcam (desktop, FFmpeg v4l2 / DirectShow) or device camera (Android, Camera2; the CAMERA permission is requested only when you first enable it). Picture-in-Picture window or alpha overlay, edge-only outline, mirror, opacity and X / Y / scale alignment sliders. |
| **Profiles** | Settings → *Export profile* writes every setting (including per-camera calibration) to a `.json` in your save folder; *Import profile* restores it. |
| **Windows USB helper** | Settings → *USB driver helper…* checks whether the camera uses WinUSB, can bind it with a bundled `wdi-simple.exe` (UAC prompt) or points you to Zadig, and can restore the factory driver. |

### Controls
| Key | Action | | Key | Action |
|---|---|---|---|---|
| `Space` | Snap photo | | `L` | Lock / unlock span |
| `R` | Start / stop recording | | `P` | Next palette |
| `N` | NUC shutter | | `H` | Hide / show HUD |
| `3` | 2D / 3D view | | `Esc` | Back to live view |

**Shutter:** a Photo | Video toggle plus a camera-style shutter button (centred under the viewport in portrait, in the right-hand rail in landscape). Photo: ring + solid disc, flashes on capture. Video: red dot; while recording it morphs into a stop square with a live `MM:SS` badge and the toggle is locked.

Settings opens with a collapsible **Controls & Help Guide** (plain-language cards with a "When to use it" tip for every control). Tapping the colour bar cycles palettes.

**Beginner aids:** a one-time Quick-Start welcome card (re-openable from Settings → Controls & Help Guide); a tappable surface chip (`ε 0.95 Matte`) in the top status pill with quick presets; a *High Temp — Switch to Low Gain* hint near the High Gain ceiling; a *Flip 180°* toggle (status pill and Settings) for upside-down mounting; Demo Mode banner ("Plug in a thermal camera via USB"); and Settings → *Supported cameras*.

Touch: tap or drag = place / move S1, long-press = remove S1, any touch wakes the HUD.

### Notes and limits
- **Android All Files Access** (`MANAGE_EXTERNAL_STORAGE`) is meant for personal / sideloaded builds; Google Play restricts it.
- **Windows wdi-simple.exe** is not committed. Put it in `packaging/resources/windows/` before packaging and it is bundled automatically; without it the helper shows Zadig guidance.
- Desktop video uses the LGPL-only FFmpeg build with OpenH264 (H.264, 6 Mbps) and falls back to Motion-JPEG if OpenH264 is unavailable; no GPL code is bundled. See `THIRD_PARTY_NOTICES.md`.
- The webcam overlay, Windows driver helper and Android recorder/camera paths are implemented from the platform APIs and verified by compilation in CI, but have not been tested against real hardware yet.

## Build
```
./gradlew :composeApp:run                  # desktop
./gradlew :composeApp:assembleDebug        # Android (needs an Android SDK; auto-detected)
./gradlew build
./gradlew :composeApp:packageDistributionForCurrentOS
```
The Android target is enabled automatically when `ANDROID_HOME`/`local.properties` is present
(override with `-Popenir.android=false`). CI (`.github/workflows/build.yml`) uploads the APK, Windows
`.exe`/`.msi`, and Linux `.deb`/`.AppImage` as artifacts on every push.

## Install
- **Android:** download the `OpenIR-android-apk` artifact from the latest Actions run, sideload the APK (allow *Install unknown apps*), and tap **Open settings** when the first-launch prompt asks for All Files Access to use `/OpenIR`. Skipping it is fine: files then go to `Pictures/OpenIR`. Open the app manually: it does not auto-launch (or show an app chooser) when a camera is plugged in. While it is open it detects an attached supported camera within about 2 s and asks for USB permission in-app.
- **Windows:** run the `.exe` / `.msi` from the `OpenIR-windows` artifact; if the camera is not recognised open *Settings → USB driver helper…*.
- **Linux:** install the `.deb` or run the `.AppImage` from the `OpenIR-linux` artifact, then use *Settings → Install USB permissions*.

## Linux USB permissions
Copy `packaging/linux/99-openir-studio.rules` to `/etc/udev/rules.d/` (or use *Settings → Install USB permissions*).

## Licenses
OpenIR is MIT-licensed. Bundled third-party components (LGPL FFmpeg, OpenH264, libusb, libwdi, JavaCV, Compose, ...) are listed in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md); `LICENSE` and that file ship inside every installer and release download.

## Protocol references & acknowledgements
OpenIR's Thermal Master P3 / P1 driver was written from scratch. The community reverse-engineering notes and
open-source projects `p3-ir-camera` and `thermal-master-viewer` were consulted to understand the USB protocol
(only functional facts such as IDs, command bytes and frame layout), and we are grateful to their authors. No code
from them is included. The Inferno and Viridis palettes are approximations of the CC0-licensed matplotlib
colormaps designed by Stéfan van der Walt and Nathaniel Smith. `_reference/` is git-ignored and never committed.
