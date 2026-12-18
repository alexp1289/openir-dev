# OpenIR

Fast, 100 % offline, MIT-licensed thermal imaging app for Windows, Linux and Android.
No accounts, cloud sync, telemetry or splash screen: it launches straight into the live view, or into a
**simulated Demo Mode** (moving hot/cold spots, strict native 25 Hz) when no camera is attached.

Supported hardware: Thermal Master **P3** (`3474:45A2`, 256×192) and **P1** (`3474:45C2`, 160×120).
Other cameras plug in by adding a `ThermalCameraDriver` + `CameraDeviceProfile` (see *Modular camera drivers* below).

## Modular camera drivers (plug-and-play, hot-swappable)

Every camera lives in its own isolated driver module; shared code (UI, viewport, analysis, recording, USB scanning) never names a
concrete camera, resolution, VID/PID or command byte.

| Piece | Role |
|---|---|
| `CameraDeviceProfile` | Vendor-neutral description of one model: name, manufacturer, VID/PID, native `width × height`, frame rate, gain modes and temperature ranges, NUC shutter support and the factory raw → °C equation. |
| `ThermalCameraDriver` | Opens the device, reads genuine raw frames, sends gain / shutter commands and describes itself (`describe()` → `ConnectedCameraDetails`). |
| `ThermalCameraDriverFactory` | Declares the profiles a driver serves and builds a **fresh driver instance** for an opened USB connection. |
| `CameraDriverRegistry` | The single list of registered drivers. It resolves a USB VID/PID to its profile and factory, and also feeds the Linux udev rule, the Windows driver helper, USB diagnostics and the *Supported cameras* list, so nothing else needs editing. |
| `CameraManager` | Scans USB every 2 s. When a camera is plugged in, unplugged or swapped for another model it releases the old session (driver closed, buffers dropped) and loads the matching driver, sensor size and capabilities for the new one. Demo Mode runs whenever nothing is attached. |

**Hardening guarantees:**
- `CameraCapabilities` (manual NUC shutter, gain switching, hardware emissivity / offset registers) are declared per camera; the HUD and hotkeys enable only what the active camera supports and the manager never sends an undeclared command.
- Drivers hand the core a uniform `ThermalFrame` (native-grid raw counts plus factory °C and dimensions); packet unpacking and the raw → °C equation never leave the driver module, and the viewport renders every camera identically.
- Flip, gain, emissivity / environment and calibration are saved per camera model, so tuning a new camera never changes the Thermal Master P3's settings (pre-existing global values move to the first real camera that connects).
- `DriverContractTest` runs every registered driver against a simulated device; a new driver must ship a `DeviceFixture` for it. PRs for one camera stay inside that camera's driver package and the registry line.

**Field tools (all cameras, identical behaviour):** rotation 0/90/180/270 and horizontal / vertical mirror saved per camera model (for right-angle USB-C adapters; spots and taps follow the image); a second spot **S2** with a live **ΔT = |S1 − S2|** readout; optional high / low temperature alarms with a banner and optional beep; and a `.radiometric.json` sidecar beside every PNG snapshot holding the full Celsius matrix, sensor size, emissivity / environment, calibration and camera model.

**Reliability:** a stream watchdog resets a camera that stops delivering frames (loose OTG cable, USB glitch) without freezing the UI or clearing spots, and Settings shows a notice with a one-tap *Copy USB Diagnostic Report* for attached imaging devices that have no driver yet.

**Driver layout:** every manufacturer has a brand package and one subpackage per model, under `composeApp/src/commonMain/kotlin/com/openir/device/`:

```
device/<brand>/                 shared protocol constants + command builders, internal transport/framing helpers,
                                a brand-level model interface and the ONE ThermalCameraDriverFactory
device/<brand>/<model>/         that model's full, self-contained CameraDeviceProfile (VID/PID, resolution, gain ranges,
                                raw → °C equation) and its driver class: nothing shared or mutable across models
```

Today: `device/thermalmaster/` (`ThermalMasterProtocol`, internal `ThermalMasterBulkDriver`, `ThermalMasterModel`, `ThermalMasterDriverFactory`) with `p3/ThermalMasterP3.kt` (256×192) and `p1/ThermalMasterP1.kt` (160×120).

**Adding a camera:** copy `device/template/TemplateCameraDriver.kt` into `device/<brand>/<model>/` and fill in the profile and driver. For a new manufacturer also add its brand factory with one line in `CameraDriverRegistry.Default`; for a new model of an existing brand, add the model to that brand factory's list. Fixing or extending one model cannot change how any other camera behaves. See `CLAUDE.md` for the full checklist.

**Automatic resolution and aspect-ratio scaling:** the thermal view fits the active camera's exact `width : height` inside the
window or screen (centred, black letterbox / pillarbox bars, never stretched or cropped) and re-plans on window resize, Android
rotation and camera swap, so 160×120, 256×192, 320×240 or 640×512 sensors all work. Spot markers, min / max labels and
tap-to-place S1 are mapped through the fitted image rectangle and the sensor's native pixel grid, so they stay pixel-accurate at any
screen size. Measurements always read the unscaled sensor matrix.

**Supported Cameras menu:** Settings → *Supported Cameras* lists every manufacturer in the registry with its model count; tap a brand to see each model's resolution, refresh rate, temperature range and USB VID:PID, with a *Connected* badge on the model that is streaming. It is generated entirely from `CameraDriverRegistry.Default`, so a newly registered driver appears automatically.

**Connected camera card:** the top of **Settings** shows the attached camera's name, connection state (detected / connecting /
streaming) and a one-line summary (resolution, frame rate, temperature range), or **No Camera Connected** when nothing is plugged in.
Tap it for the full hardware view: manufacturer, USB VID:PID, driver and protocol, firmware / serial (when the camera reports
them), native resolution and aspect ratio, frame rate, per-gain temperature ranges, NUC shutter support and anything else the
driver read from the device.

## Features

**Phase 1:** driver architecture (`device/thermalmaster/` P3 / P1 model packages, `DemoCameraDriver`, lock-free triple buffer, 2 s auto-reconnect),
Material 3 UI (system dark/light, Material You on Android 12+), auto-hiding edge HUD (10 s default), thirteen palettes in two groups (Thermal / Scientific: Ironbow, White Hot, Black Hot, Lava, Rainbow, Arctic, Grayscale, Inferno, Viridis, Magma, Plasma, Cividis, Turbo) + invert, with starred favourites for the `P` hotkey,
°C/°F/K, spot / min / max markers, PNG snapshots (+ optional `.oir` raw sidecar), persisted settings, folder pickers.

**Phase 2:**

| Area | What you get |
|---|---|
| Android storage | With **All Files Access** (asked once on first launch, sideloaded builds only) files go to `/storage/emulated/0/OpenIR` (`/Photos` + `/Videos` when *Separate photo and video folders* is on). Denied → falls back to `Pictures/OpenIR` (MediaStore). The **Save Folder** picker in Settings (SAF: SD card, USB OTG) always wins when set. |
| Files (HUD button) | Opens the save folder: on Android tries Files / Documents UI directly on the active folder, then a Documents UI picker positioned there. |
| **Diagnostics** | Saved logs are only `.md` reports in `Diagnostics/Logs/` under the save folder, split into `Manual/`, `Background/`, and `Crashes/` (all three are created at startup and after *Clear All Logs*; no `.txt` logs are written). They record app version, OS / device model, USB attach/detach with VID/PID, permission results, camera handshake, stream start/stop, NUC / gain commands, errors and crash stack traces. Never photos or thermal pixels. |
| **Diagnostics & Logs** | Settings → *Diagnostics & Logs*. **Start Log → End Log → describe what happened → Save Log** records every USB plug-in and driver step at full detail and saves `openir-log-YYYY-MM-DD_HH-mm-ss.md` (local time) to the save folder's `Diagnostics/Logs/Manual/` (*Save Background Log* goes to `Background/`). *Saved Logs* lists each file with its description and one-tap **Copy** (paste straight into Claude), **Export / Share** and **Delete**; *Copy / Export Recent Background Log* exports the always-on buffer of the last 1,000 events when no capture was started. WARN/ERROR events and crashes are also saved automatically as `openir-crash-YYYY-MM-DD_HH-mm-ss.md` in `diagnostics/logs/crashes/` with the events leading up to them. Never photos or thermal pixels. |
| Navigation | Android Back (and `Esc` on desktop) closes Settings / Calibration / the camera panel and returns to the live view. |
| Spot S1 | Tap-to-place S1 is clamped to the visible image, clear of the scale bar; its label never overlaps the bar. |
| **MP4 recording** | The shutter's **Video** mode (hotkey `R`) writes H.264 MP4 at the native 25 Hz: MediaCodec/MediaMuxer on Android, JavaCV/FFmpeg on Windows/Linux. One encoded frame per genuine sensor frame (real timestamps, no interpolation; NUC pauses show as a hold). Optional HUD overlay + scale bar in the video, optional synchronized radiometric stream (`.oirs`, raw 16-bit matrix per frame). Saved to the video folder (or the unified folder). Red `REC mm:ss` badge stays visible when the HUD hides. |
| **Temporal denoising** | Settings → Image quality: `Off` (default, raw zero-latency) / `Low (2-frame)` / `High (4-frame)`. Motion-gated per pixel and reset on scene change, NUC or gain change, so there is no ghosting. Snapshots' `.oir` and `.oirs` always store the unfiltered sensor data. |
| **Calibration & emissivity** | **Settings → Calibrate** (full-screen page). Presets: Matte Tape / PCB 0.95, Skin 0.98, Oxidized Metal 0.80, Bare Solder / Copper 0.15, or custom 0.01–1.00; reflected ambient, distance and humidity. Per camera **and** gain: manual offset, **1-point** and **2-point** wizards (reference temperature + capture on S1 or the centre), *Reset to factory defaults* (slope 1.0, offset 0.0). A `CAL` badge shows only while a non-default correction is active. |
| **3D surface** | HUD **3D View** button (hotkey `3`): software-rendered elevation mesh from the native matrix with the active palette. Drag to orbit, pinch / wheel to zoom, double-tap to reset. |
| **Picture-in-Picture camera** | Settings → *Picture-in-Picture camera…*: USB webcam (desktop, FFmpeg v4l2 / DirectShow) or the rear device camera (Android, Camera2; front cameras are not offered; the CAMERA permission is requested only when you first enable it). Picture-in-Picture window (sized from the free space: at most 25% of the available width, locked to the camera's aspect ratio, docked lower-left above the HUD, scale bar, and Show Controls pill; there is no blend or edge overlay), plus a mirror switch. The window size is fixed and cannot be changed by the user. |
| **Profiles** | Settings → *Export profile* writes every setting (including per-camera calibration) to a `.json` in your save folder; *Import profile* restores it. |
| **Windows USB helper** | Settings → *USB driver helper…* checks whether the camera uses WinUSB, can bind it with a bundled `wdi-simple.exe` (UAC prompt) or points you to Zadig, and can restore the factory driver. |

### Controls
| Key | Action | | Key | Action |
|---|---|---|---|---|
| `Space` | Snap photo | | `L` | Lock / unlock span |
| `R` | Start / stop recording | | `P` | Next favourite palette (★ in Settings) |
| `N` | NUC shutter | | `H` | Hide / show HUD |
| `3` | 2D / 3D view | | `Esc` | Back to live view |

**Shutter:** a Photo | Video toggle plus a camera-style shutter button (centred under the viewport in portrait, in the right-hand rail in landscape). Photo: ring + solid disc, flashes on capture. Video: red dot; while recording it morphs into a stop square with a live `MM:SS` badge and the toggle is locked.

Settings opens with a collapsible **Controls & Help Guide** (plain-language cards with a "When to use it" tip for every control). Tapping the colour bar cycles palettes.

**Beginner aids:** a one-time Quick-Start welcome card (re-openable from Settings → Controls & Help Guide); a tappable surface chip (`ε 0.95 Matte`) in the top status pill with quick presets; a *High Temp — Switch to Low Gain* hint near the High Gain ceiling; a *Flip 180°* toggle (status pill and Settings) for upside-down mounting; Demo Mode banner ("Plug in a thermal camera via USB"); and Settings → *Supported cameras* (generated from the driver registry).

Touch: tap or drag = place / move S1, long-press = remove S1, any touch wakes the HUD.

### Notes and limits
- **Android All Files Access** (`MANAGE_EXTERNAL_STORAGE`) is meant for personal / sideloaded builds; Google Play restricts it.
- **Windows wdi-simple.exe** is not committed. Put it in `packaging/resources/windows/` before packaging and it is bundled automatically; without it the helper shows Zadig guidance.
- Desktop video uses the LGPL-only FFmpeg build with OpenH264 (H.264, 6 Mbps) and falls back to Motion-JPEG if OpenH264 is unavailable; no GPL code is bundled. See `THIRD_PARTY_NOTICES.md`.
- The Picture-in-Picture camera, Windows driver helper and Android recorder/camera paths are implemented from the platform APIs and verified by compilation in CI, but have not been tested against real hardware yet.

## Download and install

Download the file for your system from the latest successful [Actions run](../../actions/workflows/build.yml). Each is a single, self-contained file (no `.zip`, nothing else to install).
`<version>` below is the app version, for example `0.1.0`.

### Supported platforms
OpenIR is **64-bit only** and needs a **GPU with working graphics drivers** (software rendering is not supported).

| Platform | Architecture | File |
|---|---|---|
| **Android** | ARM64 / x86_64 | `OpenIR-<version>.apk` |
| **Windows** | x86_64 | `OpenIR-<version>.exe` |
| **Linux** | x86_64 | `OpenIR-<version>.AppImage` |

macOS and iOS are not supported.

### Android
Sideload `OpenIR-<version>.apk` (allow *Install unknown apps*), and tap **Open settings** when the first-launch prompt asks for All Files Access to use `/OpenIR`. Skipping it is fine: files then go to `Pictures/OpenIR`. Open the app manually: it does not auto-launch (or show an app chooser) when a camera is plugged in. While it is open it detects an attached supported camera within about 2 s and asks for USB permission in-app.

### Windows
Run `OpenIR-<version>.exe`. If the camera is not recognised open *Settings → USB driver helper…*.

### Linux (Ubuntu, Linux Mint, Debian)
1. Right-click `OpenIR-<version>.AppImage` → **Properties** → **Permissions** → enable **Allow executing file as program**
   (or open a terminal in that folder and run `chmod +x OpenIR-<version>.AppImage`), then **double-click** it to launch.
2. Plug in your Thermal Master P3. The first time, OpenIR shows a **Grant USB Access** button: click it and enter your password.
   No terminal needed, and it only has to be done once.

**If double-clicking doesn't open OpenIR (Ubuntu 22.04 / 24.04+)**

AppImages need a small system library called FUSE. Pick one:

- Enable double-clicking permanently:
  ```
  sudo apt update && sudo apt install -y libfuse2t64 || sudo apt install -y libfuse2
  ```
- Run it right now without installing anything (replace `<version>` with your file's version):
  ```
  ./OpenIR-<version>.AppImage --appimage-extract-and-run
  ```

**If *Grant USB Access* cannot open a password prompt** (`pkexec` missing), OpenIR shows the exact `udev` rule and a shell command
with a **Copy Command** button; paste it into a terminal. The rule is also in `packaging/linux/99-openir.rules`.

## Build from source
```
./gradlew :composeApp:run                  # desktop
./gradlew :composeApp:assembleDebug        # Android (needs an Android SDK; auto-detected)
./gradlew build
./gradlew :composeApp:packageExe           # Windows installer (on Windows)
./gradlew :composeApp:createDistributable  # Linux app image (CI wraps it into the .AppImage)
./gradlew -q :composeApp:printVersionName  # prints the version used in OpenIR-<version>.*
```
The Android target is enabled automatically when `ANDROID_HOME`/`local.properties` is present
(override with `-Popenir.android=false`). CI (`.github/workflows/build.yml`) reads the version from Gradle and uploads
`OpenIR-<version>.apk`, `OpenIR-<version>.exe` and `OpenIR-<version>.AppImage` as direct, un-zipped artifacts on every push.
The Linux AppImage bundles a 64-bit Java runtime plus the Skia (Skiko) OpenGL and `libusb4java` native libraries.

## Protocol references & acknowledgements
OpenIR's Thermal Master P3 / P1 driver was written from scratch. The community reverse-engineering notes and
open-source projects `p3-ir-camera` and `thermal-master-viewer` were consulted to understand the USB protocol
(only functional facts such as IDs, command bytes and frame layout), and we are grateful to their authors. No code
from them is included. The Inferno and Viridis palettes are approximations of the CC0-licensed matplotlib
colormaps designed by Stéfan van der Walt and Nathaniel Smith. `_reference/` is git-ignored and never committed.
