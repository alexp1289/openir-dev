package com.openirstudio.device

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
    fun close()

    /**
     * Hardware / protocol facts for the Settings camera card. The default is built from [profile]; drivers
     * override it to add what they read from the device (firmware, serial, identification registers).
     */
    fun describe(state: CameraConnectionState): ConnectedCameraDetails = ConnectedCameraDetails.from(profile, state)
}
