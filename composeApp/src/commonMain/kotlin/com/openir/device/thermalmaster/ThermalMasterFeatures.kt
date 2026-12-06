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
    /** Wait [ThermalMasterProtocol.GAIN_SETTLE_MS] after a gain command before reading the gain back (the camera resets its tables / USB bus). */
    val gainSettleDelay: Boolean = false,
) {
    companion object {
        /** The behaviour every model had before these features existed. */
        val Legacy = ThermalMasterFeatures()
    }
}
