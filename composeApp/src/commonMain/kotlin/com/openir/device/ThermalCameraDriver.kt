package com.openir.device

/**
 * Hardware abstraction. A new camera family only needs a new implementation of this interface plus a
 * [CameraDeviceProfile]; UI, analysis and recording code never see vendor protocol details.
 */
interface ThermalCameraDriver {
    val profile: CameraDeviceProfile

    /** Optional hardware features of this camera; the UI and [CameraManager] never call an unsupported command. */
    val capabilities: CameraCapabilities get() = profile.capabilities

    /** Runs the camera start sequence. Throws on failure. */
    suspend fun open()

    /**
     * Suspends until the next genuine sensor frame and returns it, or returns null if a partial/duplicate
     * frame was discarded (e.g. right after a shutter click). Throws when the device is gone.
     */
    suspend fun readFrame(): ThermalFrame?

    suspend fun setGain(gain: GainMode)
    suspend fun triggerShutter()

    /** Writes the camera's own emissivity register. Called only when [CameraCapabilities.hardwareEmissivity] is true. */
    suspend fun setHardwareEmissivity(emissivity: Double) {}

    /** Writes the camera's own temperature-offset register (deg C). Called only when [CameraCapabilities.hardwareOffset] is true. */
    suspend fun setHardwareOffset(offsetC: Double) {}

    /**
     * The camera's own NUC / shutter phase, when [CameraCapabilities.hardwareNucState] is true. Updated while frames are being
     * read, including the frames the driver holds back during a shutter cycle, so the HUD can show it without a new frame.
     */
    val nucPhase: NucPhase get() = NucPhase.IDLE

    /**
     * Reads the camera's housekeeping values (temperatures, shutter state). Called periodically by [CameraManager] only when
     * [CameraCapabilities.telemetry] is true; must be safe to call while frames stream. Null when nothing could be read.
     */
    suspend fun readTelemetry(): CameraTelemetry? = null

    /**
     * The gain the camera itself reported (at connect or after the last gain command), or null when it could not be read. Lets
     * [CameraManager] skip a gain command the camera is already in, so a reconnect never re-sends a command that may reset the bus.
     */
    val reportedGain: GainMode? get() = null

    /**
     * Optional hardware-verification lines for the Debug Logs export (raw register bytes, raw telemetry counts, protocol traces).
     * Empty by default, so cameras that have nothing to add leave the report untouched. Must be a read-only snapshot of what the
     * driver has already seen: it never sends a USB command, never blocks, and carries no pixel data. The first line is the
     * block's heading.
     */
    fun diagnosticReport(): List<String> = emptyList()

    fun close()

    /**
     * Hardware / protocol facts for the Settings camera card. The default is built from [profile]; drivers
     * override it to add what they read from the device (firmware, serial, identification registers).
     */
    fun describe(state: CameraConnectionState): ConnectedCameraDetails = ConnectedCameraDetails.from(profile, state)
}
