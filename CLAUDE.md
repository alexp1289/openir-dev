# CLAUDE.md — Open IR Studio Architecture & Rules

## Project Goal
Build **Open IR Studio**, a fast, 100% offline, open-source (MIT) thermal imaging desktop and mobile studio that completely replaces proprietary vendor software across Windows, Linux, and Android. 
- **Initial Supported Hardware:** Thermal Master P3 (`VID: 0x3474`, `PID: 0x45A2`, 256×192) and P1 (`VID: 0x3474`, `PID: 0x45C2`, 160×120).
- **Modular Multi-Camera Extensibility:** Architect the hardware layer around distinct **Camera Driver & Device Profiles** (`ThermalCameraDriver` / `CameraDeviceProfile`) so adding future thermal cameras (e.g., FLIR, Seek, Topdon, Infiray) only requires adding a new isolated driver module without touching the UI, radiometric analysis tools, or recording engine.

## Non-Negotiable Product Rules
1. **Zero Friction & Privacy:** Never add logins, user accounts, cloud sync, analytics, telemetry, splash screen delays, or unnecessary OS permissions. Launch straight into the live thermal view (or synthetic Demo Mode if no camera is attached).
2. **Direct File Exports to Any Storage Device:** Save PNG screenshots, MP4 videos, raw radiometric captures, and CSV logs directly to standard user folders or any user-selected storage device (internal drives, external SD cards, USB OTG drives, network shares)—never locked inside a proprietary gallery.
3. **High-DPI & Responsive Layout:** All overlays, temperature readouts, and toolbars must render cleanly across 100%–250% DPI scaling without clipping, adapting smoothly between desktop windows and mobile portrait/landscape screens.
4. **Private Reference Isolation:** Never commit `_reference/` contents or proprietary vendor binaries to any public repository. Keep `_reference/` strictly in `.gitignore` and use clean-room functional extraction only (extract mathematical constants, command bytes, and header offsets; write 100% original Kotlin code).

## Cross-Platform & Modular Camera Architecture (Kotlin + Compose Multiplatform)
- **`commonMain` (Shared Core, Device Abstraction & UI):**
  - **Device Abstraction (`ThermalCameraDriver` & `CameraDeviceProfile`):** Define a clean hardware interface that exposes camera-specific capabilities dynamically to the UI: native sensor resolution (e.g., `256×192` for P3, `160×120` for P1), native frame rate (`25 Hz`), supported gain modes (`High Gain` / `Low Gain`), NUC shutter support, raw-to-Celsius conversion equations, and USB packet/CRC builders.
  - **Core Studio Engine:** Must contain 100% of the radiometric math engine, optional per-camera/per-gain user calibration math, emissivity/environmental compensation, false-color colormaps, temporal denoising, spot/box/circle/line measurements, spot-to-spot `ΔT`, baseline `ΔT` frame subtraction, isotherms, time-series graphing, unified auto-hiding HUD state, and Compose Material 3 UI.
  - **Forbidden in `commonMain`:** Never import `java.awt.*`, `javax.swing.*`, `org.usb4java.*`, or `android.*` inside `commonMain`. Render frames into Compose `ImageBitmap` / Skia primitives.
- **`desktopMain` (Windows + Linux):** Implement `UsbTransport` using `usb4java` (`libusb`) so the exact same USB driver code works on Windows and Linux. Package Windows builds via `jpackage` (JDK 21+, standalone `.exe` / installer) and Linux builds via `.AppImage` / `.deb`.
- **`androidMain` (Android Target):** Implement `UsbTransport` using Android's native `UsbManager` / `UsbDeviceConnection` API without altering `commonMain`.

## Material 3 Theme, Dynamic Color & System Brightness
- **Automatic System Dark/Light Theme (`commonMain`):** Use Compose Material 3 (`MaterialTheme`) driven by `isSystemInDarkTheme()` by default so all floating HUD pills, dialogs, graphs, and settings panels automatically switch between Light and Dark themes in sync with the OS (with a persisted Settings override: `Follow System`, `Dark`, or `Light`).
- **Android Material You Dynamic Color (`androidMain` via `expect/actual`):** On Android 12+ (`Build.VERSION.SDK_INT >= 31`), supply `dynamicDarkColorScheme(context)` and `dynamicLightColorScheme(context)` so UI controls adapt to the user's Material You system palette (with a persisted toggle to use neutral M3 fallback colors instead).
- **Edge-to-Edge System Bars & Screen Wake (`androidMain`):** Call `enableEdgeToEdge()` in `MainActivity` with theme-synced bar icon contrast. Keep `FLAG_KEEP_SCREEN_ON` enabled while a camera or Demo Mode is actively streaming, and respect Android's automatic/system brightness by default (with an optional persisted Settings toggle to boost brightness while live).

## Plug-and-Play USB & Installer Rules (Zero Quality Compromise)
- **Full Raw Data Path on All Platforms:** Camera drivers must read uncompressed raw radiometric frame streams directly (e.g., the Thermal Master P3's 197,632-byte raw frame stream, `rows 194–385` 16-bit radiometric matrix)—never fall back to compressed UVC/webcam video streams.
- **Android (`androidMain`) — No USB Auto-Launch (intentional):** Open IR Studio must **NOT** auto-launch when a USB thermal camera is plugged in. Do not add a `USB_DEVICE_ATTACHED` intent filter or a `device_filter.xml` / `<usb-device>` meta-data reference to `AndroidManifest.xml`. The user launches the app manually; while running, the app detects supported cameras (Thermal Master P3 `0x3474:0x45A2`, P1 `0x3474:0x45C2`) via `UsbManager`, requests USB permission at runtime, and then claims the raw USB interface.
- **Linux (`desktopMain`):** Include a `99-openir-studio.rules` `udev` file (`ATTRS{idVendor}=="3474", ATTRS{idProduct}=="45a2", MODE="0666"`, plus P1 PID) in Linux packages and provide a 1-click "Install USB Permissions" button in-app if running from a standalone `.AppImage`.
- **Windows (`desktopMain`):** Bundle open-source `wdi-simple.exe` (`libwdi`) inside both the Windows installer (to pre-bind Microsoft's built-in `WinUSB` driver during setup for true plug-and-play) and the app's automatic driver-check dialog (1-click enable + 1-click restore factory driver option).

## Native Sensor Frame Pacing (Zero Frame Interpolation)
- **Strict Native Frame Rate Output (`commonMain`):** Render frames strictly 1:1 with the connected camera's native sensor output (e.g., **25 Hz** / one genuine frame every 40 ms for Thermal Master P3/P1). Never generate, blend, or motion-interpolate synthetic intermediate frames—every frame displayed and recorded must represent authentic, unmodified sensor data for diagnostic accuracy.
- **Decoupled USB Acquisition & Jitter-Free Pacing:** Read USB packets on a dedicated background I/O coroutine using a lock-free triple-buffered frame queue so OS USB polling jitter never stalls the Compose UI thread or drops frames.
- **Clean Mechanical NUC Shutter Handling:** For cameras equipped with a mechanical shutter (such as the Thermal Master P3's ~0.5 s NUC cycle), hold the last genuine radiometric frame steady during calibration, discard any partial post-shutter frame, and resume displaying the newly calibrated frames immediately.

## Calibration & Radiometric Accuracy Rules
- **Accurate Stock Calibration by Default:** Out of the box, rely on each camera profile's onboard factory NUC calibration and decoded factory radiometric formulas—starting with the Thermal Master P3's **High Gain (`-20°C–150°C`, `°C = RAW / 64 - 273.15`)** and **Low Gain (`0°C–550°C`, decoded from `_reference/` factory binaries and frame metadata rows 192–193)**. Default user correction values must be `slope = 1.0` and `offset = 0.0°C` so zero user calibration is required on first launch.
- **Optional User Fine-Tuning (Per Camera Profile & Gain Mode):** Provide an optional Calibration panel storing independent `slope` (default `1.0`) and `offset` (`°C`, default `0.0`) adjustments keyed by camera model and gain mode (`T_cal = slope * T_factory + offset`), including both quick manual offset entry and a guided **2-Point Calibration Wizard** (capture two known reference temperatures to auto-compute `slope` and `offset`).
- **Emissivity & Environmental Compensation:** Default emissivity to `0.95` with quick material presets (PCB/Tape `0.95`, Skin `0.98`, Oxidized Metal `0.80`, Bare Solder/Copper `0.15`) plus reflected ambient temperature, distance, and humidity compensation.
- **Persistence & Safety Indicator:** Persist any custom calibration locally across restarts via `Multiplatform Settings` (plus `.json` profile export/import), include a one-click **Reset to Factory Defaults** button (`slope = 1.0`, `offset = 0.0`), and show a subtle on-screen badge only when non-default calibration values are active.

## Color Palettes & Visual Profile Persistence
- **Default Profile:** Launch in **Ironbow** on first run with automatic temperature span scaling enabled.
- **Built-In Colormaps (`commonMain`):** Implement fast 256-entry RGB lookup tables (LUTs) with live gradient swatches in the toolbar for **Ironbow** (default), **White Hot**, **Black Hot**, **Lava / Red Hot**, **Rainbow**, **Inferno**, **Viridis**, **Arctic**, and **Grayscale**, plus a one-click **Invert Palette** toggle and an optional custom gradient builder.
- **Settings Persistence:** Save the selected palette, invert toggle, span mode (auto vs. manual min/max), and custom gradient locally via `Multiplatform Settings` / `DataStore` so the user's preferred visual profile persists automatically across restarts on Windows, Linux, and Android.

## Photo Snap, Video Recording & Cross-Device Storage Rules
- **Toolbar Controls:** Include prominent, one-click **Snap Photo** and **Record Video** (with a visible recording timer and red indicator) buttons on the outer HUD, plus a **Choose Save Folder** selector and **Open Folder** shortcut.
- **Any Storage Device & Folder Creation (Windows, Linux, Android SD Cards / USB Drives):**
  - **Desktop (`desktopMain`):** Use native Windows Explorer and Linux portal folder pickers (`FileKit`) allowing users to browse any local drive, external SSD, SD card reader, or network share and create new folders directly inside the picker.
  - **Android (`androidMain`):** Use Android's Storage Access Framework (`Intent.ACTION_OPEN_DOCUMENT_TREE`) so users can browse Internal Storage, removable **external SD cards**, and USB OTG drives, create new folders directly in the system picker, and write via `DocumentFile` streams. Call `contentResolver.takePersistableUriPermission(...)` so SD card / external storage access persists across app restarts and device reboots, with graceful fallback messaging if an external SD card is ejected.
  - **Configurable Save Paths:** Support either a single unified save directory or separate Photo and Video directories, defaulting to `Pictures/OpenIR` and `Videos/OpenIR` until customized.
- **Standard Formats:**
  - **Photos:** Save standard `.png` images (with toggleable overlays/scale bar) (`OpenIR_YYYY-MM-DD_HH-MM-SS.png`), optionally paired with a raw 16-bit radiometric sidecar file (`.oir` — storing camera model metadata + raw sensor matrix) for post-capture re-analysis.
  - **Videos:** Record standard `.mp4` (H.264, matched to the camera's native FPS) videos directly to the chosen storage URI/path (via `MediaCodec` + `MediaMuxer` writing to SAF file descriptors on Android and `JavaCV`/`FFmpeg` on Windows/Linux).

## Non-Destructive Adaptive Display Scaling & GPU Super Resolution
- **Measurement Data Lock & Native Aspect Integrity:** Every spot meter, min/max/avg box, isotherm, CSV export, and radiometric save MUST read exclusively from the unscaled native sensor matrix reported by the active `CameraDeviceProfile` (e.g., `256×192` for Thermal Master P3, `160×120` for P1). Always preserve the active sensor's exact aspect ratio (e.g., **4:3**) with dark letterboxing—never stretch the image to fill non-matching screens.
- **Automatic Display-Aware Resolution Scaling (`commonMain`):** Automatically inspect the active window or screen resolution on launch, window resize, and device rotation—with zero manual user adjustment required—and scale the visual image up to the highest safe diagnostic multiplier that fits the display without introducing artificial sharpening or hallucinated detail:
  - **Automatic Safe Scale Cap:** Scale dynamically to fit the viewport up to **`2x`** on compact phone screens, **`3x`** on standard tablets/laptops, and capped at **`4x`** on large desktop monitors (using conservative, zero-ringing sharpening so real thermal boundaries stay truthful).
  - **3-Tier Graceful Shader Fallback:** Use single-pass **Qualcomm SGSR 1** (Android) or **AMD FSR 1** (Desktop/Android via AGSL / Skia `RuntimeEffect`) when supported → fall back automatically to **Skia Bicubic** (`FilterQuality.High`) on older GPUs/VMs → fall back to **Nearest-Neighbor** on zero-GPU environments (plus an optional Settings override: `Auto (Safe Diagnostic Fit)`, `Smooth (Bicubic)`, or `Crisp Pixels (Nearest)`).

## Unified Auto-Hiding Edge HUD (All Platforms: Mouse + Touch)
- **Full-Bleed Edge-Docked Controls (`commonMain`):** Render the thermal viewfinder edge-to-edge across the window/screen on Windows, Linux, and Android, overlaying translucent floating control pills strictly along the outer screen borders so the center inspection area remains unobstructed.
- **10-Second Idle Auto-Hide (Mouse & Touch):** Automatically fade out the outer control overlays after **10 seconds** of pointer inactivity (no mouse movement, clicks, or screen touches), while keeping active temperature spot markers, crosshairs, and any active recording timer visible on screen. Default to `10s`, with a persisted Settings option for `5s`, `10s`, `30s`, or `Keep Controls Visible` (plus desktop hotkey `H`).
- **Instant Wake & Hover/Interaction Lock:** Any mouse movement, click, or screen touch immediately restores the outer controls and resets the 10-second countdown. Pause the auto-hide timer whenever the mouse cursor is hovering over a control bar, a slider is being dragged, or a menu/dialog is open.

## Universal Settings Persistence & Community Power Features
- **All Settings Changeable & Persisted (`Multiplatform Settings` + `.json` Backup):** Save and restore every user setting automatically across restarts on Windows, Linux, and Android, plus allow exporting/importing full settings profiles as `.json`:
  - Save directories (unified or separate Photo/Video folders, including persistent Android SAF URIs for external SD cards).
  - Theme mode (`Follow System`, `Dark`, `Light`), Material You dynamic color toggle, and optional Android live-view brightness boost toggle.
  - Temperature unit (`°C`, `°F`, `K`) with instant toggle.
  - Orientation (`0°`, `90°`, `180°`, `270°` rotation + Horizontal/Vertical mirror).
  - Auto-NUC shutter interval (`30s`, `90s`, `3m`, or `Manual Only` during recording) with a subtle 1-second pre-shutter indicator (shown when supported by the active `CameraDeviceProfile`).
  - Independent HUD toggles for Center Spot, Auto Hot Spot, Auto Cold Spot, Temperature Scale Bar, Decimal Precision (`0.1°` vs `1°`), Overlay Font Size/Color, HUD idle timeout (`5s / 10s / 30s / Always Visible`), and **Clean View (Hide HUD)**.
- **Temporal Frame Denoising:** Optional `Off / Low (2-frame) / High (4-frame)` temporal noise-reduction filter on the raw matrix (with motion-threshold reset to prevent ghosting) to reveal faint mA-level PCB heat signatures.
- **Dual-Vision Webcam / Phone Camera PiP & Edge Overlay:** Allow selecting any standard USB webcam (Desktop) or rear device camera (Android) for a resizable Picture-in-Picture reference window or adjustable alpha/edge overlay on top of the thermal feed.
- **Spot-to-Spot Delta (`ΔT`) & Temperature Alarms:** Display live `ΔT` differences between pinned spots (`S1 - S2`) and support configurable audible/visual High & Low temperature threshold alarms.
- **3D Thermal Heightmap View & Desktop Hotkeys:** Include an interactive 3D surface elevation view toggle and single-key bench hotkeys on desktop (`Space` Snap, `R` Record, `N` NUC Shutter, `L` Span Lock, `B` ΔT Baseline, `P` Next Palette, `H` Toggle HUD).

## Initial Hardware Protocol Reference (Thermal Master P3 / P1)
- Inspect `_reference/p3-ir-camera` (`P3_PROTOCOL.md`, `p3_camera.py`) and `_reference/thermal-master-viewer` for the Thermal Master P3 7-step USB initialization sequence, 197,632-byte frame buffer (rows 0–191 8-bit factory image, rows 192–193 metadata, rows 194–385 16-bit RAW thermal matrix), sync counters, and the ~90-second mechanical shutter NUC cycle (filter out the partial duplicate frame emitted right after shutter click).
- Encapsulate all Thermal Master P3/P1 protocol details inside a dedicated `ThermalMasterDriver` implementation of `ThermalCameraDriver` so future cameras remain cleanly separated.
- Auto-reconnect gracefully every 2 seconds if USB disconnects.

## Verification Rule
- Before reporting any task complete, run `./gradlew build` (and `./gradlew packageDistributionForCurrentOS` when packaging) and fix all compiler or test errors.