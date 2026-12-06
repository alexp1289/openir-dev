package com.openir.device

/**
 * Optional hardware features of one camera model. Shared UI and [CameraManager] consult this before showing a control or
 * sending a command, so an unsupported feature is never offered and no invalid USB command is ever issued.
 * Software features (palettes, emissivity compensation, user calibration, flip, denoise) work on every camera and are not listed.
 */
data class CameraCapabilities(
    /** The user can trigger a NUC / mechanical shutter cycle on demand. */
    val manualShutter: Boolean,
    /** The sensor can switch between several gain modes (see [CameraDeviceProfile.gainModes]). */
    val gainSwitching: Boolean,
    /** The camera has its own emissivity register (driver implements [ThermalCameraDriver.setHardwareEmissivity]). */
    val hardwareEmissivity: Boolean = false,
    /** The camera has its own temperature-offset register (driver implements [ThermalCameraDriver.setHardwareOffset]). */
    val hardwareOffset: Boolean = false,
    /** The driver can read housekeeping values (device / sensor temperatures, shutter state) via [ThermalCameraDriver.readTelemetry]. */
    val telemetry: Boolean = false,
    /** Frames carry the camera's own shutter / NUC state, so the pre-shutter indicator and the frame hold follow the hardware, not a timer. */
    val hardwareNucState: Boolean = false,
) {
    /** Human-readable list of the supported optional features (for the camera details view). */
    val summary: List<Pair<String, Boolean>> get() = listOf(
        "Manual NUC shutter" to manualShutter, "Gain mode switching" to gainSwitching,
        "Hardware emissivity register" to hardwareEmissivity, "Hardware temperature offset" to hardwareOffset,
        "Device telemetry" to telemetry, "Hardware NUC state" to hardwareNucState,
    )

    companion object {
        /** Nothing optional: a fixed-gain camera without an on-demand shutter. */
        val Minimal = CameraCapabilities(manualShutter = false, gainSwitching = false)
    }
}
