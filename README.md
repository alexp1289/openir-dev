# Open IR Studio

Fast, 100 % offline, MIT-licensed thermal imaging studio for Windows, Linux and Android.
No accounts, cloud sync, telemetry or splash screen: it launches straight into the live view, or into a
**simulated Demo Mode** (moving hot/cold spots, strict native 25 Hz) when no camera is attached.

Supported hardware (Phase 1): Thermal Master **P3** (`3474:45A2`, 256×192) and **P1** (`3474:45C2`, 160×120).
Other cameras plug in by adding a `ThermalCameraDriver` + `CameraDeviceProfile`.

## Phase 1 status
- Clean-room protocol constants: `composeApp/src/commonMain/.../protocol/ThermalMasterProtocol.kt`
- Driver architecture, `ThermalMasterDriver`, `DemoCameraDriver`, lock-free triple buffer, 2 s auto-reconnect
- Material 3 UI (system dark/light, Material You on Android 12+), auto-hiding edge HUD (10 s default)
- Palettes (Ironbow default + 8 more, invert), °C/°F/K, spot/min/max markers, PNG snapshot (+ optional `.oir` raw sidecar)
- Persisted settings, folder picker (FileKit on desktop, Storage Access Framework with persisted grants on Android)
- Not yet: video recording, calibration editor/wizard, 3D view, webcam PiP, SGSR 1 (Android uses FSR1-style RCAS on API 33+, else bicubic)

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

## Linux USB permissions
Copy `packaging/linux/99-openir-studio.rules` to `/etc/udev/rules.d/` (or use *Settings → Install USB permissions*).

## Reference material
`_reference/` is git-ignored: protocol facts were extracted clean-room from public notes; no third-party code is included.
