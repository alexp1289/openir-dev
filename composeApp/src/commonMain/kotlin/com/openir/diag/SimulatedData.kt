package com.openir.diag

/**
 * Marks diagnostic output that came from Demo Mode (a simulated source, `CameraDeviceProfile.isSimulated`). Such a log only verifies UI and
 * timing; it carries no real sensor, shutter / NUC or drift behaviour, so every subject / gain-step line from it is tagged and the session
 * header states the data source. Vendor-neutral: callers pass the profile's `isSimulated` flag, never a camera model.
 */
object SimulatedData {
    /** Appended to Subject / GainStep / sequence lines of a simulated run so a grep or a glance cannot mistake them for hardware data. */
    const val TAG = "[DEMO-SIMULATED]"
    const val HEADER_SIMULATED = "Data source: SIMULATED (Demo Mode) - UI / timing verification only; NOT hardware telemetry. Never use for thermal, shutter / NUC or drift analysis."
    const val HEADER_HARDWARE = "Data source: hardware camera"

    /** " [DEMO-SIMULATED]" when [simulated], otherwise "" (so real-camera lines are byte-for-byte unchanged). */
    fun note(simulated: Boolean): String = if (simulated) " $TAG" else ""
    fun header(simulated: Boolean): String = if (simulated) HEADER_SIMULATED else HEADER_HARDWARE
}
