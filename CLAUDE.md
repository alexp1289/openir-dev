# CLAUDE.md — OpenIR Architecture & Rules

## Project Goal
Build **OpenIR**, a fast, 100% offline, open-source (MIT) thermal imaging desktop and mobile app that completely replaces proprietary vendor software across Windows, Linux, and Android. 
- **Initial Supported Hardware:** Thermal Master P3 (`VID: 0x3474`, `PID: 0x45A2`, 256×192) and P1 (`VID: 0x3474`, `PID: 0x45C2`, 160×120).
- **Modular Multi-Camera Extensibility:** Architect the hardware layer around distinct **Camera Driver & Device Profiles** (`ThermalCameraDriver` / `CameraDeviceProfile`) so adding future thermal cameras (e.g., FLIR, Seek, Topdon, Infiray) only requires adding a new isolated driver module without touching the UI, radiometric analysis tools, or recording engine.

## Naming & Package Namespace
- The official project and app name is **OpenIR** (lowercase `openir` for identifiers, file names and paths). Never use "OpenIR Studio", `openirstudio`, `openir-studio` or `openir_studio` anywhere: code, docs, UI strings, CI, packaging or storage paths.
- The canonical Kotlin package namespace is **`com.openir`** (also the Android `namespace` / `applicationId` and the desktop `mainClass` package, e.g. `com.openir.MainKt`). Source lives under `com/openir/...` in every source set.
- The Linux udev file is `packaging/linux/99-openir.rules`; the desktop `packageName` / `vendor` / `menuGroup` are `OpenIR`; the user-visible storage root is `OpenIR`.

## Non-Negotiable Product Rules
1. **Zero Friction & Privacy:** Never add logins, user accounts, cloud sync, analytics, telemetry, splash screen delays, or unnecessary OS permissions. Launch straight into the live thermal view (or synthetic Demo Mode if no camera is attached).
2. **Direct File Exports to Any Storage Device:** Save PNG screenshots, MP4 videos, raw radiometric captures, and CSV logs directly to standard user folders or any user-selected storage device (internal drives, external SD cards, USB OTG drives, network shares)—never locked inside a proprietary gallery.
3. **High-DPI & Responsive Layout:** All overlays, temperature readouts, and toolbars must render cleanly across 100%–250% DPI scaling without clipping, adapting smoothly between desktop windows and mobile portrait/landscape screens.
4. **Private Reference Isolation:** Never commit `_reference/` contents or proprietary vendor binaries to any public repository. Keep `_reference/` strictly in `.gitignore` and use clean-room functional extraction only (extract mathematical constants, command bytes, and header offsets; write 100% original Kotlin code).

## Cross-Platform & Modular Camera Architecture (Kotlin + Compose Multiplatform)
- **`commonMain` (Shared Core, Device Abstraction & UI):**
  - **Device Abstraction (`ThermalCameraDriver` & `CameraDeviceProfile`):** Define a clean hardware interface that exposes camera-specific capabilities dynamically to the UI: native sensor resolution (e.g., `256×192` for P3, `160×120` for P1), native frame rate (`25 Hz`), supported gain modes (`High Gain` / `Low Gain`), NUC shutter support, raw-to-Celsius conversion equations, and USB packet/CRC builders.
  - **Core Engine:** Must contain 100% of the radiometric math engine, optional per-camera/per-gain user calibration math, emissivity/environmental compensation, false-color colormaps, temporal denoising, spot/box/circle/line measurements, spot-to-spot `ΔT`, baseline `ΔT` frame subtraction, isotherms, time-series graphing, unified auto-hiding HUD state, and Compose Material 3 UI.
  - **Forbidden in `commonMain`:** Never import `java.awt.*`, `javax.swing.*`, `org.usb4java.*`, or `android.*` inside `commonMain`. Render frames into Compose `ImageBitmap` / Skia primitives.
- **`desktopMain` (Windows + Linux):** Implement `UsbTransport` using `usb4java` (`libusb`) so the exact same USB driver code works on Windows and Linux. Package Windows builds via `jpackage` (JDK 21+, standalone `.exe` / installer) and Linux builds via `.AppImage` / `.deb`.
- **`androidMain` (Android Target):** Implement `UsbTransport` using Android's native `UsbManager` / `UsbDeviceConnection` API without altering `commonMain`.

## Camera Driver Isolation & Hot-Swap Guardrails (Mandatory)
- **One camera = one isolated driver module.** All camera-specific knowledge lives only in that camera's driver module (its per-model `CameraDeviceProfile`s and drivers under `device/<brand>/<model>/`, the brand `ThermalCameraDriverFactory`, protocol object, and driver tests): VID/PIDs, native resolution, frame rate, gain/temperature ranges, raw-to-°C equations, command bytes, handshake sequence, frame layout/offsets, and shutter/NUC timing.
- **Forbidden outside a driver module** (shared UI, `CameraManager`, GPU shaders / Skia effects, viewport & coordinate math, analysis, recording, snapshots, diagnostics, settings, platform `UsbTransport`s, installers): hardcoded sensor sizes (e.g. `256`, `192`, `160`, `120`, `4:3`), VID/PIDs, command bytes, or references to a concrete driver / `ThermalMasterProtocol`. Read `frame.profile.width/height/nativeFps/rangeCelsius(...)` and `ConnectedCameraDetails` instead. Never branch on camera model in shared code; add a capability to `CameraDeviceProfile` instead.
- **Registry-only registration:** a new camera is added by registering its `ThermalCameraDriverFactory` in `CameraDriverRegistry.Default`. Everything that needs the list of supported cameras (detection, the Linux udev rule, Windows `wdi` binding, USB diagnostics, the Settings *Supported cameras* list) must derive it from the registry. If you touch `packaging/linux/99-openir.rules`, keep it in sync (`UdevRuleTest` enforces this).
- **Isolation guarantee:** a bug fix or new driver for one camera must never alter another working camera's code path. Each plug-in creates a **fresh driver instance** via the factory (no shared mutable state); do not add cross-driver helpers except in vendor-neutral `commonMain` code.
- **Hot-swap lifecycle:** on plug-in, unplug or swap to a different model, `CameraManager` must release the old session (close driver and USB connection), clear camera-bound state (denoiser history, span, spot coordinates, recording) and load the matching driver, native dimensions and capabilities for the new camera, with no app restart. Buffers (`ImageBitmap`, ARGB, denoise history) are sized from the active profile and must reallocate when it changes.
- **`ConnectedCameraDetails`:** every driver describes itself through `ThermalCameraDriver.describe(state)` (model, manufacturer, VID/PID, resolution, frame rate, temperature ranges, firmware/serial when available, driver and protocol name, connection state). The Settings camera card and its details view render only this model.
- **Viewport rule:** the thermal view always fits (`Fit`) the active camera's exact `width : height` inside the available window/screen with centred letterbox/pillarbox bars (never stretch or crop), re-planned on every resize, rotation and camera swap. Touch/mouse mapping, spot markers and min/max overlays go through the fitted rectangle (`ScalePlan.dst`, `viewToSensor`/`sensorToView`) and the active sensor dimensions only.

### Driver Hardening Rules (Mandatory)
- **PR scope:** a PR that adds or fixes a specific camera must stay strictly inside that camera's driver package (its profiles, driver, factory, protocol object, driver tests and `DeviceFixture`) plus the one-line registration in `CameraDriverRegistry.Default`. It must never modify another driver or shared rendering / viewport / UI code. If a shared change seems necessary, make it a separate, camera-agnostic PR that passes the contract tests for every registered driver.
- **`CameraCapabilities`:** every profile declares its optional hardware features (`manualShutter`, `gainSwitching`, `hardwareEmissivity`, `hardwareOffset`). HUD / Settings controls and hotkeys must be enabled from `profile.capabilities`, and `CameraManager` must refuse to send any command the active camera does not declare. Never test for a camera model or `gainModes.size`; add a capability flag instead.
- **`ThermalFrame` boundary:** USB packet framing, endianness, word unpacking and the raw → °C equation stay 100% inside the driver module (the profile's `factoryRawToCelsius`). The core receives only `ThermalFrame` (`raw` native-grid sensor counts, `celsius` factory °C, `width × height` from the profile) and renders it identically for every camera: do not add per-camera rendering, scaling or palette behaviour.
- **Per-camera settings:** hardware-specific preferences (flip, gain, emissivity / reflected / distance / humidity, calibration slope & offset) are stored per camera model id (`cam.<id>.*` keys / `calibration(cameraId, gain)`), never globally, so tuning one camera can never change another camera's saved values. New hardware-specific settings must use `CameraPref` in `AppSettings`.
- **Contract tests:** `DriverContractTest` iterates every driver in `CameraDriverRegistry.Default` (profile / details / capabilities validity, fresh instance per plug-in, open → read → close lifecycle, exact raw unpacking, finite in-range °C, consecutive serials). Each driver must register a `DeviceFixture` in that test (a missing fixture fails the build). `CapabilityGateTest` verifies no undeclared command is sent. Both must stay green for every PR.

### Two-Tier Driver Package Layout (Mandatory)
Every manufacturer follows this exact layout under `composeApp/src/commonMain/kotlin/com/openir/device/`:

```
device/<brand>/                      ← brand package (shared by that brand's models only)
    <Brand>Protocol.kt               shared protocol constants + command builders / CRC (e.g. ThermalMasterProtocol.kt)
    <Brand>BulkDriver.kt             internal transport / framing engine (e.g. `internal abstract class ThermalMasterBulkDriver`)
    <Brand>Model.kt                  brand-level model interface (e.g. `internal interface ThermalMasterModel`: profile + createDriver)
    <Brand>DriverFactory.kt          the ONE ThermalCameraDriverFactory, registered in CameraDriverRegistry.Default
    <model>/                         ← one subpackage per distinct camera model
        <Brand><Model>.kt            that model's full, self-contained CameraDeviceProfile + its driver class
```

Reference implementation: `device/thermalmaster/` with `p3/ThermalMasterP3.kt` (`0x3474:0x45A2`, 256×192) and `p1/ThermalMasterP1.kt` (`0x3474:0x45C2`, 160×120).
- **Brand tier:** only what every model of that brand genuinely shares (protocol constants, command builders, framing / transport helpers). Helpers are `internal`, so nothing outside `device/<brand>/` can depend on them. The brand factory lists its models and delegates by profile id; it is the only brand entry in `CameraDriverRegistry.Default`.
- **Model tier:** each model owns its complete `CameraDeviceProfile` (VID/PID, resolution, frame rate, gain ranges, raw → °C equation, capabilities) and its driver class (a thin subclass of the brand engine, or a fully separate implementation for a different transport such as a UVC model). Profiles are written out in full per model: **no shared mutable state and no auto-generated / shared profile builders across models**, so editing one sensor, calibration or resolution can never regress another model.
- **New model of an existing brand:** add `device/<brand>/<model>/` plus one entry in the brand factory's model list. Nothing in other model packages changes.
- **New manufacturer:** the same pattern, `device/<newbrand>/<model>/`, started from `device/template/TemplateCameraDriver.kt`, plus one factory line in `CameraDriverRegistry.Default`.

### Adding a New Camera Driver (Checklist)
Start from `device/template/TemplateCameraDriver.kt` (compiled but deliberately **not** in `CameraDriverRegistry.Default`). Every camera follows this exact pattern:
1. Copy the template into the two-tier layout above: brand files in `device/<brand>/` and the model's profile + driver in `device/<brand>/<model>/`; rename the types. All camera-specific facts live there and nowhere else.
2. Fill in the model's own `CameraDeviceProfile`: real VID/PID, native `width × height`, frame rate, gain ranges, the factory raw → °C equation and **honest** `CameraCapabilities`.
3. Implement `open()` / `readFrame()` / `setGain` / `triggerShutter` / idempotent `close()`. Return genuine frames only (no interpolation); `close()` must be callable from another thread to unblock a hung read (the stream watchdog does this).
4. Add the brand factory with one line in `CameraDriverRegistry.Default` (a new model of an existing brand only extends that brand factory's model list); add the VID:PID to `packaging/linux/99-openir.rules`.
5. Add a `DeviceFixture` for the factory id in `DriverContractTest` and make `DriverContractTest` + `CapabilityGateTest` pass.
6. Keep the PR inside the brand / model package, the registry line, the udev lines and the fixture. Run `:composeApp:compileKotlinDesktop`, `:composeApp:compileTestKotlinDesktop`, `:composeApp:verify64BitOnly` and the tests.

### Diagnostic Logging via `OpenIrLogger` (Mandatory for Every Driver)
- **All current and future camera drivers** must emit lifecycle events, protocol errors and throttled frame anomalies through `OpenIrLogger` (`diag/OpenIrLogger.kt`), tagged with their `driverId` (the factory `id`) and the structured `LogMeta` fields that apply (`vidPid`, `frameSerial`, `gainMode`, `usbEndpoint`). Do not use `println`, `android.util.Log` or `DiagnosticLogger` directly in a driver.
  - **Lifecycle (INFO):** every start-up / handshake step in order, gain / shutter commands, "Driver closing". `CameraManager` already logs attach, registry lookup, device open, stream start and the first frame with the same `driverId`.
  - **Errors (WARN / ERROR):** transfer failures, handshake rejections, timeouts. WARN/ERROR events are saved automatically to `openir-crash-YYYY-MM-DD_HH-mm-ss.md` with a ring-buffer snapshot, so keep messages self-explanatory.
  - **Hot path (25+ Hz):** malformed packets, counter / CRC mismatches, dropped frames and out-of-range readings must use `OpenIrLogger.throttled(level, driverId, key, ...)`, never a plain log call, so streaming cannot flood the 1,000-entry buffer.
  - Never log images, thermal pixel data or personal data.
- Manual capture (Settings → Diagnostics & Logs: *Start Log* → *End Log* → required description → *Save Log*) writes `openir-log-YYYY-MM-DD_HH-mm-ss.md` in local time; a description is mandatory before saving.

### Stream Watchdog & Field Tools (Camera-Agnostic)
- **Watchdog:** `CameraManager` resets a stream that delivers no frame for `watchdogTimeoutMs` (3 s): it closes the driver (unblocking the read), then the supervisor reopens it with a fresh driver. Drivers must not swallow this: `close()` has to make a blocked `readFrame()` fail. The UI keeps the last frame, spots and settings during the reset.
- **Unknown devices:** attached video / imaging / vendor-specific USB devices with no registered driver are surfaced in Settings with VID:PID and a *Copy USB Diagnostic Report* action. Never auto-open or send commands to them.
- **Orientation, S2/ΔT, alarms, sidecar:** rotation (0/90/180/270) and mirrors are applied once to the raw matrix (`core/Orientation`) and saved per camera; S1/S2, ΔT (`SpotDelta`), threshold alarms (`ThresholdAlarm`) and the `<name>.radiometric.json` sidecar (`RadiometricSidecar`, Celsius matrix + camera / emissivity metadata) operate only on the standardized oriented frame, never on camera-specific data.

## Material 3 Theme, Dynamic Color & System Brightness
- **Automatic System Dark/Light Theme (`commonMain`):** Use Compose Material 3 (`MaterialTheme`) driven by `isSystemInDarkTheme()` by default so all floating HUD pills, dialogs, graphs, and settings panels automatically switch between Light and Dark themes in sync with the OS (with a persisted Settings override: `Follow System`, `Dark`, or `Light`).
- **Android Material You Dynamic Color (`androidMain` via `expect/actual`):** On Android 12+ (`Build.VERSION.SDK_INT >= 31`), supply `dynamicDarkColorScheme(context)` and `dynamicLightColorScheme(context)` so UI controls adapt to the user's Material You system palette (with a persisted toggle to use neutral M3 fallback colors instead).
- **Edge-to-Edge System Bars & Screen Wake (`androidMain`):** Call `enableEdgeToEdge()` in `MainActivity` with theme-synced bar icon contrast. Keep `FLAG_KEEP_SCREEN_ON` enabled while a camera or Demo Mode is actively streaming, and respect Android's automatic/system brightness by default (with an optional persisted Settings toggle to boost brightness while live).

## Plug-and-Play USB & Installer Rules (Zero Quality Compromise)
- **Full Raw Data Path on All Platforms:** Camera drivers must read uncompressed raw radiometric frame streams directly (e.g., the Thermal Master P3's 197,632-byte raw frame stream, `rows 194–385` 16-bit radiometric matrix)—never fall back to compressed UVC/webcam video streams.
- **Android (`androidMain`) — No USB Auto-Launch (intentional):** OpenIR must **NOT** auto-launch when a USB thermal camera is plugged in. Do not add a `USB_DEVICE_ATTACHED` intent filter or a `device_filter.xml` / `<usb-device>` meta-data reference to `AndroidManifest.xml`. The user launches the app manually; while running, the app detects supported cameras (Thermal Master P3 `0x3474:0x45A2`, P1 `0x3474:0x45C2`) via `UsbManager`, requests USB permission at runtime, and then claims the raw USB interface.
- **Linux (`desktopMain`):** Include a `99-openir.rules` `udev` file (`ATTRS{idVendor}=="3474", ATTRS{idProduct}=="45a2", MODE="0666"`, plus P1 PID) in Linux packages and provide a 1-click "Install USB Permissions" button in-app if running from a standalone `.AppImage`.
- **Windows (`desktopMain`):** Bundle open-source `wdi-simple.exe` (`libwdi`) inside both the Windows installer (to pre-bind Microsoft's built-in `WinUSB` driver during setup for true plug-and-play) and the app's automatic driver-check dialog (1-click enable + 1-click restore factory driver option).

## Native Sensor Frame Pacing (Zero Frame Interpolation)
- **Strict Native Frame Rate Output (`commonMain`):** Render frames strictly 1:1 with the connected camera's native sensor output (e.g., **25 Hz** / one genuine frame every 40 ms for Thermal Master P3/P1). Never generate, blend, or motion-interpolate synthetic intermediate frames—every frame displayed and recorded must represent authentic, unmodified sensor data for diagnostic accuracy.
- **Decoupled USB Acquisition & Jitter-Free Pacing:** Read USB packets on a dedicated background I/O coroutine using a lock-free triple-buffered frame queue so OS USB polling jitter never stalls the Compose UI thread or drops frames.
- **Clean Mechanical NUC Shutter Handling:** For cameras equipped with a mechanical shutter (such as the Thermal Master P3's ~0.5 s NUC cycle), hold the last genuine radiometric frame steady during calibration, discard any partial post-shutter frame, and resume displaying the newly calibrated frames immediately.

## Calibration & Radiometric Accuracy Rules
- **Accurate Stock Calibration by Default:** Out of the box, rely on each camera profile's onboard factory NUC calibration and decoded factory radiometric formulas—starting with the Thermal Master P3's **High Gain (`-20°C–150°C`, `°C = RAW / 64 - 273.15`)** and **Low Gain (`0°C–550°C`, decoded from `_reference/` factory binaries and frame metadata rows 192–193)**. Default user correction values must be `slope = 1.0` and `offset = 0.0°C` so zero user calibration is required on first launch.
- **Optional User Fine-Tuning (Per Camera Profile & Gain Mode):** Provide an optional Calibration panel storing independent `slope` (default `1.0`) and `offset` (`°C`, default `0.0`) adjustments keyed by camera model and gain mode (`T_cal = slope * T_factory + offset`), including both quick manual offset entry and a guided **2-Point Calibration Wizard** (capture two known reference temperatures to auto-compute `slope` and `offset`).
- **Emissivity & Environmental Compensation:** Default emissivity to `0.95` with exactly four one-tap presets defined once in `SurfaceFinish` (`Matte / Skin 0.95`, `PCB / Solder Mask 0.90`, `Oxidized Metal 0.60`, `Shiny Metal 0.15`) plus `Custom` (any other value, `0.01–1.00`). The HUD **Surface** control and the Calibration screen both read `SurfaceFinish.presets` and write the same per-camera `emissivity` setting, so they can never disagree. Reflected ambient temperature defaults to `22.0 °C` (`Environment.DEFAULT_REFLECTED_C`), is editable in the active unit in Settings, and only changes readings when emissivity differs from the factory `0.95`; distance and humidity compensation are also per camera.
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
  - **Photos:** Save standard `.png` images (overlays and scale bar are burned in only while the `includeOverlaysInMedia` setting is on, default on; off saves clean false-colour frames, and `.oir` / `.radiometric.json` / `.oirs` sidecars are always independent of it) (`OpenIR_YYYY-MM-DD_HH-MM-SS.png`), optionally paired with a raw 16-bit radiometric sidecar file (`.oir` — storing camera model metadata + raw sensor matrix) for post-capture re-analysis.
  - **Unified storage layout:** the OpenIR root (`/OpenIR` with All Files Access, `Downloads/OpenIR` otherwise, or the user-picked folder / SD card) holds `Photos/`, `Videos/`, `CSV/` and `diagnostics/`. `openIrRelativeDir(FileKind)` is the single source of truth for these paths; never hardcode them elsewhere.
  - **CSV logs:** the HUD **Log CSV** button writes RFC-4180 `CSV/openir_temp_YYYYMMDD_HHMMSS.csv` (`timestamp_iso,elapsed_sec,unit,center_temp,max_temp,min_temp,delta_temp,emissivity`, display unit, 2 decimals, sample rate 0.5/1/2/5 s) via `TemperatureCsvLogger`; it is finalised on manual stop, camera disconnect and app backgrounding.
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
- **Spots & ROI (`core/Measure.kt`):** in Spots mode a tap places up to 5 movable spot meters (drag to move, tap or long-press to remove) and dragging on empty image draws one ROI box with live Min / Max / Avg / `ΔT` in the active unit (`ΔT` uses difference conversion: `°F ×9/5` with no `+32`, `K` with no offset); a HUD **Clear All** button and right-click clear them. Spots and ROI are camera-bound state and are cleared on a camera swap. The legacy S1/S2 flow is used instead while "Second spot S2" is enabled in Settings.
- **Isotherm / Threshold Alarm (`core/Isotherm.kt`):** disabled by default; `ABOVE` paints `tempC >= threshold`, `BELOW` paints `tempC <= threshold`, threshold stored in Celsius (`isothermThresholdC`, default `60 °C`) and edited in the active unit, colours Neon Green `#00FF66` (default) / Cyan `#00E5FF` / Magenta `#FF00AA`. A HUD pill (`ALARM > 60.0°C`) pulses while any pixel crosses it and opens Settings. Measurements keep reading the raw matrix; saved media omit the paint when `includeOverlaysInMedia` is off.
- **Temporal Frame Denoising:** Optional `Off / Low (2-frame) / High (4-frame)` temporal noise-reduction filter on the raw matrix (with motion-threshold reset to prevent ghosting) to reveal faint mA-level PCB heat signatures.
- **Dual-Vision Webcam / Phone Camera PiP & Edge Overlay:** Allow selecting any standard USB webcam (Desktop) or rear device camera (Android) for a resizable Picture-in-Picture reference window or adjustable alpha/edge overlay on top of the thermal feed.
- **Spot-to-Spot Delta (`ΔT`) & Temperature Alarms:** Display live `ΔT` differences between pinned spots (`S1 - S2`) and support configurable audible/visual High & Low temperature threshold alarms.
- **3D Thermal Heightmap View & Desktop Hotkeys:** Include an interactive 3D surface elevation view toggle and single-key bench hotkeys on desktop (`Space` Snap, `R` Record, `N` NUC Shutter, `L` Span Lock, `B` ΔT Baseline, `P` Next Palette, `H` Toggle HUD).

## Settings: Connected Camera Card
- The very top of Settings is a prominent **Connected Camera** card driven by `CameraManager.cameraDetails`: camera name, connection state and a quick summary, or **No Camera Connected** when unplugged. Tapping it opens a details dialog showing every `ConnectedCameraDetails` field. Keep it at the top and keep it model-agnostic.

- Right below it is a **Supported Cameras** row → manufacturers → models of that brand (resolution, refresh rate, temperature range, VID:PID, *Connected* badge). It must stay 100% generated from `CameraDriverRegistry.Default` (`manufacturers`, `modelsOf`); never hardcode manufacturer or model names in UI.

## Initial Hardware Protocol Reference (Thermal Master P3 / P1)
- Inspect `_reference/p3-ir-camera` (`P3_PROTOCOL.md`, `p3_camera.py`) and `_reference/thermal-master-viewer` for the Thermal Master P3 7-step USB initialization sequence, 197,632-byte frame buffer (rows 0–191 8-bit factory image, rows 192–193 metadata, rows 194–385 16-bit RAW thermal matrix), sync counters, and the ~90-second mechanical shutter NUC cycle (filter out the partial duplicate frame emitted right after shutter click).
- Encapsulate all Thermal Master P3/P1 protocol details inside a dedicated `ThermalMasterDriver` implementation of `ThermalCameraDriver` so future cameras remain cleanly separated.
- Auto-reconnect gracefully every 2 seconds if USB disconnects.

## Verification Rule
- Before reporting any task complete, run `./gradlew build` (and `./gradlew packageDistributionForCurrentOS` when packaging) and fix all compiler or test errors.

## Pull Request Workflow
- Always open pull requests as **ready for review** (never pass `--draft` to `gh pr create`), even if the sandbox environment blocks `dl.google.com` and prevents running Gradle tests locally. GitHub Actions CI on `main` handles full Android/Desktop builds and test verification once a standard PR is opened.
