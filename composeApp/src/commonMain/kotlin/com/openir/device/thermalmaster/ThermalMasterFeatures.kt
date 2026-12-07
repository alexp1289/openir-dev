package com.openir.device.thermalmaster

/**
 * Which optional protocol behaviours a Thermal Master model opts into. Every model lists its own set in its own package, so a
 * behaviour that has only been verified on one model never reaches another by accident.
 */
internal class ThermalMasterFeatures(
    /** Wait for the camera's command status byte (retry while busy, log rejected commands) instead of ignoring it. */
    val statusPolling: Boolean = false,
    /** Read the firmware version, part number, serial number and sensor id registers at connect. */
    val identityRegisters: Boolean = false,
    /** Answer [com.openir.device.ThermalCameraDriver.readTelemetry] (device temperature, VTEMP / FPC, shutter state). */
    val telemetry: Boolean = false,
    /** Decode the frame info line and follow the camera's own shutter state for the NUC hold. */
    val hardwareNuc: Boolean = false,
    /**
     * After a gain command the camera recalibrates and its control endpoint goes silent for this many milliseconds; control
     * transfers sent meanwhile time out and make the P3 drop off the bus. While the window runs the driver sends no control transfer
     * at all (no read-back, no telemetry, no shutter-state poll) and verifies the gain once afterwards. 0 = no window (read back at once).
     */
    val gainQuietMs: Long = 0L,
    /**
     * Once per session (first telemetry poll after start-up, never during a gain quiet window) read the camera's device mode and
     * auto-FFC status / parameters and keep them for the Debug Logs export. Read-only; a field the camera refuses is dropped.
     */
    val statusReads: Boolean = false,
    /** Poll the device-temperature register (0x1010/0x91). Off for a model whose camera rejects it (status 0x04), so no rejected command is ever sent. */
    val readDeviceTemp: Boolean = true,
    /** Read the VTEMP K/N constants (0x1010/0x94) once. Off for a model whose camera rejects them (status 0x04). */
    val readVtempKn: Boolean = true,
    /**
     * While the info-line counter stands still (a shutter cycle), poll the read-only shutter state about every [ThermalMasterProtocol.STALL_SHUTTER_POLL_MS] ms
     * so a stall can be matched with the shutter closing and reopening. Skipped during a gain quiet window and while the NUC hold polls by itself.
     */
    val stallShutterPolling: Boolean = false,
) {
    companion object {
        /** The behaviour every model had before these features existed. */
        val Legacy = ThermalMasterFeatures()
    }
}
